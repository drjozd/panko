/*
 * The update receiver (src/pk_suota.c) and flash driver (src/pk_flash.c) on the computer, against a model of a SPI
 * NOR chip driven through the same spi_cs_low / spi_access / spi_cs_high calls the kit provides. A transfer is fed
 * the way the kit's app_suotar_task.c feeds it (patch length, 20-byte data writes gathered into blocks).
 *
 * The deciding question for every image: does an image built by our own packer go in, and does a broken transfer
 * stay out?
 */
#include <setjmp.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "suotar_stub.h"
#include "spi.h"
#include "../src/pk_flash.h"
#include "../src/pk_suota.h"

static int failures;
#define CHECK(c, ...) do { if (!(c)) { failures++; printf("  FAIL %s:%d: ", __FILE__, __LINE__); printf(__VA_ARGS__); printf("\n"); } } while (0)

/* ---------- NOR flash model (512 KB) ---------- */
#define FLASH_SIZE 0x80000
static uint8_t nor[FLASH_SIZE];
static int cs, asleep, wel, phase, nbytes;
static uint8_t cmd;
static uint32_t addr;
static uint8_t page[256]; static int page_used; static uint32_t page_base;
static int pending_erase; static uint32_t erase_addr;
static int bad_cmds, protected_writes, slot_writes, sr_writes;
static uint32_t lowest_write = 0xFFFFFFFF;
static int fail_after_programs = -1;    /* make a page program silently corrupt after N programs */
static int programs_fail;               /* every page program into the image slot silently corrupts */
static int drop_next_program;           /* the next page program silently doesn't happen */
static long glitch_read_at = -1;        /* flip a bit in the Nth byte read from the staging area */
static long staging_reads;
int test_wdg_kicks;

void spi_set_bitmode(SPI_WSZ_MODE_CFG m) { (void)m; }
void spi_cs_low(void) { cs = 1; nbytes = 0; phase = 0; page_used = 0; pending_erase = 0; }
void spi_cs_high(void)
{
    if (cs && cmd == 0x02 && phase == 2 && page_used && drop_next_program) { drop_next_program = 0; page_used = 0; }
    if (cs && cmd == 0x02 && phase == 2 && page_used) {
        if (fail_after_programs == 0) { page[0] ^= 0x01; }
        if (programs_fail && page_base >= 0x10000 && page_base < 0x1C000) page[0] ^= 0x01;
        if (fail_after_programs >= 0) fail_after_programs--;
        for (int i = 0; i < page_used; i++) {
            uint32_t a = (page_base & ~0xFFu) | ((page_base + (uint32_t)i) & 0xFF);
            if (a < 0x10000) protected_writes++;
            if (a >= 0x10000 && a < 0x1C000) slot_writes++;
            if (a < lowest_write) lowest_write = a;
            nor[a] &= page[i];
        }
        wel = 0;
    }
    if (cs && pending_erase) {
        uint32_t s = erase_addr & ~0xFFFu;
        if (s < 0x10000) protected_writes++;
        if (s >= 0x10000 && s < 0x1C000) slot_writes++;
        if (s < lowest_write) lowest_write = s;
        memset(nor + s, 0xFF, 0x1000);
        wel = 0;
    }
    cs = 0;
}
uint32_t spi_access(uint32_t v)
{
    uint8_t b = (uint8_t)v, out = 0xFF;
    if (!cs) { bad_cmds++; return 0xFF; }
    if (nbytes++ == 0) {
        cmd = b;
        if (asleep && cmd != 0xAB) { bad_cmds++; }
        switch (cmd) {
        case 0xAB: asleep = 0; break;
        case 0xB9: asleep = 1; break;
        case 0x06: wel = 1; break;
        case 0x05: break;
        case 0x9F: break;
        case 0x03: case 0x02: case 0x20: phase = 1; addr = 0; break;
        case 0x01: case 0x31: sr_writes++; break;
        default: bad_cmds++; break;
        }
        return 0xFF;
    }
    switch (cmd) {
    case 0x05: out = (uint8_t)(wel ? 0x02 : 0x00); break;
    case 0x9F: { static const uint8_t id[3] = {0x85, 0x60, 0x13}; out = nbytes - 2 < 3 ? id[nbytes - 2] : 0xFF; break; }
    case 0x03: case 0x02: case 0x20:
        if (phase == 1) {
            addr = (addr << 8) | b;
            if (nbytes == 4) {
                phase = 2;
                if (cmd == 0x03) addr &= FLASH_SIZE - 1;
                if (cmd == 0x02) { if (!wel) bad_cmds++; page_base = addr; memset(page, 0xFF, sizeof page); page_used = 0; }
                if (cmd == 0x20) { if (!wel) bad_cmds++; else { pending_erase = 1; erase_addr = addr; } }
            }
        } else if (cmd == 0x03) {
            out = nor[addr];
            if (addr >= 0x65000 && addr < 0x71000 && staging_reads++ == glitch_read_at) out ^= 0x10;
            addr = (addr + 1) & (FLASH_SIZE - 1);
        } else if (cmd == 0x02) {
            if (page_used < 256) page[page_used++] = b;    /* more than a page would wrap on a real chip */
            else bad_cmds++;
        }
        break;
    }
    return out;
}

