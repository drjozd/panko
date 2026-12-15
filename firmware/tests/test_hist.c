/* Stock-format history (10 steps, 16 heart rate) from the minute log on a simulated flash. */
#include <stdlib.h>
#include <string.h>
#include "check.h"
#include "../core/pk_hist.h"

int check_failures;

#define BASE 0x51000u
#define NSEC 19
static uint8_t flash[NSEC * PK_LOG_SECTOR];
static int f_read(uint32_t a, void *b, uint32_t n) { memcpy(b, flash + (a - BASE), n); return 0; }
static int f_write(uint32_t a, const void *b, uint32_t n) { const uint8_t *p = b; for (uint32_t i = 0; i < n; i++) flash[a - BASE + i] &= p[i]; return 0; }
static int f_erase(uint32_t a) { memset(flash + (a - BASE), 0xFF, PK_LOG_SECTOR); return 0; }
static const pk_flash_ops_t ops = { f_read, f_write, f_erase };

static uint32_t get32(const uint8_t *s) { return s[0] | (s[1] << 8) | ((uint32_t)s[2] << 16) | ((uint32_t)s[3] << 24); }

/* steps in UTC minute m (deterministic), heart rate every 10 minutes */
static uint8_t steps_at(uint32_t m) { return (m % 97) < 20 ? (uint8_t)(m % 50 + 1) : 0; }
static uint8_t hr_at(uint32_t m) { return m % 10 == 3 ? (uint8_t)(55 + m % 30) : 0; }

