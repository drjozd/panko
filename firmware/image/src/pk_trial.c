#include "pk_trial.h"
#include "pk_flash.h"
#include "arch.h"
#include "rwip_config.h"

#define MAGIC 0x31544B50u   /* "PKT1" */
#define CONF  0x464E4F43u   /* "CONF" */
#define ATTEMPT_BYTES 32

static uint8_t confirmed __SECTION_ZERO("retention_mem_area0");

static uint32_t rd32(const uint8_t *p) { return p[0] | (p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }

int pk_trial_confirmed(void) { return confirmed; }

int pk_trial_fall_back(void)
{
    uint8_t flag = 0xFF;
    /* forget this image's trial first, so installing the same build again (from the factory firmware) gets a fresh
     * one; a power cut right after this only gives the image a new trial */
    pk_flash_erase_sector(PK_TRIAL_SECTOR);
    if (pk_flash_invalidate_slot() || pk_flash_read(PK_FLASH_IMAGE + 2, &flag, 1) || flag != 0x00)
        return -1;                          /* the slot is still valid: restarting would only start this image again */
    platform_reset(RESET_AFTER_SUOTA_UPDATE);
    return 0;
}

void pk_trial_boot(void)
{
    uint8_t h[0x44];
    uint8_t slot[12];
    confirmed = 1;                          /* if anything below can't run, don't get in the way */
    if (pk_flash_read(PK_FLASH_IMAGE, slot, sizeof slot)) return;
    if (slot[0] != 0x70 || slot[1] != 0x51 || slot[2] != 0xAA) return;   /* not started from the slot */
    uint32_t crc = rd32(slot + 8);
    if (pk_flash_read(PK_TRIAL_SECTOR, h, sizeof h)) return;
    if (rd32(h) != MAGIC || rd32(h + 4) != crc || rd32(h + 8) != ~crc) {
        /* a new image: start its trial */
        uint8_t w[12] = { 0, 0, 0, 0, (uint8_t)crc, (uint8_t)(crc >> 8), (uint8_t)(crc >> 16), (uint8_t)(crc >> 24) };
        uint32_t n = ~crc;
        w[8] = (uint8_t)n; w[9] = (uint8_t)(n >> 8); w[10] = (uint8_t)(n >> 16); w[11] = (uint8_t)(n >> 24);
        static const uint8_t magic[4] = { 'P', 'K', 'T', '1' };
        if (pk_flash_erase_sector(PK_TRIAL_SECTOR)
            || pk_flash_write(PK_TRIAL_SECTOR + 4, w + 4, 8)
            || pk_flash_write(PK_TRIAL_SECTOR, magic, 4)
            || pk_flash_read(PK_TRIAL_SECTOR, h, sizeof h)) return;
    }
    if (rd32(h + 0x40) == CONF) return;     /* confirmed earlier */
    int attempts = 0;
    while (attempts < ATTEMPT_BYTES && h[0x10 + attempts] == 0x00) attempts++;
    if (attempts >= PK_TRIAL_ATTEMPTS) {
        pk_trial_fall_back();
        return;                             /* only if falling back failed: keep running, without the safety net */
    }
    static const uint8_t zero = 0;
    if (attempts < ATTEMPT_BYTES) pk_flash_write(PK_TRIAL_SECTOR + 0x10 + attempts, &zero, 1);
    confirmed = 0;
}

void pk_trial_confirm(void)
{
    if (confirmed) return;
    static const uint8_t conf[4] = { 'C', 'O', 'N', 'F' };
    if (pk_flash_write(PK_TRIAL_SECTOR + 0x40, conf, 4) == 0) confirmed = 1;
}