/* ---------- kit stand-ins ---------- */
static uint8_t statuses[4096]; static int nstatus;
static uint32_t last_mem_info;
static int resets, disconnects;
static jmp_buf reset_jump;
struct app_env_tag app_env[1];
static void on_status(const uint8_t e) { (void)e; }
const struct app_suotar_cb user_app_suotar_cb = { on_status };
static uint8_t msgbuf[256]; static int msgid;
void *test_alloc(int id, unsigned size) { (void)size; msgid = id; memset(msgbuf, 0, sizeof msgbuf); return msgbuf; }
void test_send(void *m)
{
    if (msgid == SUOTAR_STATUS_UPDATE_REQ && nstatus < 4096) statuses[nstatus++] = ((struct suotar_status_update_req *)m)->status;
    if (msgid == SUOTAR_PATCH_MEM_INFO_UPDATE_REQ) last_mem_info = ((struct suotar_patch_mem_info_update_req *)m)->mem_info;
}
void app_easy_gap_disconnect(uint8_t c) { (void)c; disconnects++; }
void platform_reset(uint32_t code) { CHECK(code == RESET_AFTER_SUOTA_UPDATE, "reset code %x", code); resets++; longjmp(reset_jump, 1); }

/* pk_board stand-ins: the battery the receiver checks before an install */
static uint16_t battery_mv = 3900;
static int on_charger;
uint16_t pk_battery_mv(void) { return battery_mv; }
bool pk_charging(void) { return on_charger; }

void app_suotar_init(void);
void app_suotar_read_mem(uint32_t mem_dev, uint32_t *mem_info);
void app_suotar_img_hdlr(void);

/* The kit's app_suotar_task.c handlers, reduced to what they do with these values. */
static void mem_dev(uint32_t v) { uint32_t info = 0; app_suotar_read_mem(v, &info); }
static void patch_len(uint32_t n) { suota_state.new_patch_len = n; }
static void patch_data(const uint8_t *p, uint32_t n)
{
    if (suota_state.mem_dev >= SUOTAR_MEM_INVAL_DEV) return;
    memcpy(&suota_all_pd[suota_state.suota_block_idx], p, n);
    suota_state.suota_block_idx += n;
    if (suota_state.new_patch_len == suota_state.suota_block_idx) app_suotar_img_hdlr();
}

/* A whole transfer as the phone sends it: 240-byte blocks in 20-byte writes, shorter last block. */
static void transfer(const uint8_t *img, uint32_t len, int corrupt_at)
{
    mem_dev(0x13000000);
    uint32_t block = 240;
    patch_len(block);
    for (uint32_t off = 0; off < len; off += block) {
        uint32_t n = len - off < block ? len - off : block;
        if (n != block) patch_len(n);
        for (uint32_t k = 0; k < n; k += 20) {
            uint8_t chunk[20];
            uint32_t m = n - k < 20 ? n - k : 20;
            memcpy(chunk, img + off + k, m);
            if (corrupt_at >= 0 && off + k <= (uint32_t)corrupt_at && (uint32_t)corrupt_at < off + k + m) chunk[corrupt_at - off - k] ^= 0x40;
            patch_data(chunk, m);
        }
    }
}

