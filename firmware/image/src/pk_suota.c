/*
 * The update receiver. Replaces the kit's app_suotar.c (which uses two banks and a product header at 0x38000,
 * neither of which exists on this ring) with the behaviour of stock V114, decoded in docs/update-path.md:
 *
 *   - the phone talks to the kit's SUOTA service (FEF5) exactly as it does to stock; app_suotar_task.c is the kit's;
 *   - the first block must start with a 64-byte header that stock would accept ("pQ", custom info 1/0x58 or 0/0,
 *     '.' at byte 13, code size not 0);
 *   - the image is staged at 0x65000 (header with byte 2 = 0xFF, byte 3 = 0x00, then the code);
 *   - after the phone's reboot command and the disconnect, the image is copied to 0x10000 and marked valid with 0xAA
 *     at 0x10002, then the chip resets.
 *
 * Stricter than stock, so a broken transfer can never be installed:
 *   - stock installs whatever was staged as soon as a header was accepted; here the install only happens after the
 *     end command reported success (XOR check), every byte arrived, and the CRC32 in the header matches the staged
 *     code read back from flash;
 *   - header + code must fit the 48 KB slot (stock doesn't check, and would copy only the first 48 KB);
 *   - the copy is read back and retried (pk_flash_install).
 */
#include "rwip_config.h"
#if BLE_SUOTA_RECEIVER
#include <string.h>
#include "app_suotar.h"
#include "app_suotar_task.h"
#include "app.h"
#include "app_prf_perm_types.h"
#include "app_callback.h"
#include "user_callback_config.h"
#include "prf_utils.h"
#include "arch.h"
#include "pk_flash.h"
#include "pk_suota.h"
#include "pk_board.h"

app_suota_state suota_state __SECTION_ZERO("retention_mem_area0");
__ALIGNED(4) uint8_t suota_all_pd[SUOTA_OVERALL_PD_SIZE] __SECTION_ZERO("retention_mem_area0");

#define HDR 64u
static uint32_t staged_total __SECTION_ZERO("retention_mem_area0");   /* header + code size the header announced */
static uint8_t header_ok __SECTION_ZERO("retention_mem_area0");
static uint8_t image_ready __SECTION_ZERO("retention_mem_area0");
static uint32_t ready_code __SECTION_ZERO("retention_mem_area0");    /* code length and CRC32 of the verified image */
static uint32_t ready_crc __SECTION_ZERO("retention_mem_area0");

/*
 * A power cut between the erase and the valid flag leaves no bootable image (stock has the same exposure). Refuse
 * to start the install on a low battery, but only on a believable reading: a mis-scaled ADC must never make the
 * ring impossible to update.
 */
#define LOW_BATTERY_MV 3600
static int battery_too_low(void)
{
    uint16_t mv = pk_battery_mv();
    return mv >= 2500 && mv < LOW_BATTERY_MV && !pk_charging();
}

