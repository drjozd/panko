/*
 * The minute log on a simulated NOR flash: erase sets a 4 KB sector to 0xFF, a write can only clear bits, and a
 * power cut can stop a write part-way. Checks appending, reopening after a reset, wrapping round the sectors,
 * clock jumps and torn records.
 */
#include <stdlib.h>
#include <string.h>
#include "check.h"
#include "../core/pk_log.h"
#include "../core/pk_block.h"

int check_failures;

#define BASE 0x51000u
#define NSEC 4
static uint8_t flash[NSEC * PK_LOG_SECTOR];
static int cut_after = -1;            /* bytes left before a simulated power cut; -1 = none */
static int erases;

static int f_read(uint32_t a, void *buf, uint32_t n)
{
    if (a < BASE || a + n > BASE + sizeof flash) return -1;
    memcpy(buf, flash + (a - BASE), n);
    return 0;
}
static int f_write(uint32_t a, const void *buf, uint32_t n)
{
    if (a < BASE || a + n > BASE + sizeof flash) return -1;
    if ((a & 0xFF) + n > 0x100) { printf("  write crosses a 256-byte page at %x\n", a); return -1; }
    const uint8_t *p = buf;
    for (uint32_t i = 0; i < n; i++) {
        if (cut_after == 0) return -1;
        if (cut_after > 0) cut_after--;
        flash[a - BASE + i] &= p[i];
    }
    return 0;
}
static int f_erase(uint32_t a)
{
    if (a < BASE || a >= BASE + sizeof flash || (a - BASE) % PK_LOG_SECTOR) return -1;
    memset(flash + (a - BASE), 0xFF, PK_LOG_SECTOR);
    erases++;
    return 0;
}
static const pk_flash_ops_t ops = { f_read, f_write, f_erase };

static pk_log_rec_t rec_for(uint32_t minute)
{
    pk_log_rec_t r = { (uint8_t)(minute * 7), (uint8_t)(50 + minute % 60), (uint8_t)(minute * 3),
                       (uint8_t)(minute & 3), (uint8_t)(minute % 200), (uint8_t)(minute % 101) };
    return r;
}
static int same(const pk_log_rec_t *a, const pk_log_rec_t *b) { return memcmp(a, b, sizeof *a) == 0; }

static void reopen(pk_log_t *l) { CHECK(pk_log_open(l, &ops, BASE, NSEC) == 0, "reopen"); }
static void add(pk_log_t *l, uint32_t minute) { pk_log_rec_t r = rec_for(minute); CHECK(pk_log_append(l, minute, &r) == 0, "append minute %u", minute); }
static int read_min(pk_log_t *l, uint32_t seq, uint32_t *m) { pk_log_rec_t r; return pk_log_read(l, seq, m, &r); }