int main(void)
{
    printf("hist\n");
    memset(flash, 0xFF, sizeof flash);
    pk_log_t l; pk_log_open(&l, &ops, BASE, NSEC);
    const int32_t off = 11 * 60;                       /* Sydney, summer */
    const uint32_t now_utc = 29926729;                  /* 25 Nov 2026 10:49 UTC = 21:49 local */
    const uint32_t start = now_utc - 5 * 1440;
    for (uint32_t m = start; m < now_utc; m++) {
        pk_log_rec_t r = { steps_at(m), hr_at(m), 10, 0, 0, 80 };
        pk_log_append(&l, m, &r);
    }
    const uint32_t now_local = now_utc + off;
    for (int d = 0; d < 7; d++) {
        uint32_t day_local = (now_local / 1440 - d) * 1440;
        uint32_t want_steps = 0, want_hr = 0;
        for (uint32_t m = day_local - off; m < day_local - off + 1440; m++)
            if (m >= start && m < now_utc) { want_steps += steps_at(m); want_hr += hr_at(m) != 0; }
        pk_hist_t h; uint8_t p[20]; int st;
        pk_hist_start(&h, &l, 0x10, (uint8_t)d, now_local, off);
        uint32_t got = 0, blocks = 0, last_ts = 0; int order_ok = 1, in_day = 1, zero_block = 0, calls = 0;
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            calls++;
            if (st == 2) continue;
            if (p[0] == 0x11) continue;
            CHECK(p[0] == 0x10, "day %d: packet %02x", d, p[0]);
            uint32_t ts = get32(p + 1), sum = 0;
            for (int i = 0; i < 15; i++) sum += p[5 + i];
            if (sum == 0) { zero_block = ts == (day_local + 23 * 60 + 45) * 60; continue; }
            if (ts % 900 || ts < day_local * 60 || ts >= (day_local + 1440) * 60) in_day = 0;
            if (ts <= last_ts) order_ok = 0;
            last_ts = ts; got += sum; blocks++;
            for (int i = 0; i < 15; i++) if (p[5 + i] != steps_at(ts / 60 + i - off)) { CHECK(0, "day %d: block %u minute %d", d, ts, i); break; }
        }
        pk_hist_start(&h, &l, 0x16, (uint8_t)d, now_local, off);
        uint32_t hr_n = 0, header = 0xFFFF; int ended = 0, hr_ok = 1;
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st == 2) continue;
            CHECK(p[0] == 0x16, "hr packet %02x", p[0]);
            if (p[1] == 0xf0) header = p[6] | (p[7] << 8);
            else if (p[1] == 0xff) ended = 1;
            else { hr_n++; uint32_t ts = get32(p + 2); if (p[8] != hr_at(ts / 60 - off) || p[19] != p[8]) hr_ok = 0; }
        }
        printf("  day %d: steps %u/%u in %u blocks (%d calls), heart rate %u/%u (header %u)\n", d, got, want_steps, blocks, calls, hr_n, want_hr, header);
        CHECK(got == want_steps, "day %d steps", d);
        CHECK(zero_block, "day %d: the 23:45 block", d);
        CHECK(order_ok && in_day, "day %d: block order/range", d);
        CHECK(hr_n == want_hr && header == want_hr && ended && hr_ok, "day %d heart rate", d);
    }
    /* sleep: a night of near-stillness (movement 0-2, a turn every 40 minutes), worn (heart rate every 10 minutes),
     * between busy evenings and mornings; then a day on the table (movement 0, no heart rate) */
    memset(flash, 0xFF, sizeof flash);
    pk_log_open(&l, &ops, BASE, NSEC);
    {
        uint32_t day0 = (now_local / 1440) * 1440 - 1440;           /* yesterday, local midnight */
        for (uint32_t lm = day0 - 180; lm < day0 + 1440; lm++) {
            uint32_t h24 = (lm - day0 + 1440) % 1440;               /* minutes since local midnight */
            int night = lm >= day0 && h24 < 7 * 60;                 /* 00:00-07:00 */
            int table = lm >= day0 && h24 >= 12 * 60;               /* from noon: on the table */
            pk_log_rec_t r = {0};
            int deep_part = h24 >= 60 && h24 < 180;                 /* 01:00-03:00: stiller */
            r.motion = night ? (uint8_t)((h24 % 40 == 0) ? 60 : deep_part ? 0 : (h24 % 7 == 0) ? 12 : h24 % 3) : table ? 0 : 120;
            r.hr = (!table && h24 % 30 == 3) ? 58 : 0;             /* the default automatic reading */
            r.steps = (!night && !table && h24 % 7 == 0) ? 12 : 0;
            pk_log_append(&l, lm - off, &r);
        }
        pk_hist_t h; uint8_t p[20]; int st; uint32_t asleep = 0, deep = 0, day_sleep = 0, table_sleep = 0;
        pk_hist_start(&h, &l, 0x10, 1, now_local, off);
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st == 2 || p[0] != 0x11) continue;
            uint32_t ts = get32(p + 1) / 60;
            for (int i = 0; i < 15; i++) {
                uint32_t h24 = (ts + i) % 1440;
                if (!p[5 + i]) continue;
                asleep++; if (p[5 + i] >= 80) deep++;
                if (h24 >= 7 * 60 + 10 && h24 < 12 * 60) day_sleep++;
                if (h24 >= 12 * 60) table_sleep++;
            }
        }
        printf("  sleep: %u minutes asleep (%u deep) of a 420-minute night; %u asleep in the busy morning, %u on the table\n",
               asleep, deep, day_sleep, table_sleep);
        CHECK(asleep - table_sleep >= 380 && asleep - table_sleep <= 422, "night: %u minutes asleep", asleep - table_sleep);
        CHECK(deep > 0 && deep < asleep, "night: %u deep", deep);
        CHECK(day_sleep == 0, "sleep in the busy morning: %u", day_sleep);
        CHECK(table_sleep <= 60, "sleep on the table: %u minutes (the first hour can't be told from still sleep)", table_sleep);
    }

    /* a real night: the ring's own log of 25-26 Nov 2026 (in bed around 23:45, up at 05:53) */
    memset(flash, 0xFF, sizeof flash);
    pk_log_open(&l, &ops, BASE, NSEC);
    {
        FILE *f = fopen("tests/data/night_26nov.txt", "r");
        if (!f) { printf("cannot open tests/data/night_26nov.txt\n"); return 2; }
        char line[128]; unsigned long mi, st, hr, mo; uint32_t last_min = 0;
        while (fgets(line, sizeof line, f)) {
            if (line[0] == '#' || sscanf(line, "%lu %lu %lu %lu", &mi, &st, &hr, &mo) != 4) continue;
            pk_log_rec_t r = { (uint8_t)st, (uint8_t)hr, (uint8_t)mo, 0, 0, 0 };
            pk_log_append(&l, (uint32_t)mi, &r); last_min = (uint32_t)mi;
        }
        fclose(f);
        uint32_t asleep = 0, deep = 0, first = 0, last = 0, evening = 0;
        for (int d = 1; d >= 0; d--) {
            pk_hist_t h; uint8_t p[20]; int st2;
            pk_hist_start(&h, &l, 0x10, (uint8_t)d, last_min + off + 1, off);
            while ((st2 = pk_hist_next(&h, &l, p, 300)) != 0) {
                if (st2 == 2 || p[0] != 0x11) continue;
                uint32_t ts = get32(p + 1) / 60;
                if (getenv("DUMP")) { printf("    %02u:%02u ", (ts % 1440) / 60, ts % 60); for (int i = 0; i < 15; i++) putchar(p[5 + i] == 99 ? 'D' : p[5 + i] ? 'l' : '.'); putchar('\n'); }
                for (int i = 0; i < 15; i++) {
                    if (!p[5 + i]) continue;
                    CHECK(p[5 + i] == 40 || p[5 + i] == 99, "code %u", p[5 + i]);
                    asleep++; if (p[5 + i] == 99) deep++;
                    uint32_t h24 = (ts + i) % 1440;
                    if (h24 >= 12 * 60) evening++;
                    if (!first) first = h24;
                    last = h24;
                }
            }
        }
        printf("  night of 25-26 Nov: asleep %u min (%u deep, %u%%), first %02u:%02u, last %02u:%02u, %u min before midnight\n",
               asleep, deep, asleep ? 100 * deep / asleep : 0, first / 60, first % 60, last / 60, last % 60, evening);
        CHECK(asleep >= 300 && asleep <= 335, "night: %u minutes asleep", asleep);
        CHECK(deep >= 75 && deep <= 120, "night: %u deep", deep);
        CHECK(evening == 0 && first >= 5 && first <= 15, "night: asleep from %02u:%02u, %u min in the evening", first / 60, first % 60, evening);
        CHECK(last >= 5 * 60 + 45 && last <= 5 * 60 + 53, "night: asleep until %02u:%02u", last / 60, last % 60);
    }

    /* wear (firmware 1.209): a night on the finger measured in two-minute windows every ten minutes, a failed
     * window at 03:00-03:01, up at 07:30, the ring taken off at 07:45 and left lying still until 11:00 (as on the
     * morning of 26 Nov 2026). Off the finger: either a reading every minute with a false heart rate now and then
     * (variant 0), or only the two-minute windows, all failing (variant 1). */
    for (int variant = 0; variant < 2; variant++) {
        memset(flash, 0xFF, sizeof flash);
        pk_log_open(&l, &ops, BASE, NSEC);
        uint32_t day0 = (now_local / 1440) * 1440 - 1440, night_hr = 0;
        for (uint32_t lm = day0; lm < day0 + 1440; lm++) {
            uint32_t h24 = lm - day0;
            pk_log_rec_t r = {0};
            if (h24 < 450) {                                         /* asleep */
                r.motion = (uint8_t)((h24 % 45 == 20) ? 50 : h24 % 3);
                if (h24 % 10 < 2) { r.flags |= PK_LOG_TRIED; if (h24 < 180 || h24 > 181) { r.hr = (uint8_t)(52 + h24 % 6); night_hr++; } }
            } else if (h24 < 465) {                                  /* up and about */
                r.motion = 200; r.steps = 20;
                r.flags |= PK_LOG_TRIED;
            } else if (h24 < 660) {                                  /* off the finger, lying still */
                r.motion = 0;
                if (variant == 0) { r.flags |= PK_LOG_TRIED; if (h24 % 29 == 5) r.hr = 125; }
                else if (h24 % 10 < 2) r.flags |= PK_LOG_TRIED;
            } else {                                                 /* worn again, an ordinary day */
                r.motion = 150; r.steps = (h24 % 5 == 0) ? 30 : 0;
                r.flags |= PK_LOG_TRIED; if (h24 % 2 == 0) r.hr = 80;
            }
            pk_log_append(&l, lm - off, &r);
        }
        pk_hist_t h; uint8_t p[20]; int st; uint32_t night = 0, off_finger = 0, first_off = 0, later = 0;
        pk_hist_start(&h, &l, 0x10, 1, now_local, off);
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st == 2 || p[0] != 0x11) continue;
            uint32_t ts = (get32(p + 1) / 60) % 1440;
            for (int i = 0; i < 15; i++) {
                if (!p[5 + i]) continue;
                uint32_t h24 = ts + i;
                if (h24 < 450) night++; else if (h24 >= 465 && h24 < 660) { off_finger++; if (h24 < 480) first_off++; } else later++;
            }
        }
        printf("  wear, variant %d: %u minutes asleep at night, %u counted as sleep off the finger (%u of them in the first block)\n", variant, night, off_finger, first_off);
        CHECK(night >= 425, "wear %d: %u minutes asleep of a 450-minute night (one failed window must not cut it)", variant, night);
        CHECK(variant == 0 ? off_finger == 0 : (off_finger <= 15 && off_finger == first_off), "wear %d: %u minutes of sleep off the finger", variant, off_finger);
        CHECK(later == 0, "wear %d: %u minutes of sleep in the day", variant, later);
        /* the heart rates sent: the night's and the day's, none of the false ones off the finger */
        uint32_t sent = 0, night_sent = 0, false_sent = 0, counted = 0;
        pk_hist_start(&h, &l, 0x16, 1, now_local, off);
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st == 2) continue;
            if (p[1] == 0xf0) counted = p[6] | (p[7] << 8);
            if (p[1] != 0xa0) continue;
            uint32_t h24 = (get32(p + 2) / 60) % 1440;
            sent++;
            if (h24 < 450) night_sent++;
            if (h24 >= 465 && h24 < 660) false_sent++;
        }
        printf("  wear, variant %d: %u heart rates sent (%u announced), %u of the night's %u, %u from off the finger\n", variant, sent, counted, night_sent, night_hr, false_sent);
        CHECK(night_sent == night_hr, "wear %d: %u of the night's %u heart rates sent", variant, night_sent, night_hr);
        CHECK(false_sent == 0, "wear %d: %u false heart rates sent", variant, false_sent);
        CHECK(counted == sent, "wear %d: %u announced, %u sent", variant, counted, sent);
    }
    /* wear with readings half an hour apart (found by review of 1.209): the ring on a table, off the charger, from
     * midnight to 07:00 with only the backed-off windows trying (two minutes in thirty, nothing found), then worn
     * for an active day with one reading every half hour. Every heart rate of the day must be sent, none of the
     * night counted as sleep past the first hour. */
    {
        memset(flash, 0xFF, sizeof flash);
        pk_log_open(&l, &ops, BASE, NSEC);
        uint32_t day0 = (now_local / 1440) * 1440 - 1440, day_hr = 0;
        for (uint32_t lm = day0; lm < day0 + 1440; lm++) {
            uint32_t h24 = lm - day0;
            pk_log_rec_t r = {0};
            if (h24 < 420) { if (h24 % 30 < 2) r.flags |= PK_LOG_TRIED; }
            else { r.motion = 150; r.steps = (h24 % 5 == 0) ? 30 : 0; if (h24 % 30 == 7) { r.hr = 80; day_hr++; } }
            pk_log_append(&l, lm - off, &r);
        }
        pk_hist_t h; uint8_t p[20]; int st; uint32_t sent = 0, counted = 0, asleep = 0, late = 0;
        pk_hist_start(&h, &l, 0x16, 1, now_local, off);
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st == 2) continue;
            if (p[1] == 0xf0) counted = p[6] | (p[7] << 8);
            if (p[1] == 0xa0) sent++;
        }
        pk_hist_start(&h, &l, 0x10, 1, now_local, off);
        while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st == 2 || p[0] != 0x11) continue;
            uint32_t ts = (get32(p + 1) / 60) % 1440;
            for (int i = 0; i < 15; i++) if (p[5 + i]) { asleep++; if (ts + i >= 60) late++; }
        }
        printf("  wear, sparse readings: %u of %u heart rates sent (%u announced), %u minutes of sleep on the table (%u after 01:00)\n", sent, day_hr, counted, asleep, late);
        CHECK(sent == day_hr && counted == sent, "sparse readings: %u of %u heart rates sent, %u announced", sent, day_hr, counted);
        CHECK(late == 0, "sparse readings: %u minutes of sleep on a table after the first hour", late);
    }

    /* the number announced for 16 against the packets sent, with the clock stepping back across block boundaries
     * (found by review of 1.209): a block met twice can be judged worn once and off once */
    {
        uint32_t x = 12345, bad = 0, days_with_steps = 0, late = 0;
        for (int trial = 0; trial < 300; trial++) {
            memset(flash, 0xFF, sizeof flash);
            pk_log_open(&l, &ops, BASE, NSEC);
            uint32_t day0 = (now_local / 1440) * 1440 - 1440, lm = day0;
            int stepped = 0;
            for (int n = 0; n < 1500 && lm < day0 + 1440; n++, lm++) {
                x = x * 1664525u + 1013904223u;
                pk_log_rec_t r = {0};
                uint32_t mode = ((lm - day0) / 40 + (x >> 28)) % 3;      /* worn, off with a false one, sparse */
                if (mode == 0) { r.flags |= PK_LOG_TRIED; if ((x >> 8) % 10) r.hr = 60; }
                else if (mode == 1) { r.flags |= PK_LOG_TRIED; if ((x >> 8) % 30 == 0) r.hr = 120; }
                else if ((x >> 8) % 12 == 0) r.hr = 70;
                pk_log_append(&l, lm - off, &r);
                if ((x >> 16) % 200 == 0 && lm > day0 + 30) { lm -= 1 + (x >> 20) % 25; stepped = 1; }
            }
            days_with_steps += (uint32_t)stepped;
            pk_hist_t h; uint8_t p[20]; int st; uint32_t sent = 0, counted = 0;
            pk_hist_start(&h, &l, 0x16, 1, now_local, off);
            while ((st = pk_hist_next(&h, &l, p, 300)) != 0) {
                if (st == 2) continue;
                if (p[1] == 0xf0) counted = p[6] | (p[7] << 8);
                if (p[1] == 0xa0) sent++;
            }
            if (sent != counted) bad++;
            /* and with minutes logged while the answer is on its way (today's history, the ring worn) */
            pk_hist_start(&h, &l, 0x16, 1, now_local, off);
            sent = 0; counted = 0;
            uint32_t extra = day0 + 1400, calls = 0;
            while ((st = pk_hist_next(&h, &l, p, 7)) != 0) {
                pk_log_rec_t r = {0}; r.hr = 66; r.flags = PK_LOG_TRIED;
                if (++calls % 25 == 0 && extra < day0 + 1440) pk_log_append(&l, extra++ - off, &r);
                if (st == 2) continue;
                if (p[1] == 0xf0) counted = p[6] | (p[7] << 8);
                if (p[1] == 0xa0) sent++;
            }
            if (sent != counted) late++;
        }
        CHECK(late == 0, "16 count: %u days sent a different number when minutes were logged meanwhile", late);
        printf("  16 count: %u of 300 made-up days had clock steps back, %u announced a different number than sent\n", days_with_steps, bad);
        CHECK(days_with_steps > 100 && bad == 0, "16 count: %u days announced a number other than sent", bad);
    }

    /* the wear rule itself */
    {
        uint8_t worn = 1, doubt = 0;
        CHECK(pk_hist_wear(0, 0, &worn, &doubt) == 1 && !doubt, "no reading says nothing");
        CHECK(pk_hist_wear(0, 2, &worn, &doubt) == 1 && doubt, "one window without a pulse: still worn, in doubt");
        CHECK(pk_hist_wear(2, 2, &worn, &doubt) == 1 && !doubt, "a good window clears the doubt");
        CHECK(pk_hist_wear(0, 4, &worn, &doubt) == 1 && pk_hist_wear(1, 2, &worn, &doubt) == 0, "two poor blocks: off");
        CHECK(pk_hist_wear(0, 0, &worn, &doubt) == 0, "off stays off without readings");
        CHECK(pk_hist_wear(0, 1, &worn, &doubt) == 0, "and with a single reading that found nothing");
        /* readings half an hour apart: one to a block (found by review: off used to stick all day) */
        CHECK(pk_hist_wear(1, 1, &worn, &doubt) == 1 && !doubt, "a single reading with a heart rate: worn again");
        CHECK(pk_hist_wear(0, 1, &worn, &doubt) == 1 && doubt, "a single miss: in doubt");
        CHECK(pk_hist_wear(0, 0, &worn, &doubt) == 1 && doubt, "a block without readings keeps the doubt");
        CHECK(pk_hist_wear(0, 1, &worn, &doubt) == 0, "a second single miss: off");
        CHECK(pk_hist_wear(2, 6, &worn, &doubt) == 1, "a pulse in a third of the readings: worn again");
        CHECK(pk_hist_wear(1, 15, &worn, &doubt) == 0, "one false heart rate in fifteen readings: off at once");
        worn = 1; doubt = 0;
        CHECK(pk_hist_wear(2, 15, &worn, &doubt) == 1 && doubt, "two in fifteen: in doubt");
        CHECK(pk_hist_wear(4, 15, &worn, &doubt) == 1 && !doubt, "four in fifteen (a moving hand): worn");
    }

    /* the iterator across a sector started early (a gap > 4095 minutes, then a clock step back) */
    memset(flash, 0xFF, sizeof flash);
    pk_log_open(&l, &ops, BASE, NSEC);
    uint32_t m = 1000000, n_app = 0;
    for (int i = 0; i < 100; i++, n_app++) { pk_log_rec_t r = {1, 0, 0, 0, 0, 0}; pk_log_append(&l, m++, &r); }
    m += 5000;
    for (int i = 0; i < 600; i++, n_app++) { pk_log_rec_t r = {1, 0, 0, 0, 0, 0}; pk_log_append(&l, m++, &r); }
    m -= 300;
    for (int i = 0; i < 50; i++, n_app++) { pk_log_rec_t r = {1, 0, 0, 0, 0, 0}; pk_log_append(&l, m++, &r); }
    pk_log_iter_t it; uint32_t seq, mm, cnt = 0, last = 0; pk_log_rec_t r; int ordered = 1;
    pk_log_iter_start(&l, &it);
    while (pk_log_iter_next(&l, &it, &seq, &mm, &r)) { if (cnt && seq != last + 1) ordered = 0; last = seq; cnt++; }
    uint32_t viaread = 0;
    for (uint32_t q = pk_log_first(&l); q != pk_log_next(&l); q++) { pk_log_rec_t rr; uint32_t mi; if (pk_log_read(&l, q, &mi, &rr) == 0) viaread++; }
    printf("  iterator across early sectors: %u of %u records (pk_log_read finds %u)\n", cnt, n_app, viaread);
    CHECK(cnt == n_app && viaread == n_app && ordered, "iterator: %u, read %u, appended %u", cnt, viaread, n_app);
    /* the grade bytes of a 16 a0 packet (firmware 1.210): byte 6 bit 1 for a reading on a moving hand, byte 7 the
     * minute's movement count; a reading on a still hand keeps stock's zero in byte 6 */
    memset(flash, 0xFF, sizeof flash);
    pk_log_open(&l, &ops, BASE, NSEC);
    {
        uint32_t day0 = 20800u * 1440u, seen = 0;
        for (uint32_t m = 0; m < 30; m++) {
            pk_log_rec_t r = { 0, (uint8_t)(m % 3 == 0 ? 70 + m : 0), (uint8_t)(m * 5), 0, 0, 0 };
            if (r.hr) r.flags = (uint8_t)(PK_LOG_WORN | (m % 6 == 0 ? PK_LOG_MOVING : 0));
            pk_log_append(&l, day0 + 600 + m, &r);
        }
        pk_hist_t h; uint8_t p[20]; int st2;
        pk_hist_start(&h, &l, 0x16, 0, day0 + 700, 0);
        while ((st2 = pk_hist_next(&h, &l, p, 300)) != 0) {
            if (st2 == 2 || p[1] != 0xa0) continue;
            uint32_t m = get32(p + 2) / 60u - day0 - 600;
            seen++;
            CHECK(p[8] == 70 + m && p[19] == 70 + m, "minute %u: heart rate %u", m, p[8]);
            CHECK(p[6] == (m % 6 == 0 ? 0x02 : 0), "minute %u: grade byte %02x", m, p[6]);
            CHECK(p[7] == m * 5, "minute %u: movement byte %u", m, p[7]);
        }
        CHECK(seen == 10, "grade bytes: %u heart-rate packets", seen);
    }

    printf(check_failures ? "hist: %d FAILED\n" : "hist: ok\n", check_failures);
    return check_failures != 0;
}
