/* Heart rate from the recorded pulse (tests/data, firmware V124, 24 Nov 2026). */
#include <math.h>
#include <stdlib.h>
#include "check.h"
#include "../core/pk_hr.h"

int check_failures;

static void run_scaled(const char *name, int want_lo, int want_hi, int min_present, int scale_pct)
{
    char p[256]; snprintf(p, sizeof p, "tests/data/%s.txt", name);
    FILE *f = fopen(p, "r"); if (!f) { printf("cannot open %s\n", p); exit(2); }
    pk_hr_t h; pk_hr_reset(&h);
    char line[128]; long t, v; int n = 0, first = -1, bad = 0, reported = 0; int lo = 255, hi = 0;
    while (fgets(line, sizeof line, f)) {
        if (line[0] == '#' || sscanf(line, "%ld %ld", &t, &v) != 2) continue;
        pk_hr_feed(&h, labs(v) < 1000 ? (int32_t)v : (int32_t)(v * scale_pct / 100 + (v < 0 ? -200 : 200) * (100 - scale_pct))); n++;   /* restarts stay restarts */
        uint8_t bpm = pk_hr_bpm(&h);
        if (bpm && first < 0) first = n;
        if (bpm) { reported++; if (bpm < lo) lo = bpm; if (bpm > hi) hi = bpm; if (bpm < want_lo - 8 || bpm > want_hi + 8) bad++; }
    }
    fclose(f);
    int present = first > 0 && n > first ? 100 * reported / (n - first + 1) : 0;
    if (scale_pct != 100) printf("  at %d%% of its size:\n", scale_pct);
    printf("  %-20s first value after %.1f s, range %d-%d bpm, %d of %d values off, a value %d%% of the time after that\n",
           name, first / 24.2, lo, hi, bad, reported, present);
    CHECK(present >= min_present, "%s: a value only %d%% of the time", name, present);
    CHECK(first > 0 && first / 24.2 < 14, "%s: first value after %d samples", name, first);
    CHECK(bad * 50 <= reported, "%s: %d of %d values outside %d-%d +-8", name, bad, reported, want_lo, want_hi);
}

/* no finger: sensor noise, a slow drift, an occasional bump. A value may flicker up now and then, never for long. */
static void noise(const char *name, int amp, int bump_every)
{
    pk_hr_t h; pk_hr_reset(&h);
    int reported = 0, longest = 0, run = 0; const int n = 24 * 600;
    long level = 20000;
    for (int i = 0; i < n; i++) {
        level += (rand() % 7) - 3;
        long v = level + (rand() % (2 * amp + 1)) - amp + ((bump_every && i % bump_every == 0) ? 40 * amp : 0);
        pk_hr_feed(&h, (int32_t)v);
        if (pk_hr_bpm(&h)) { reported++; if (++run > longest) longest = run; } else run = 0;
    }
    printf("  %-20s a value in %.1f%% of 10 minutes, longest run %.1f s\n", name, 100.0 * reported / n, longest / 24.2);
    CHECK(reported * 100 <= n * 2, "%s: a heart rate %d%% of the time", name, 100 * reported / n);
    CHECK(longest < 24 * 8, "%s: a heart rate for %d s in a row", name, longest / 24);
}

static void run(const char *name, int want_lo, int want_hi, int min_present) { run_scaled(name, want_lo, want_hi, min_present, 100); }

/* no finger, but a small regular ripple (a ring on a desk, 15 Dec: a swing of 138-156 that read as 136-161 beats a
 * minute; a torch on the sensor: up to 272): as regular as a pulse, a fifth of its size. Never a value. */
static void ripple(double hz, int swing)
{
    pk_hr_t h; pk_hr_reset(&h);
    int reported = 0; const int n = 24 * 300;
    for (int i = 0; i < n; i++) {
        double v = 70000 + swing / 2.0 * sin(2 * 3.14159265358979 * hz * i / 24.2) + (rand() % 21) - 10;
        pk_hr_feed(&h, (int32_t)v);
        if (pk_hr_bpm(&h)) reported++;
    }
    printf("  ripple %.2f Hz, %4d counts: a value in %d of %d samples\n", hz, swing, reported, n);
    CHECK(reported == 0, "ripple %.2f Hz %d: a heart rate in %d samples", hz, swing, reported);
}

/* no finger, but the level swings slowly (a hand moving, light changing): hz swings a second, `swing` counts */
static void wobble(double hz, int swing)
{
    pk_hr_t h; pk_hr_reset(&h);
    int reported = 0; const int n = 24 * 600;
    for (int i = 0; i < n; i++) {
        double v = 20000 + swing * sin(2 * 3.14159265358979 * hz * i / 24.2) + (rand() % 41) - 20;
        pk_hr_feed(&h, (int32_t)v);
        if (pk_hr_bpm(&h)) reported++;
    }
    printf("  swing %.2f Hz, %5d counts: a value in %.1f%% of 10 minutes\n", hz, swing, 100.0 * reported / n);
    CHECK(reported * 100 <= n * 2, "swing %.2f Hz %d: a heart rate %d%% of the time", hz, swing, 100 * reported / n);
}

int main(void)
{
    printf("hr\n");
    srand(11);
    noise("noise +-2", 2, 0);
    noise("noise +-3", 3, 0);
    noise("noise +-5", 5, 0);
    noise("noise +-60", 60, 0);
    noise("noise with bumps", 20, 311);
    wobble(0.25, 200); wobble(0.25, 2000); wobble(0.1, 500); wobble(0.5, 300);
    ripple(2.4, 150); ripple(2.4, 270); ripple(1.1, 270); ripple(0.9, 150);
    run("sitting_22s", 60, 80, 40);         /* two sensor restarts in 22 s */
    run("lying_5min", 50, 70, 90);
    run("lying_5min_restarts", 50, 72, 50); /* a restart every 14 s */
    run("panko_25nov", 62, 78, 90);         /* our firmware 1.205 on the ring: it reported 66-73 once settled */
    run_scaled("lying_5min", 50, 70, 85, 7);  /* a weak pulse (a swing near 700): still read */
    printf(check_failures ? "hr: %d FAILED\n" : "hr: ok\n", check_failures);
    return check_failures != 0;
}
