/* Blood oxygen: core/pk_spo2.c against stock's own routine (the signals and stock's answers in tests/data/spo2 were
 * made by image/tests/emu/spo2_oracle.py), and what must give no value. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include "../core/pk_spo2.h"
#include "check.h"

int check_failures;

static const uint8_t table[30] = {79, 80, 80, 81, 81, 82, 82, 83, 83, 84, 84, 85, 85, 86, 87, 88, 88, 89, 90, 91, 92, 93, 94, 95, 95, 96, 97, 98, 98, 99};
static int percent_of(long x1024)
{
    long x = x1024 >> 10;
    if (x < 70) return 0;
    return table[(x > 99 ? 99 : x) - 70];
}

static void stock_case(const char *name)
{
    char path[128], line[128];
    snprintf(path, sizeof path, "tests/data/spo2/%s.txt", name);
    FILE *f = fopen(path, "r");
    CHECK(f != NULL, "%s is missing", path);
    if (!f) return;
    int o_r = 0, o_i = 0, stock_bpm = 0, stock_percent = 0, n = 0;
    long made_x = 0, stock_x = 0;
    pk_spo2_t s;
    pk_spo2_reset(&s);
    while (fgets(line, sizeof line, f)) {
        int a, b;
        if (line[0] == '#') continue;
        if (sscanf(line, "offsets %d %d", &o_r, &o_i) == 2) { pk_spo2_offsets(&s, (uint8_t)o_r, (uint8_t)o_i); continue; }
        if (sscanf(line, "made_x %ld", &made_x) == 1 || sscanf(line, "stock_x %ld", &stock_x) == 1
            || sscanf(line, "stock_percent %d", &stock_percent) == 1 || sscanf(line, "stock_bpm %d", &stock_bpm) == 1) continue;
        if (sscanf(line, "%d %d", &a, &b) == 2) { pk_spo2_feed(&s, a, b); n++; }
    }
    fclose(f);
    long x = pk_spo2_x(&s);
    int v = pk_spo2_value(&s), bpm = pk_spo2_bpm(&s);
    printf("%-16s %4d frames: x %6.1f (made %6.1f, stock %6.1f)  %2d %% (stock %2d)  %3d bpm (stock %3d)  windows %d of %d\n",
           name, n, x / 1024.0, made_x / 1024.0, stock_x / 1024.0, v, stock_percent, bpm, stock_bpm, s.nval, s.windows);
    CHECK(s.nval >= 5, "%s: %d windows counted of %d", name, s.nval, s.windows);
    /* the ratio the signal was made with, to half a unit of x */
    CHECK(labs(x - made_x) <= 512, "%s: x %ld, made with %ld", name, x, made_x);
    /* stock's own figure for the same signal (given where its constant stood at 136000), to one unit */
    if (stock_x) CHECK(labs(x - stock_x) <= 1024, "%s: x %ld, stock %ld", name, x, stock_x);
    CHECK(v == percent_of(made_x), "%s: %d %%, the table gives %d", name, v, percent_of(made_x));
    /* stock's last answer is its table value smoothed down from 99: never below ours, at most 3 above; a result of
     * 99 it shows as 97-99 */
    if (v == 99) CHECK(stock_percent >= 97, "%s: 99 here, stock %d", name, stock_percent);
    else if (v) CHECK(stock_percent >= v && stock_percent <= v + 3, "%s: %d here, stock %d", name, v, stock_percent);
    CHECK(abs(bpm - stock_bpm) <= 8, "%s: %d bpm, stock %d", name, bpm, stock_bpm);
}

static uint32_t rng = 12345;
static int noise(int amp) { rng = rng * 1103515245u + 12345u; return (int)((rng >> 16) % (2 * amp + 1)) - amp; }

/* a made-up finger: a 72-a-minute pulse of `ac` counts on infrared and `ratio` times that on red */
static void feed_pulse(pk_spo2_t *s, int frames, double ratio, double ac, int noise_amp)
{
    for (int k = 0; k < frames; k++) {
        double p = sin(2 * 3.14159265358979 * 1.2 * k / 25.0);
        pk_spo2_feed(s, 250000 + (int)(ac * ratio * p) + noise(noise_amp), 250000 + (int)(ac * p) + noise(noise_amp));
    }
}

