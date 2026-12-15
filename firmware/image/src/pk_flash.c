#include "pk_flash.h"
#include "spi.h"
#include "datasheet.h"
#include "arch.h"

#define CMD_WAKE 0xAB
#define CMD_STATUS 0x05
#define CMD_WREN 0x06
#define CMD_READ 0x03
#define CMD_PROGRAM 0x02
#define CMD_ERASE4K 0x20
#define CMD_SLEEP 0xB9
#define CMD_JEDEC 0x9F
#define BUSY_POLLS 0x1E847Fu        /* stock's timeout */

/* stock writes 200 (2 s) to the watchdog before every flash operation */
static void kick(void) { SetWord16(WATCHDOG_REG, 200); }

static void cmd_addr(uint8_t cmd, uint32_t a)
{
    spi_access(cmd);
    spi_access((a >> 16) & 0xFF);
    spi_access((a >> 8) & 0xFF);
    spi_access(a & 0xFF);
}

static void simple(uint8_t cmd) { spi_cs_low(); spi_access(cmd); spi_cs_high(); }

static uint8_t status(void)
{
    spi_cs_low();
    spi_access(CMD_STATUS);
    uint8_t s = (uint8_t)spi_access(0xFF);
    spi_cs_high();
    return s;
}

static int wait_ready(void)
{
    for (uint32_t i = 0; i < BUSY_POLLS; i++) {
        if (!(status() & 0x01)) return 0;
        if ((i & 0xFFF) == 0) kick();
    }
    return -1;
}

static int write_enable(void)
{
    simple(CMD_WREN);
    return (status() & 0x02) ? 0 : -1;
}

static void begin(void)
{
    kick();
    spi_set_bitmode(SPI_MODE_8BIT);
    simple(CMD_WAKE);
    arch_asm_delay_us(30);          /* tRES1: the slowest common NOR parts need 20-30 us */
}

static int end(int r)
{
    /* like stock, leave a chip that failed (possibly still busy) awake; otherwise back to deep power-down, and give
     * it time to get there (tDP, 3 us typical) before a following wake command */
    if (r == 0) { simple(CMD_SLEEP); arch_asm_delay_us(10); }
    return r;
}

static int owned(uint32_t a, uint32_t n)
{
    if (n == 0 || a + n < a) return 0;
    if (a >= PK_FLASH_LOG_BASE && a + n <= PK_FLASH_STAGE) return 1;
    if (a >= PK_FLASH_STAGE && a + n <= PK_FLASH_STAGE_END) return 1;
    return 0;
}

static int raw_read(uint32_t a, uint8_t *p, uint32_t n)
{
    if (wait_ready()) return -1;
    spi_cs_low();
    cmd_addr(CMD_READ, a);
    for (uint32_t i = 0; i < n; i++) p[i] = (uint8_t)spi_access(0xFF);
    spi_cs_high();
    return 0;
}

static int raw_write(uint32_t a, const uint8_t *p, uint32_t n)
{
    while (n) {
        uint32_t chunk = 0x100 - (a & 0xFF);       /* never cross a 256-byte page */
        if (chunk > n) chunk = n;
        kick();
        if (wait_ready() || write_enable()) return -1;
        spi_cs_low();
        cmd_addr(CMD_PROGRAM, a);
        for (uint32_t i = 0; i < chunk; i++) spi_access(p[i]);
        spi_cs_high();
        if (wait_ready()) return -1;
        a += chunk; p += chunk; n -= chunk;
    }
    return 0;
}

static int raw_erase(uint32_t a, uint32_t n)
{
    uint32_t s = a & ~0xFFFu, e = (a + n + 0xFFF) & ~0xFFFu;
    for (; s < e; s += 0x1000) {
        kick();
        if (wait_ready() || write_enable()) return -1;
        spi_cs_low();
        cmd_addr(CMD_ERASE4K, s);
        spi_cs_high();
        if (wait_ready()) return -1;
    }
    return 0;
}