/* Extra cases from the review: torn first headers, clock steps back, an empty sector then an earlier clock. */
static void edge_cases(void)
{
    pk_log_t l;
    /* a power cut inside the very first header (sequence 0), at every byte: the log must still work afterwards */
    for (int cut = 0; cut < 16; cut++) {
        memset(flash, 0xFF, sizeof flash);
        reopen(&l);
        cut_after = cut;
        { pk_log_rec_t r = rec_for(500); pk_log_append(&l, 500, &r); }
        cut_after = -1;
        reopen(&l);
        for (uint32_t i = 0; i < 100; i++) add(&l, 600 + i);
        uint32_t m, ok = 0;
        for (uint32_t s = pk_log_first(&l); s != pk_log_next(&l); s++) if (read_min(&l, s, &m) == 0 && m >= 600) ok++;
        CHECK(ok == 100, "header cut at byte %d: %u of 100 records readable", cut, ok);
        reopen(&l);
        CHECK(pk_log_next(&l) - pk_log_first(&l) >= 100, "header cut at byte %d: records survive a reboot", cut);
    }

    /* the clock steps back two minutes every hour for a week: no extra erases, the log keeps a full ring's worth */
    memset(flash, 0xFF, sizeof flash);
    reopen(&l);
    erases = 0;
    uint32_t t = 100000, n = 0;
    for (int h = 0; h < 7 * 24; h++) { for (int k = 0; k < 60; k++) { add(&l, t++); n++; } t -= 2; }
    CHECK(erases <= (int)(n / PK_LOG_PER_SECTOR) + 1, "clock steps back: %d erases for %u records", erases, n);
    CHECK(pk_log_next(&l) - pk_log_first(&l) >= (NSEC - 1) * PK_LOG_PER_SECTOR, "clock steps back: only %u kept",
          pk_log_next(&l) - pk_log_first(&l));

    /* a sector whose header was written but no record (power cut), then a clock earlier than that header */
    memset(flash, 0xFF, sizeof flash);
    reopen(&l);
    for (uint32_t i = 0; i < 560; i++) add(&l, 1000 + i);      /* fills sector 0, 50 into sector 1 */
    l.next = PK_LOG_PER_SECTOR;                                 /* force a new sector... */
    cut_after = 16;                                             /* ...whose header lands but whose record doesn't */
    { pk_log_rec_t r = rec_for(5000); pk_log_append(&l, 5000, &r); }
    cut_after = -1;
    reopen(&l);
    uint32_t next0 = pk_log_next(&l);
    add(&l, 4000);                                              /* earlier than that empty sector's header */
    uint32_t m;
    CHECK(read_min(&l, next0, &m) == 0 && m == 4000, "record after an empty sector: %u", m);
    reopen(&l);
    CHECK(pk_log_next(&l) == next0 + 1, "no sequence numbers reused: next %u, want %u", pk_log_next(&l), next0 + 1);

    /* a failed record write: the next record goes in the next slot and reads back */
    cut_after = 3;
    { pk_log_rec_t r = rec_for(4001); CHECK(pk_log_append(&l, 4001, &r) == -1, "cut record write reports an error"); }
    cut_after = -1;
    add(&l, 4002);
    CHECK(read_min(&l, next0 + 1, &m) == 1, "torn slot reads as lost");
    CHECK(read_min(&l, next0 + 2, &m) == 0 && m == 4002, "record after a torn slot without a reboot: %u", m);
}

/* Firmware 1.209 gives the last sectors of the minute log's area to a second log (the rest blocks). The area was
 * one minute log before: both must open cleanly on what is there, and neither may touch the other's sectors. */
