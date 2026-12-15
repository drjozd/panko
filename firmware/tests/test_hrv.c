/*
 * Heart-rate variability (core/pk_hrv.c) on a tester's recordings of 24 Nov 2026 and on made-up beat trains.
 * The reference for the recordings: the off-line beat times in the .beats files in tests/data (band-pass + spline), put through
 * the same rule in floating point.
 */
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include "check.h"
#include "../core/pk_beats.h"
#include "../core/pk_hrv.h"

int check_failures;

#define MAXN 10000
static int32_t samples[MAXN];
static double ref[MAXN];
#define PI 3.14159265358979

static int load_samples(const char *path)
{
    FILE *f = fopen(path, "r");
    if (!f) { printf("cannot open %s\n", path); exit(2); }
    char line[128]; int n = 0; long t, v;
    while (fgets(line, sizeof line, f)) {
        if (line[0] == '#') continue;
        if (sscanf(line, "%ld %ld", &t, &v) == 2 && n < MAXN) samples[n++] = (int32_t)v;
    }
    fclose(f);
    return n;
}

static int load_ref(const char *path)
{
    FILE *f = fopen(path, "r");
    if (!f) { printf("cannot open %s\n", path); exit(2); }
    char line[128]; int n = 0;
    while (fgets(line, sizeof line, f)) {
        if (line[0] == '#') continue;
        if (n < MAXN) ref[n++] = atof(line);
    }
    fclose(f);
    return n;
}

/* the same rule in floating point, on beat times in seconds within [from, to) */
static double ref_rmssd(int n, double from, double to, double *mean_ms, int *pairs_out)
{
    double ring[8]; int rn = 0, rpos = 0, have_prev = 0, pairs = 0, cnt = 0; double prev = 0, ssd = 0, sum = 0, last = -1;
    for (int i = 0; i < n; i++) {
        if (ref[i] < from || ref[i] >= to) continue;
        if (last < 0) { last = ref[i]; continue; }
        double iv = (ref[i] - last) * 1000.0; last = ref[i];
        if (iv < 290 || iv > 2070) { have_prev = 0; continue; }
        double mean = iv; if (rn) { mean = 0; for (int k = 0; k < rn; k++) mean += ring[k]; mean /= rn; }
        if (rn >= 4 && fabs(iv - mean) * 4 > mean) { have_prev = 0; continue; }
        cnt++; sum += iv;
        if (have_prev) { ssd += (iv - prev) * (iv - prev); pairs++; }
        prev = iv; have_prev = 1;
        ring[rpos] = iv; rpos = (rpos + 1) % 8; if (rn < 8) rn++;
    }
    *mean_ms = cnt ? sum / cnt : 0; *pairs_out = pairs;
    return pairs ? sqrt(ssd / pairs) : 0;
}

/* the detector and pk_hrv over samples [a, b) */
static int ring_hrv(int a, int b, uint16_t fs_x10, pk_hrv_out_t *o)
{
    pk_beats_t bt; pk_hrv_t h; pk_beats_reset(&bt); pk_hrv_reset(&h);
    for (int i = a; i < b; i++) {
        pk_beat_time_t t;
        if (pk_beats_feed(&bt, samples[i], &t) == 1) pk_hrv_beat(&h, t);
    }
    return pk_hrv_result(&h, fs_x10, o);
}

static void recording(const char *name, double fs, double secs_from, double secs_to, double tol_ms)
{
    char p[256];
    snprintf(p, sizeof p, "tests/data/%s.txt", name); int n = load_samples(p);
    snprintf(p, sizeof p, "tests/data/%s.beats", name); int nr = load_ref(p);
    int a = (int)(secs_from * fs), b = (int)(secs_to * fs); if (b > n) b = n;
    pk_hrv_out_t o; int ok = ring_hrv(a, b, (uint16_t)(fs * 10 + 0.5), &o);
    double mean; int pairs; double want = ref_rmssd(nr, secs_from, secs_to, &mean, &pairs);
    printf("%-20s %3.0f-%3.0f s: RMSSD %3u ms (off-line %5.1f), mean interval %4u ms (%6.1f), pairs %3u (%3d), breathing %4.1f a minute, irregular %u %%\n",
           name, secs_from, secs_to, o.rmssd_ms, want, o.mean_ms, mean, o.pairs, pairs, o.breaths_x4 / 4.0, o.odd_pct);
    CHECK(ok, "%s: no result (%u pairs)", name, o.pairs);
    CHECK(fabs(o.rmssd_ms - want) <= tol_ms, "%s: RMSSD %u, off-line %.1f", name, o.rmssd_ms, want);
    CHECK(fabs(o.mean_ms - mean) <= 8, "%s: mean interval %u, off-line %.1f", name, o.mean_ms, mean);
    CHECK(o.odd_pct <= 3, "%s: %u %% irregular on a healthy resting pulse", name, o.odd_pct);
}