int pk_flash_read(uint32_t addr, void *buf, uint32_t n)
{
    if (n == 0) return 0;
    if (addr >= 0x800000u || n > 0x800000u - addr) return -1;
    begin();
    return end(raw_read(addr, buf, n));
}

int pk_flash_write(uint32_t addr, const void *buf, uint32_t n)
{
    if (!owned(addr, n)) return -1;
    begin();
    return end(raw_write(addr, buf, n));
}

int pk_flash_erase(uint32_t addr, uint32_t n)
{
    uint32_t s = addr & ~0xFFFu, e = (addr + n + 0xFFF) & ~0xFFFu;
    if (!owned(s, e - s)) return -1;
    begin();
    return end(raw_erase(s, e - s));
}

int pk_flash_erase_sector(uint32_t addr) { return pk_flash_erase(addr, 0x1000); }

int pk_flash_probe(uint8_t jedec[3], uint8_t *st)
{
    begin();
    if (wait_ready()) return end(-1);
    spi_cs_low();
    spi_access(CMD_JEDEC);
    for (int i = 0; i < 3; i++) jedec[i] = (uint8_t)spi_access(0xFF);
    spi_cs_high();
    *st = status();
    return end(0);
}

static int copy_once(uint8_t *buf, uint8_t *chk)
{
    if (raw_erase(PK_FLASH_IMAGE, PK_FLASH_IMAGE_MAX)) return -1;
    for (uint32_t k = 0; k < PK_FLASH_IMAGE_MAX / 1024; k++) {
        if (raw_read(PK_FLASH_STAGE + k * 1024, buf, 1024)) return -1;
        if (raw_write(PK_FLASH_IMAGE + k * 1024, buf, 1024)) return -1;
        for (uint32_t o = 0; o < 1024; o += 64) {            /* read back and compare */
            if (raw_read(PK_FLASH_IMAGE + k * 1024 + o, chk, 64)) return -1;
            for (int i = 0; i < 64; i++) if (chk[i] != buf[o + i]) return -1;
        }
    }
    return 0;
}

static int crc_ok(uint32_t addr, uint32_t n, uint32_t want, uint8_t *b)
{
    uint32_t c = 0xFFFFFFFFu;
    while (n) {
        uint32_t k = n < 64 ? n : 64;
        if (raw_read(addr, b, k)) return 0;
        for (uint32_t i = 0; i < k; i++) {
            c ^= b[i];
            for (int j = 0; j < 8; j++) c = (c >> 1) ^ (0xEDB88320u & (0u - (c & 1u)));
        }
        addr += k; n -= k;
        kick();
    }
    return ~c == want;
}

int pk_flash_install(uint32_t code_len, uint32_t crc)
{
    static uint8_t buf[1024], chk[64];
    int r = -1;
    if (code_len == 0 || code_len > PK_FLASH_IMAGE_MAX - 64) return -1;
    begin();
    /*
     * Stock erases, copies and writes the valid flag once, whatever happens. Once the erase has started there is
     * no going back, so here a failed copy is retried from the erase, up to three times, and the valid flag goes in
     * only after a copy that reads back identical and whose code matches the header's CRC32 (which also catches a
     * bad read of the staging area, which a read-back alone would copy faithfully).
     */
    for (int attempt = 0; attempt < 3 && r != 0; attempt++) {
        r = copy_once(buf, chk);
        if (r == 0 && !crc_ok(PK_FLASH_IMAGE + 64, code_len, crc, chk)) r = -1;
    }
    if (r == 0) {
        static const uint8_t valid = 0xAA;
        r = raw_write(PK_FLASH_IMAGE + 2, &valid, 1);
    }
    return end(r);
}

int pk_flash_invalidate_slot(void)
{
    static const uint8_t zero = 0x00;
    begin();
    return end(raw_write(PK_FLASH_IMAGE + 2, &zero, 1));
}