static void two_logs(void)
{
    pk_log_t whole, minutes, blocks;
    memset(flash, 0xFF, sizeof flash);
    CHECK(pk_log_open(&whole, &ops, BASE, NSEC) == 0 && whole.empty, "two logs: fresh flash");
    for (uint32_t i = 0; i < 3 * PK_LOG_PER_SECTOR + 100; i++) add(&whole, 2000000 + i);      /* all four sectors used */
    /* now: minutes in sectors 0-1, blocks in sectors 2-3 */
    CHECK(pk_log_open(&minutes, &ops, BASE, 2) == 0 && !minutes.empty, "two logs: the minute log opens on its half");
    CHECK(pk_log_open_as(&blocks, &ops, BASE + 2 * PK_LOG_SECTOR, 2, PK_BLOCK_MAGIC) == 0, "two logs: the block log opens");
    CHECK(blocks.empty && pk_log_next(&blocks) == 0, "two logs: old minute sectors are no blocks (next %u)", pk_log_next(&blocks));
    uint32_t next_before = pk_log_next(&minutes), m; pk_log_rec_t r;
    CHECK(pk_log_read(&minutes, next_before - 1, &m, &r) == 0, "two logs: the minute log's newest record reads");
    uint8_t half[2 * PK_LOG_SECTOR];
    memcpy(half, flash, sizeof half);
    /* blocks go in, and come back */
    for (uint32_t i = 0; i < 700; i++) {
        pk_block_t b = { (uint8_t)(i % 256), (uint8_t)(50 + i % 40), (uint8_t)(48 + i % 30), (uint8_t)(i % 7), (uint8_t)(90 + i % 12), (uint8_t)(i % 8) };
        pk_log_rec_t rec = pk_block_pack(&b);
        CHECK(pk_log_append(&blocks, 3000000 + 10 * i, &rec) == 0, "two logs: block %u", i);
    }
    CHECK(memcmp(half, flash, sizeof half) == 0, "two logs: writing blocks changed the minute log's sectors");
    CHECK(pk_log_open_as(&blocks, &ops, BASE + 2 * PK_LOG_SECTOR, 2, PK_BLOCK_MAGIC) == 0 && pk_log_next(&blocks) == 700, "two logs: blocks after a restart: next %u", pk_log_next(&blocks));
    for (uint32_t i = pk_log_first(&blocks); i < 700; i += 13) {
        CHECK(pk_log_read(&blocks, i, &m, &r) == 0 && m == 3000000 + 10 * i, "two logs: block %u reads", i);
        pk_block_t b = pk_block_unpack(&r);
        CHECK(b.rmssd == (uint8_t)(i % 256) && b.bpm == 50 + i % 40 && b.breaths_x4 == 48 + i % 30 && b.odd_pct == i % 7 && b.ox == 90 + i % 12 && b.flags == i % 8,
              "two logs: block %u came back different", i);
    }
    /* minutes go on in their half, wrap round it, and never reach the blocks */
    uint8_t other[2 * PK_LOG_SECTOR];
    memcpy(other, flash + 2 * PK_LOG_SECTOR, sizeof other);
    for (uint32_t i = 0; i < 3 * PK_LOG_PER_SECTOR; i++) add(&minutes, 2100000 + i);
    CHECK(memcmp(other, flash + 2 * PK_LOG_SECTOR, sizeof other) == 0, "two logs: writing minutes changed the block log's sectors");
    CHECK(pk_log_open(&minutes, &ops, BASE, 2) == 0 && pk_log_read(&minutes, pk_log_next(&minutes) - 1, &m, &r) == 0 && m == 2100000 + 3 * PK_LOG_PER_SECTOR - 1,
          "two logs: the minute log after wrapping (last minute %u)", m);
    /* the minute log never reads a block as a minute, nor the block log a minute as a block */
    CHECK(pk_log_open(&whole, &ops, BASE, NSEC) == 0, "two logs: the old whole-area view still opens");
    for (uint32_t q = pk_log_first(&whole); q != pk_log_next(&whole); q++)
        if (pk_log_read(&whole, q, &m, &r) == 0) CHECK(m >= 2000000 && m < 2200000, "two logs: the minute log read a block (minute %u)", m);
}