static int reboot(void)        /* FD, then the link drops: returns 1 if the chip reset */
{
    app_env[0].conidx = 0;
    int before = resets;
    if (setjmp(reset_jump) == 0) {
        mem_dev(0xFD000000);
        if (suota_state.reboot_requested) pk_suota_finish();   /* what pk_app_on_disconnect does */
    }
    return resets > before;
}

static uint8_t *load(const char *path, uint32_t *len)
{
    FILE *f = fopen(path, "rb");
    if (!f) { printf("cannot open %s\n", path); exit(2); }
    static uint8_t buf[0x20000];
    *len = (uint32_t)fread(buf, 1, sizeof buf, f);
    fclose(f);
    uint8_t *p = malloc(*len);
    memcpy(p, buf, *len);
    return p;
}

static uint8_t running_before[0xC000];
static void fresh_ring(void)
{
    memset(nor, 0x5A, sizeof nor);                                    /* old data everywhere */
    for (uint32_t i = 0; i < 0xC000; i++) nor[0x10000 + i] = (uint8_t)(i * 7 + 3);   /* the running image */
    memcpy(running_before, nor + 0x10000, sizeof running_before);
    asleep = 1; wel = 0; bad_cmds = 0; protected_writes = 0; slot_writes = 0; sr_writes = 0; lowest_write = 0xFFFFFFFF;
    nstatus = 0; fail_after_programs = -1; programs_fail = 0; glitch_read_at = -1; staging_reads = 0; battery_mv = 3900; on_charger = 0;
    app_suotar_init();
}
static int status_seen(uint8_t s) { for (int i = 0; i < nstatus; i++) if (statuses[i] == s) return 1; return 0; }
static int last_status(void) { return nstatus ? statuses[nstatus - 1] : -1; }
static int running_untouched(void) { return memcmp(nor + 0x10000, running_before, sizeof running_before) == 0; }

static void installs(const char *name, const uint8_t *img, uint32_t len)
{
    fresh_ring();
    transfer(img, len, -1);
    CHECK(!status_seen(SUOTAR_INVAL_IMG_HDR) && !status_seen(SUOTAR_INVAL_IMG_SIZE) && !status_seen(SUOTAR_EXT_MEM_WRITE_ERR),
          "%s: a block was refused", name);
    CHECK(last_mem_info == len - (len > 64 + *(const uint32_t *)(img + 4) ? 1 : 0), "%s: %u bytes staged of %u", name, last_mem_info, len);
    mem_dev(0xFE000000);
    CHECK(last_status() == SUOTAR_CMP_OK, "%s: end reported %d", name, last_status());
    CHECK(running_untouched(), "%s: running image touched before the reboot", name);
    CHECK(reboot(), "%s: no reset", name);
    uint32_t size = *(const uint32_t *)(img + 4);
    CHECK(nor[0x10000] == 0x70 && nor[0x10001] == 0x51 && nor[0x10002] == 0xAA && nor[0x10003] == 0x00,
          "%s: installed header %02x %02x %02x %02x", name, nor[0x10000], nor[0x10001], nor[0x10002], nor[0x10003]);
    CHECK(memcmp(nor + 0x10004, img + 4, 60) == 0 && memcmp(nor + 0x10040, img + 64, size) == 0, "%s: installed image differs", name);
    CHECK(slot_writes > 0 && protected_writes == 0, "%s: slot writes %d, writes below 0x10000 %d", name, slot_writes, protected_writes);
    CHECK(lowest_write >= 0x10000, "%s: wrote below 0x10000 (at %x)", name, lowest_write);
    CHECK(bad_cmds == 0, "%s: %d bad flash commands", name, bad_cmds);
    CHECK(sr_writes == 0, "%s: status register written", name);
    printf("  %s: installed (%u bytes, %d watchdog reloads)\n", name, len, test_wdg_kicks);
}

static void refused(const char *name, const uint8_t *img, uint32_t len, int corrupt_at, int send_end)
{
    fresh_ring();
    transfer(img, len, corrupt_at);
    if (send_end) mem_dev(0xFE000000);
    CHECK(reboot(), "%s: no reset", name);
    CHECK(running_untouched(), "%s: the running image was changed", name);
    CHECK(lowest_write >= 0x10000 && bad_cmds == 0, "%s: flash misuse", name);
}