static uint32_t rd32(const uint8_t *p) { return p[0] | (p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }
static uint16_t rd16(const uint8_t *p) { return (uint16_t)(p[0] | (p[1] << 8)); }

void suotar_send_status_update_req(uint8_t status)
{
    struct suotar_status_update_req *req = KE_MSG_ALLOC(SUOTAR_STATUS_UPDATE_REQ,
            prf_get_task_from_id(TASK_ID_SUOTAR), TASK_APP, suotar_status_update_req);
    req->status = status;
    KE_MSG_SEND(req);
}

void suotar_send_mem_info_update_req(uint32_t mem_info)
{
    struct suotar_patch_mem_info_update_req *req = KE_MSG_ALLOC(SUOTAR_PATCH_MEM_INFO_UPDATE_REQ,
            prf_get_task_from_id(TASK_ID_SUOTAR), TASK_APP, suotar_patch_mem_info_update_req);
    req->mem_info = mem_info;
    KE_MSG_SEND(req);
}

static void clear_transfer(void)
{
    suota_state.suota_pd_idx = 0;
    suota_state.suota_block_idx = 0;
    suota_state.suota_img_idx = 0;
    suota_state.new_patch_len = 0;
    suota_state.crc_calc = 0;
    staged_total = 0;
    header_ok = 0;
    image_ready = 0;
}

void app_suotar_init(void)
{
    clear_transfer();
    suota_state.mem_dev = SUOTAR_MEM_INVAL_DEV;
    suota_state.reboot_requested = 0;
}

void app_suotar_reset(void)
{
    suota_state.suota_pd_idx = 0;
    suota_state.suota_block_idx = 0;
    suota_state.new_patch_len = 0;
}

void app_suotar_create_db(void)
{
    struct gapm_profile_task_add_cmd *req = KE_MSG_ALLOC_DYN(GAPM_PROFILE_TASK_ADD_CMD, TASK_GAPM, TASK_APP,
            gapm_profile_task_add_cmd, sizeof(struct suotar_db_cfg));
    req->operation = GAPM_PROFILE_TASK_ADD;
    req->sec_lvl = get_user_prf_srv_perm(TASK_ID_SUOTAR);
    req->prf_task_id = TASK_ID_SUOTAR;
    req->app_task = TASK_APP;
    req->start_hdl = 0;
    struct suotar_db_cfg cfg = { .features = 0 };
    memcpy(req->param, &cfg, sizeof cfg);
    KE_MSG_SEND(req);
}

void app_suotar_start(void)
{
    CALLBACK_ARGS_1(user_app_suotar_cb.on_suotar_status_change, SUOTAR_START);
    clear_transfer();
    suotar_send_status_update_req(SUOTAR_IS_FOR_IMAGE(suota_state.mem_dev) ? SUOTAR_IMG_STARTED : SUOTAR_INVAL_MEM_TYPE);
}

void app_suotar_stop(void)
{
    suota_state.mem_dev = SUOTAR_MEM_INVAL_DEV;
    CALLBACK_ARGS_1(user_app_suotar_cb.on_suotar_status_change, SUOTAR_END);
}

/* CRC-32 (zlib) of n bytes of flash from addr, read in 64-byte pieces. */
static int flash_crc32(uint32_t addr, uint32_t n, uint32_t *out)
{
    uint8_t b[64];
    uint32_t c = 0xFFFFFFFFu;
    while (n) {
        uint32_t k = n < sizeof b ? n : sizeof b;
        if (pk_flash_read(addr, b, k)) return -1;
        for (uint32_t i = 0; i < k; i++) {
            c ^= b[i];
            for (int j = 0; j < 8; j++) c = (c >> 1) ^ (0xEDB88320u & (0u - (c & 1u)));
        }
        addr += k; n -= k;
    }
    *out = ~c;
    return 0;
}

/* Everything that must hold before the running image may be erased. */
static uint8_t verify_staged(void)
{
    uint8_t h[HDR];
    if (!header_ok || suota_state.suota_img_idx != staged_total) return SUOTAR_PATCH_LEN_ERR;
    if (pk_flash_read(PK_FLASH_STAGE, h, HDR)) return SUOTAR_EXT_MEM_READ_ERR;
    uint32_t size = rd32(h + 4), crc = rd32(h + 8), code = rd32(h + 0x21);
    if (h[0] != 0x70 || h[1] != 0x51 || h[2] != 0xFF || h[3] != 0x00 || h[13] != '.') return SUOTAR_INVAL_IMG_HDR;
    if (size + HDR != staged_total || code == 0 || code > size) return SUOTAR_INVAL_IMG_SIZE;
    uint32_t got;
    if (flash_crc32(PK_FLASH_STAGE + HDR, code, &got)) return SUOTAR_EXT_MEM_READ_ERR;
    if (got != crc) return SUOTAR_CRC_ERR;
    if (battery_too_low()) return SUOTAR_APP_ERROR;
    ready_code = code;
    ready_crc = crc;
    return SUOTAR_CMP_OK;
}

void app_suotar_read_mem(uint32_t mem_dev, uint32_t *mem_info)
{
    uint8_t cmd = (uint8_t)((mem_dev & SUOTAR_READ_MEM_DEV_TYPE) >> 24);
    (void)mem_info;
    if (cmd < SUOTAR_MEM_INVAL_DEV) {
        suota_state.mem_dev = cmd;
        suota_state.mem_base_add = mem_dev & SUOTAR_READ_MEM_BASE_ADD;
        if (cmd == SUOTAR_IMG_SPI_FLASH || cmd == SUOTAR_IMG_I2C_EEPROM) {
            if (suota_state.mem_base_add > 2) {
                suota_state.mem_dev = SUOTAR_MEM_INVAL_DEV;
                suotar_send_status_update_req(SUOTAR_INVAL_IMG_BANK);
                return;
            }
            suota_state.suota_image_bank = (uint8_t)suota_state.mem_base_add;   /* any bank: stock stages at 0x65000 */
        }
    }
    switch (cmd) {
    case SUOTAR_IMG_SPI_FLASH:
        app_suotar_start();
        break;
    case SUOTAR_MEM_SERVICE_EXIT:
        app_suotar_stop();
        app_suotar_reset();
        clear_transfer();
        suotar_send_status_update_req(SUOTAR_SRV_EXIT);
        break;
    case SUOTAR_IMG_END: {
        uint8_t st = suota_state.crc_calc != 0 ? SUOTAR_CRC_ERR : verify_staged();
        image_ready = (st == SUOTAR_CMP_OK);
        suotar_send_status_update_req(st);
        app_suotar_stop();
        app_suotar_reset();
        break;
    }
    case SUOTAR_REBOOT:
        if (app_env[0].conidx == GAP_INVALID_CONIDX) {
            pk_suota_finish();                      /* peer already gone */
        } else {
            suota_state.reboot_requested = 1;
            app_easy_gap_disconnect(app_env[0].conidx);
        }
        break;
    default:
        suotar_send_status_update_req(SUOTAR_INVAL_MEM_TYPE);
        suota_state.mem_dev = SUOTAR_MEM_INVAL_DEV;
        break;
    }
}

void app_suotar_img_hdlr(void)
{
    uint8_t status = SUOTAR_CMP_OK;
    uint32_t len = suota_state.suota_block_idx;
    for (uint32_t i = 0; i < len; i++) suota_state.crc_calc ^= suota_all_pd[i];

    if (suota_state.mem_dev != SUOTAR_IMG_SPI_FLASH) {
        status = SUOTAR_INVAL_MEM_TYPE;
    } else if (suota_state.suota_img_idx == 0) {
        /* first block: the header, checked exactly as stock does, plus the 48 KB limit */
        const uint8_t *h = suota_all_pd;
        uint32_t size = len >= HDR ? rd32(h + 4) : 0;
        uint16_t ci1 = len >= HDR ? rd16(h + 0x25) : 0xFFFF, ci2 = len >= HDR ? rd16(h + 0x27) : 0xFFFF;
        if (len < HDR || h[0] != 0x70 || h[1] != 0x51 || !((ci1 == 1 && ci2 == 0x58) || (ci1 == 0 && ci2 == 0))
            || h[13] != '.') {
            status = SUOTAR_INVAL_IMG_HDR;
        } else if (size == 0 || size > PK_FLASH_IMAGE_MAX - HDR) {
            status = SUOTAR_INVAL_IMG_SIZE;
        } else {
            uint8_t hdr[HDR];
            memcpy(hdr, h, HDR);
            hdr[2] = 0xFF;                          /* not valid yet; the install writes 0xAA here at 0x10002 */
            hdr[3] = 0x00;
            staged_total = size + HDR;
            if (pk_flash_erase(PK_FLASH_STAGE, staged_total)
                || pk_flash_write(PK_FLASH_STAGE, hdr, HDR)
                || (len > HDR && pk_flash_write(PK_FLASH_STAGE + HDR, h + HDR, len - HDR))) {
                status = SUOTAR_EXT_MEM_WRITE_ERR;
            } else {
                header_ok = 1;
                suota_state.suota_img_idx = len > staged_total ? staged_total : len;
            }
        }
    } else {
        /* later blocks; the last may carry one extra byte (the sender's XOR byte), which is not written */
        uint32_t idx = suota_state.suota_img_idx;
        if (!header_ok || idx + len > staged_total + 1) {
            status = SUOTAR_EXT_MEM_WRITE_ERR;
        } else {
            if (idx + len > staged_total) len = staged_total - idx;
            if (len && pk_flash_write(PK_FLASH_STAGE + idx, suota_all_pd, len)) status = SUOTAR_EXT_MEM_WRITE_ERR;
            else suota_state.suota_img_idx = idx + len;
        }
    }
    if (status != SUOTAR_CMP_OK) { header_ok = 0; image_ready = 0; }
    suota_state.suota_block_idx = 0;
    suotar_send_mem_info_update_req(suota_state.suota_img_idx);
    suotar_send_status_update_req(status);
}

void pk_suota_finish(void)
{
    suota_state.reboot_requested = 0;
    if (image_ready && !battery_too_low()) {
        /* the copy is only started with a verified image; it retries, reads back and checks the CRC (pk_flash.c) */
        if (pk_flash_install(ready_code, ready_crc) != 0) {
            /*
             * Three failed copies: the slot at 0x10000 has no valid image now, so a reset would leave nothing to boot.
             * This firmware is still running from RAM: stay up, keep advertising (the kit restarted it on the
             * disconnect) and keep the staged image ready, so the next reboot command tries the install again.
             */
            return;
        }
    }
    image_ready = 0;
    platform_reset(RESET_AFTER_SUOTA_UPDATE);
}

void pk_suota_on_link_lost(void)
{
    /* a transfer cut off by a dropped link starts again from 0x13; a half-received image never carries over */
    app_suotar_stop();
    app_suotar_reset();
    clear_transfer();
}

#endif