int main(void)
{
    printf("log\n");
    memset(flash, 0x00, sizeof flash);   /* never-erased flash from the factory holds anything; zeros are worst */
    pk_log_t l;
    reopen(&l);
    CHECK(l.empty && pk_log_next(&l) == 0, "garbage flash opens as empty");

    /* a day of minutes from minute 1,000,000 */
    const uint32_t m0 = 1000000;
    for (uint32_t i = 0; i < 1000; i++) { pk_log_rec_t r = rec_for(m0 + i); CHECK(pk_log_append(&l, m0 + i, &r) == 0, "append %u", i); }
    CHECK(pk_log_next(&l) == 1000 && pk_log_first(&l) == 0, "1000 records: next %u first %u", pk_log_next(&l), pk_log_first(&l));
    for (uint32_t s = 0; s < 1000; s += 37) {
        uint32_t m; pk_log_rec_t r, want = rec_for(m0 + s);
        CHECK(pk_log_read(&l, s, &m, &r) == 0 && m == m0 + s && same(&r, &want), "read %u", s);
    }

    /* after a reset the log continues where it was */
    reopen(&l);
    CHECK(pk_log_next(&l) == 1000 && l.cur_minute == m0 + 999, "reopen: next %u minute %u", pk_log_next(&l), l.cur_minute);
    add(&l, m0 + 1000);
    { uint32_t m; pk_log_rec_t r; CHECK(pk_log_read(&l, 1000, &m, &r) == 0 && m == m0 + 1000, "append after reopen"); }

    /* the same minute twice keeps the first record */
    { pk_log_rec_t r = rec_for(5); CHECK(pk_log_append(&l, m0 + 1000, &r) == 0, "duplicate minute"); }
    CHECK(pk_log_next(&l) == 1001, "duplicate minute ignored");

    /* wrap: 4 sectors hold at most 2040; write 3000 and the oldest go */
    for (uint32_t i = 1001; i < 3000; i++) add(&l, m0 + i);
    uint32_t first = pk_log_first(&l);
    CHECK(pk_log_next(&l) == 3000, "next after wrap %u", pk_log_next(&l));
    CHECK(first > 3000 - 2040 && first <= 3000 - 3 * PK_LOG_PER_SECTOR, "first after wrap %u", first);
    { uint32_t m; pk_log_rec_t r; CHECK(pk_log_read(&l, first - 1, &m, &r) == -1, "overwritten record is gone"); }
    for (uint32_t s = first; s < 3000; s += 11) {
        uint32_t m; pk_log_rec_t r, want = rec_for(m0 + s);
        CHECK(pk_log_read(&l, s, &m, &r) == 0 && m == m0 + s && same(&r, &want), "read %u after wrap", s);
    }
    CHECK(pk_log_read(&l, 3000, &(uint32_t){0}, &(pk_log_rec_t){0}) == -1, "unwritten record");
    reopen(&l);
    CHECK(pk_log_next(&l) == 3000 && pk_log_first(&l) == first, "reopen after wrap");

    /* the clock jumps back an hour (phone corrected it): a new sector, times stay right */
    uint32_t back = m0 + 2940;
    { pk_log_rec_t r = rec_for(back); CHECK(pk_log_append(&l, back, &r) == 0, "append after clock jump"); }
    { uint32_t m; pk_log_rec_t r; CHECK(pk_log_read(&l, 3000, &m, &r) == 0 && m == back, "time after jump back: %u", m); }
    /* and a gap of three days (ring in a drawer) */
    uint32_t later = back + 3 * 1440;
    add(&l, later);
    { uint32_t m; pk_log_rec_t r; CHECK(pk_log_read(&l, 3001, &m, &r) == 0 && m == later, "time after gap: %u", m); }
    add(&l, later + 3000);   /* offset 3000 still fits */
    { uint32_t m; pk_log_rec_t r; CHECK(pk_log_read(&l, 3002, &m, &r) == 0 && m == later + 3000, "12-bit offset: %u", m); }

    /* a power cut half-way through a record: that record reads as lost, the ones after keep their times */
    uint32_t t = later + 3001;
    cut_after = 4;
    { pk_log_rec_t r = rec_for(t); CHECK(pk_log_append(&l, t, &r) == -1, "cut write reports an error"); }
    cut_after = -1;
    reopen(&l);   /* the ring restarts */
    for (uint32_t k = 1; k <= 3; k++) add(&l, t + k);
    {
        uint32_t m; pk_log_rec_t r;
        CHECK(pk_log_read(&l, 3003, &m, &r) == 1, "torn record reported as lost");
        CHECK(pk_log_read(&l, 3004, &m, &r) == 0 && m == t + 1, "record after the torn one: %u", m);
        CHECK(pk_log_read(&l, 3006, &m, &r) == 0 && m == t + 3, "and its time is right: %u", m);
    }

    /* a power cut while writing a new sector's header: the next start finds the previous sector */
    uint32_t before = pk_log_next(&l);
    l.next = PK_LOG_PER_SECTOR;           /* pretend the sector is full so the next append starts a new one */
    cut_after = 6;
    { pk_log_rec_t r = rec_for(t + 10); CHECK(pk_log_append(&l, t + 10, &r) == -1, "cut header write"); }
    cut_after = -1;
    reopen(&l);
    CHECK(pk_log_next(&l) == before, "after a torn header: next %u, was %u", pk_log_next(&l), before);
    { pk_log_rec_t r = rec_for(t + 11); CHECK(pk_log_append(&l, t + 11, &r) == 0, "append after torn header"); }

    /* wear: a sector is erased about once per 510 records (plus the forced and clock-jump sectors above) */
    CHECK(erases <= (int)(pk_log_next(&l) / PK_LOG_PER_SECTOR) + 4, "%d erases for %u records", erases, pk_log_next(&l));
    edge_cases();
    two_logs();
    printf(check_failures ? "log: %d FAILED\n" : "log: ok\n", check_failures);
    return check_failures != 0;
}