int main(int argc, char **argv)
{
    printf("suota\n");
    if (argc < 2) { printf("usage: test_suota image.bin [stock.bin]\n"); return 2; }
    uint32_t len;
    uint8_t *img = load(argv[1], &len);

    installs("packer image", img, len);
    if (argc > 2) { uint32_t sl; uint8_t *stock = load(argv[2], &sl); installs("stock image", stock, sl); free(stock); }

    /* a byte flipped on the way: the XOR check fails at the end; nothing is installed */
    refused("corrupt byte", img, len, 5000, 1);
    CHECK(status_seen(SUOTAR_CRC_ERR), "corrupt byte: no CRC error reported");
    /* the phone sends reboot without the end command: stock would install this, we don't */
    refused("no end command", img, len, -1, 0);
    /* a transfer cut short */
    refused("short transfer", img, len - 480, -1, 1);
    CHECK(last_status() != SUOTAR_CMP_OK, "short transfer: end reported success");

    /* a CRC32 mismatch the XOR can't see: swap two code bytes (XOR unchanged) */
    {
        uint8_t *bad = malloc(len); memcpy(bad, img, len);
        uint8_t t = bad[100]; bad[100] = bad[101]; bad[101] = t;
        if (bad[100] != bad[101]) {
            refused("swapped bytes", bad, len, -1, 1);
            CHECK(status_seen(SUOTAR_CRC_ERR), "swapped bytes: CRC32 mismatch not reported");
        }
        free(bad);
    }
    /* headers stock would refuse, and one too big for the slot */
    {
        uint8_t *bad = malloc(len);
        memcpy(bad, img, len); bad[0x25] = 2;
        refused("wrong custom info", bad, len, -1, 1);
        CHECK(status_seen(SUOTAR_INVAL_IMG_HDR), "wrong custom info accepted");
        memcpy(bad, img, len); bad[13] = '_';
        refused("no dot in version", bad, len, -1, 1);
        CHECK(status_seen(SUOTAR_INVAL_IMG_HDR), "version without dot accepted");
        memcpy(bad, img, len); bad[4] = 0x00; bad[5] = 0xC0; bad[6] = 0; bad[7] = 0;     /* size 0xC000: + 64 > slot */
        refused("too big", bad, len, -1, 1);
        CHECK(status_seen(SUOTAR_INVAL_IMG_SIZE), "image larger than the slot accepted");
        free(bad);
    }
    /* image bank 3 is refused like stock */
    fresh_ring(); mem_dev(0x13000003);
    CHECK(last_status() == SUOTAR_INVAL_IMG_BANK, "bank 3: status %d", last_status());
    CHECK(suota_state.mem_dev == SUOTAR_MEM_INVAL_DEV, "bank 3: receiver left armed");

    /* a failed transfer, then a good one in the same connection */
    fresh_ring();
    transfer(img, len, 3000);
    mem_dev(0xFE000000);
    transfer(img, len, -1);
    mem_dev(0xFE000000);
    CHECK(last_status() == SUOTAR_CMP_OK, "retry after a failure: end reported %d", last_status());
    CHECK(reboot() && nor[0x10002] == 0xAA, "retry after a failure: not installed");

    /* a good transfer, then a new one started but abandoned: the half-received image must not go in */
    fresh_ring();
    transfer(img, len, -1);
    mem_dev(0xFE000000);
    transfer(img, len / 2, -1);
    CHECK(reboot() && running_untouched(), "abandoned second transfer was installed");

    /* the copy fails once (a page doesn't take): the install retries and still ends with a good image */
    fresh_ring();
    transfer(img, len, -1);
    mem_dev(0xFE000000);
    fail_after_programs = 10 + (int)((len + 255) / 256) + 3;   /* staging pages first, then a few install pages */
    CHECK(reboot(), "flaky copy: no reset");
    CHECK(nor[0x10002] == 0xAA && memcmp(nor + 0x10040, img + 64, *(uint32_t *)(img + 4)) == 0, "flaky copy: bad image installed");

    /* the copy fails three times: no reset (that would leave nothing to boot); the next reboot command tries again */
    fresh_ring();
    transfer(img, len, -1);
    mem_dev(0xFE000000);
    programs_fail = 1;
    CHECK(!reboot(), "copy failing three times: the chip reset with no valid image");
    CHECK(nor[0x10002] != 0xAA, "copy failing three times: marked valid");
    programs_fail = 0;
    CHECK(reboot(), "second reboot command: no reset");
    CHECK(nor[0x10002] == 0xAA && memcmp(nor + 0x10040, img + 64, *(uint32_t *)(img + 4)) == 0,
          "second reboot command: not installed");

    /* a bad read of the staging area during the copy: the CRC check catches it and the copy is redone */
    fresh_ring();
    transfer(img, len, -1);
    mem_dev(0xFE000000);
    glitch_read_at = staging_reads + 5000;
    CHECK(reboot(), "glitched read: no reset");
    CHECK(nor[0x10002] == 0xAA && memcmp(nor + 0x10040, img + 64, *(uint32_t *)(img + 4)) == 0, "glitched read: bad image installed");

    /* low battery: the end command reports an application error and nothing is installed */
    fresh_ring();
    battery_mv = 3500;
    transfer(img, len, -1); mem_dev(0xFE000000);
    CHECK(last_status() == SUOTAR_APP_ERROR, "low battery: end reported %d", last_status());
    CHECK(reboot() && running_untouched(), "low battery: installed anyway");
    /* ...unless it's on the charger, or the reading is not believable (a mis-scaled ADC must not block updates) */
    fresh_ring(); battery_mv = 3500; on_charger = 1;
    transfer(img, len, -1); mem_dev(0xFE000000);
    CHECK(last_status() == SUOTAR_CMP_OK && reboot() && nor[0x10002] == 0xAA, "low battery on the charger: not installed");
    fresh_ring(); battery_mv = 0;
    transfer(img, len, -1); mem_dev(0xFE000000);
    CHECK(last_status() == SUOTAR_CMP_OK && reboot() && nor[0x10002] == 0xAA, "battery reading 0: not installed");
    /* battery drops between the end command and the reboot */
    fresh_ring();
    transfer(img, len, -1); mem_dev(0xFE000000);
    battery_mv = 3450;
    CHECK(reboot() && running_untouched(), "battery dropped before the reboot: installed anyway");

    /* the link drops mid-transfer; the phone reconnects and resends from the start */
    fresh_ring();
    transfer(img, len / 3, -1);
    pk_suota_on_link_lost();
    transfer(img, len, -1);
    mem_dev(0xFE000000);
    CHECK(last_status() == SUOTAR_CMP_OK && reboot() && nor[0x10002] == 0xAA, "resend after a dropped link: not installed");
    /* ...and a link lost after a verified end forgets the image (the phone sends it again) */
    fresh_ring();
    transfer(img, len, -1); mem_dev(0xFE000000);
    pk_suota_on_link_lost();
    CHECK(reboot() && running_untouched(), "image installed after the link was lost without a reboot command");

    /* the driver's guards */
    {
        uint8_t b[4] = {0};
        CHECK(pk_flash_write(0x0FFFC, b, 4) != 0, "write below 0x10000 allowed");
        CHECK(pk_flash_write(0x10000, b, 4) != 0, "write into the running image allowed");
        CHECK(pk_flash_erase(0x1B000, 0x1000) != 0, "erase in the running image allowed");
        CHECK(pk_flash_erase(0x50000, 0x2000) != 0, "erase reaching below the log allowed");
        CHECK(pk_flash_write(0x70FFE, b, 4) != 0, "write past the staging area allowed");
        CHECK(pk_flash_write(0xFFFFFFFE, b, 4) != 0, "wrapping write allowed");
        CHECK(pk_flash_write(0x51000, b, 4) == 0, "write to the log refused");
        uint8_t id[3], st;
        CHECK(pk_flash_probe(id, &st) == 0 && id[0] == 0x85, "probe");
        CHECK(asleep, "flash left awake");
    }
    free(img);
    printf(failures ? "suota: %d FAILED\n" : "suota: ok\n", failures);
    return failures != 0;
}