int main(void)
{
    static const char *cases[] = {"sine_r060", "sine_r080", "real_r090", "real_r100_noise", "real_r110", "levels_r095",
                                  "levels_r105", "small_r072", "offsets_r085"};
    for (unsigned k = 0; k < sizeof cases / sizeof cases[0]; k++) stock_case(cases[k]);

    pk_spo2_t s;
    /* a result below the table (stock would show 79, then send 92): no value */
    {
        FILE *f = fopen("tests/data/spo2/real_r130.txt", "r"); char line[128]; int a, b, o1, o2;
        pk_spo2_reset(&s);
        CHECK(f != NULL, "real_r130.txt is missing");
        while (f && fgets(line, sizeof line, f)) {
            if (sscanf(line, "offsets %d %d", &o1, &o2) == 2) pk_spo2_offsets(&s, (uint8_t)o1, (uint8_t)o2);
            else if (line[0] >= '0' && line[0] <= '9' && sscanf(line, "%d %d", &a, &b) == 2) pk_spo2_feed(&s, a, b);
        }
        if (f) fclose(f);
        CHECK(s.nval >= 5 && pk_spo2_x(&s) < 70 * 1024 && pk_spo2_value(&s) == 0, "below the table: x %d, value %d", (int)pk_spo2_x(&s), pk_spo2_value(&s));
    }
    /* fewer than three windows: nothing yet; from the third on, a value */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    feed_pulse(&s, PK_SPO2_SETTLE + 6 + 2 * PK_SPO2_WIN, 0.8, 1500, 0);
    CHECK(s.nval == 2 && pk_spo2_value(&s) == 0, "two windows: %d held, value %d", s.nval, pk_spo2_value(&s));
    feed_pulse(&s, PK_SPO2_WIN, 0.8, 1500, 0);
    CHECK(s.nval == 3 && pk_spo2_value(&s) == 95, "three windows: %d held, value %d", s.nval, pk_spo2_value(&s));
    CHECK(pk_spo2_bpm(&s) >= 70 && pk_spo2_bpm(&s) <= 74, "bpm %d", pk_spo2_bpm(&s));

    /* sensor noise alone (a ring on a table that reflects): nothing */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    for (int k = 0; k < 1200; k++) pk_spo2_feed(&s, 250000 + noise(40), 250000 + noise(40));
    CHECK(s.nval == 0 && pk_spo2_value(&s) == 0, "noise: %d windows counted", s.nval);
    CHECK(s.why[PK_SPO2_NOT_ALIKE] + s.why[PK_SPO2_NO_PULSE] == s.windows, "noise: not all turned down for the pulse");

    /* a pulse buried in noise on red: the channels don't move together */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    for (int k = 0; k < 1200; k++) {
        double p = sin(2 * 3.14159265358979 * 1.2 * k / 25.0);
        pk_spo2_feed(&s, 250000 + (int)(100 * p) + noise(400), 250000 + (int)(1500 * p));
    }
    CHECK(s.nval == 0 && s.why[PK_SPO2_NOT_ALIKE] == s.windows, "buried: %d counted, %d not alike of %d", s.nval, s.why[PK_SPO2_NOT_ALIKE], s.windows);

    /* both channels wander together without a beat (a hand shifting on the sensor): alike, but nothing repeats */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    { int w = 0; for (int k = 0; k < 1200; k++) { w += noise(300); if (w > 60000) w = 60000; if (w < -60000) w = -60000; pk_spo2_feed(&s, 250000 + w, 250000 + w); } }
    CHECK(s.nval <= 1, "wander: %d windows counted of %d", s.nval, s.windows);
    CHECK(pk_spo2_value(&s) == 0, "wander: value %d", pk_spo2_value(&s));

    /* a hand kept still enough (under the limit): the windows count */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    for (int k = 0; k < 12; k++) { pk_spo2_moved(&s, PK_SPO2_MOVED_MAX / 2); feed_pulse(&s, 100, 0.8, 1500, 0); }
    CHECK(s.nval >= 5 && s.why[PK_SPO2_MOVED] == 0, "still: %d counted, %d moved", s.nval, s.why[PK_SPO2_MOVED]);

    /* a moving hand: the window is dropped, however good the signal */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    for (int k = 0; k < 12; k++) { pk_spo2_moved(&s, 100); feed_pulse(&s, 50, 0.8, 1500, 0); pk_spo2_moved(&s, 100); feed_pulse(&s, 50, 0.8, 1500, 0); }
    CHECK(s.nval == 0 && s.why[PK_SPO2_MOVED] == s.windows && s.windows >= 10, "moved: %d counted, %d moved of %d", s.nval, s.why[PK_SPO2_MOVED], s.windows);

    /* an offset of 0 leaves no sound level (stock's routine gives up there too) */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 0, 19);
    feed_pulse(&s, 1200, 0.8, 1500, 0);
    CHECK(s.nval == 0 && s.why[PK_SPO2_NO_LEVEL] == s.windows, "offset 0: %d counted", s.nval);

    /* a new offset in the middle of a window: that window starts again, after the settling time */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    feed_pulse(&s, PK_SPO2_SETTLE + 6 + 50, 0.8, 1500, 0);
    pk_spo2_offsets(&s, 20, 19);
    CHECK(s.n == 0 && s.settle == PK_SPO2_SETTLE, "offset change: n %d, settle %d", s.n, s.settle);
    feed_pulse(&s, PK_SPO2_SETTLE + PK_SPO2_WIN - 1, 0.8, 1500, 0);
    CHECK(s.windows == 0, "offset change: a window finished early");
    feed_pulse(&s, 1, 0.8, 1500, 0);
    CHECK(s.windows == 1, "offset change: %d windows", s.windows);

    /* a huge swing on red beside a faint pulse on infrared (found in review: the scaled infrared sum became 0 and
     * was divided by): no value */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 19, 19);
    for (int k = 0; k < 1200; k++) {
        double p = sin(2 * 3.14159265358979 * 1.2 * k / 25.0);
        pk_spo2_feed(&s, (int)(1000000 * p), 250000 + (int)(30 * p));
    }
    CHECK(s.nval == 0 && pk_spo2_value(&s) == 0, "red huge, infrared faint: %d windows counted", s.nval);

    /* the largest words the sensor can give don't overflow anything */
    pk_spo2_reset(&s); pk_spo2_offsets(&s, 199, 199);
    for (int k = 0; k < 1200; k++) pk_spo2_feed(&s, (k / 10) % 2 ? 1048575 : -1048576, (k / 10) % 2 ? 1048575 : -1048576);
    CHECK(pk_spo2_value(&s) == 0 || pk_spo2_value(&s) >= 79, "extremes: value %d", pk_spo2_value(&s));

    printf("spo2: %s\n", check_failures ? "FAILED" : "ok");
    return check_failures != 0;
}