/* a made-up beat train: intervals of base_ms swinging by swing_ms at `breaths` a minute, at 24.2 samples a second */
static pk_beat_time_t beat_at(double t_ms) { return (pk_beat_time_t)(t_ms / 1000.0 * 24.2 * 256.0 + 0.5); }
static int made_up(double base_ms, double swing_ms, double breaths, int beats, pk_hrv_out_t *o, double *true_rmssd)
{
    pk_hrv_t h; pk_hrv_reset(&h);
    double t = 1000, prev_iv = 0, ssd = 0; int pairs = 0;
    for (int k = 0; k < beats; k++) {
        pk_hrv_beat(&h, beat_at(t));
        double iv = base_ms + swing_ms * sin(2 * PI * breaths / 60.0 * t / 1000.0);
        if (k) { ssd += (iv - prev_iv) * (iv - prev_iv); pairs++; }
        prev_iv = iv; t += iv;
    }
    if (true_rmssd) *true_rmssd = pairs ? sqrt(ssd / pairs) : 0;
    return pk_hrv_result(&h, 242, o);
}

int main(void)
{
    pk_hrv_out_t o;
    /* the recordings: three-minute windows as the ring will take them, and the whole five minutes */
    recording("lying_5min", 24.2, 0, 180, 3);
    recording("lying_5min", 24.2, 60, 240, 3);
    recording("lying_5min", 24.2, 120, 300, 3);
    recording("lying_5min", 24.2, 0, 300, 3);
    recording("lying_5min_restarts", 24.2, 0, 180, 4);
    /* lying still, breathing at rest: the swing should come out at a resting breathing rate */
    load_samples("tests/data/lying_5min.txt");
    for (int w = 0; w < 3; w++) {
        ring_hrv((int)(w * 60 * 24.2), (int)((w * 60 + 180) * 24.2), 242, &o);
        CHECK(o.breaths_x4 >= 10 * 4 && o.breaths_x4 <= 15 * 4, "lying_5min window %d: breathing %.1f a minute", w, o.breaths_x4 / 4.0);
    }
    /* 22 seconds is too short for a result */
    int n = load_samples("tests/data/sitting_22s.txt");
    CHECK(!ring_hrv(0, n, 233, &o) && o.rmssd_ms == 0, "22 s gave a result (%u pairs)", o.pairs);

    /* a metronome: no variability, no breathing swing */
    CHECK(made_up(1000, 0, 0, 180, &o, 0) && o.rmssd_ms <= 2 && o.breaths_x4 == 0 && o.odd_pct == 0 && o.mean_ms >= 998 && o.mean_ms <= 1002,
          "metronome: RMSSD %u, breathing %u, irregular %u, mean %u", o.rmssd_ms, o.breaths_x4, o.odd_pct, o.mean_ms);
    /* a known swing: RMSSD and the breathing rate come back, at slow and fast pulses */
    static const double cases[][3] = { {1000, 60, 12}, {1000, 40, 15}, {1200, 80, 10}, {1100, 50, 14}, {850, 30, 16}, {750, 25, 18}, {650, 20, 20}, {900, 50, 9} };
    for (unsigned k = 0; k < sizeof cases / sizeof cases[0]; k++) {
        double want;
        int ok = made_up(cases[k][0], cases[k][1], cases[k][2], (int)(180000 / cases[k][0]), &o, &want);
        printf("made up: %4.0f ms +-%2.0f at %2.0f breaths: RMSSD %3u (true %5.1f), breathing %4.1f\n", cases[k][0], cases[k][1], cases[k][2], o.rmssd_ms, want, o.breaths_x4 / 4.0);
        CHECK(ok && fabs(o.rmssd_ms - want) <= 2.5, "swing %u: RMSSD %u, true %.1f", k, o.rmssd_ms, want);
        CHECK(fabs(o.breaths_x4 / 4.0 - cases[k][2]) <= 1.0, "swing %u: breathing %.2f, true %.0f", k, o.breaths_x4 / 4.0, cases[k][2]);
    }
    /* premature beats (a short interval, then a long one): called irregular; the rest of the result unharmed */
    {
        pk_hrv_t h; pk_hrv_reset(&h); double t = 1000;
        for (int k = 0; k < 200; k++) {
            pk_hrv_beat(&h, beat_at(t));
            double iv = 1000 + 30 * sin(2 * PI * 0.2 * t / 1000.0);
            if (k % 20 == 10) iv = 600; else if (k % 20 == 11) iv = 1400;
            t += iv;
        }
        CHECK(pk_hrv_result(&h, 242, &o) && o.odd_pct >= 8 && o.odd_pct <= 11, "premature beats: %u %% irregular", o.odd_pct);
        CHECK(o.rmssd_ms >= 22 && o.rmssd_ms <= 28, "premature beats: RMSSD %u", o.rmssd_ms);
    }
    /* beats the detector missed (an interval twice as long): left out, not called irregular */
    {
        pk_hrv_t h; pk_hrv_reset(&h); double t = 1000;
        for (int k = 0; k < 200; k++) {
            pk_hrv_beat(&h, beat_at(t));
            double iv = 1000 + 30 * sin(2 * PI * 0.2 * t / 1000.0);
            t += (k % 15 == 7) ? 2 * iv : iv;
        }
        CHECK(pk_hrv_result(&h, 242, &o) && o.odd_pct == 0, "missed beats: %u %% irregular", o.odd_pct);
        CHECK(o.rmssd_ms >= 22 && o.rmssd_ms <= 28 && o.mean_ms >= 990 && o.mean_ms <= 1010, "missed beats: RMSSD %u, mean %u", o.rmssd_ms, o.mean_ms);
    }
    /* a chaotic rhythm: many irregular intervals */
    {
        pk_hrv_t h; pk_hrv_reset(&h); double t = 1000; uint32_t r = 7;
        for (int k = 0; k < 220; k++) {
            pk_hrv_beat(&h, beat_at(t));
            r = r * 1103515245u + 12345u;
            t += 500 + (r >> 16) % 900;
        }
        pk_hrv_result(&h, 242, &o);
        CHECK(o.odd_pct >= 25, "chaotic: %u %% irregular", o.odd_pct);
    }
    /* the heart rate steps from 60 to 90 (standing up): the running mean follows, the result carries on */
    {
        pk_hrv_t h; pk_hrv_reset(&h); double t = 1000;
        for (int k = 0; k < 240; k++) { pk_hrv_beat(&h, beat_at(t)); t += k < 100 ? 1000 : 667; }
        CHECK(pk_hrv_result(&h, 242, &o) && h.n >= 230 && o.odd_pct <= 2, "step: %u counted, %u %% irregular", h.n, o.odd_pct);
    }
    /* detector restarts (times start again) and garbage times: no crash, no nonsense */
    {
        pk_hrv_t h; pk_hrv_reset(&h); double t = 1000;
        for (int k = 0; k < 300; k++) {
            if (k % 50 == 49) t = 500;                       /* a restart */
            pk_hrv_beat(&h, beat_at(t)); t += 1000;
        }
        CHECK(pk_hrv_result(&h, 242, &o) && o.rmssd_ms <= 2 && o.odd_pct == 0, "restarts: RMSSD %u, irregular %u", o.rmssd_ms, o.odd_pct);
        pk_hrv_reset(&h); uint32_t r = 1;
        for (int k = 0; k < 5000; k++) { r = r * 1103515245u + 12345u; pk_hrv_beat(&h, r); }
        pk_hrv_result(&h, 242, &o);
        pk_hrv_result(&h, 0, &o);
        CHECK(1, "garbage");
    }
    /* a restart in a window's first seconds (found by review of 1.209): the detector's times begin again a little
     * above the last beat's, which without pk_hrv_gap reads as one short interval among steady ones */
    {
        for (int gap = 0; gap < 2; gap++) {
            pk_hrv_t h; pk_hrv_reset(&h);
            pk_hrv_beat(&h, beat_at(1000)); pk_hrv_beat(&h, beat_at(2000));
            if (gap) pk_hrv_gap(&h);
            double t = 2600;                                 /* the restarted detector's first beat */
            for (int k = 0; k < 120; k++) { pk_hrv_beat(&h, beat_at(t)); t += 1000; }
            int ok = pk_hrv_result(&h, 242, &o);
            printf("  early restart, %s: RMSSD %u ms over %u pairs\n", gap ? "told" : "not told", o.rmssd_ms, o.pairs);
            if (gap) CHECK(ok && o.rmssd_ms <= 2, "early restart: RMSSD %u", o.rmssd_ms);
            else CHECK(ok && o.rmssd_ms >= 20, "early restart, not told: the false interval should show (RMSSD %u)", o.rmssd_ms);
        }
    }
    printf("hrv: %s\n", check_failures ? "FAILED" : "ok");
    return check_failures != 0;
}
