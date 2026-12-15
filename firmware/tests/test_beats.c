/*
 * The beat detector against a tester's raw pulse recordings of 24 Nov 2026 (firmware V124, ring on the finger):
 *   sitting_22s          sitting, 22 s, 2 sensor restarts
 *   lying_5min_restarts  lying down, 5 min, 21 sensor restarts, slow breathing in the last minute
 *   lying_5min           lying down, 5 min, unbroken; a bump at ~168 s and another event at ~245 s
 * Reference beats: the Python analysis (band-pass 0.6–4 Hz, steepest fall on a 200 Hz spline), split at restarts.
 */
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include "check.h"
#include "../core/pk_beats.h"

int check_failures;

#define MAXN 10000
static int32_t samples[MAXN];
static double ref[MAXN], got[MAXN];

static int load_samples(const char *path)
{
    FILE *f = fopen(path, "r");
    if (!f) { printf("cannot open %s\n", path); exit(2); }
    char line[128]; int n = 0; long t; long v;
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

static int cmp_d(const void *a, const void *b) { double x = *(const double *)a, y = *(const double *)b; return x < y ? -1 : x > y; }

static void run(const char *name, double fs, double min_sens, double min_ppv)
{
    char p[256];
    snprintf(p, sizeof p, "tests/data/%s.txt", name); int n = load_samples(p);
    snprintf(p, sizeof p, "tests/data/%s.beats", name); int nr = load_ref(p);

    pk_beats_t b; pk_beats_reset(&b);
    int ng = 0; uint32_t base = 0;              /* sample index at the detector's last reset */
    static double restarts[MAXN]; int nrs = 0;
    for (int i = 0; i < n; i++) {
        pk_beat_time_t t;
        int r = pk_beats_feed(&b, samples[i], &t);
        if (r < 0) { base = (uint32_t)i + 1; restarts[nrs++] = i / fs; }
        else if (r > 0 && ng < MAXN) {
            /* the reference skips the first 1.4 s after a restart and the last 0.4 s before one: so do we */
            double tb = (base + t / 256.0) / fs;
            got[ng++] = tb;
        }
    }
    for (int k = 0; k < nrs; k++) {
        int w = 0;
        for (int j = 0; j < ng; j++) if (!(got[j] > restarts[k] - 0.4 && got[j] < restarts[k] + 1.4)) got[w++] = got[j];
        ng = w;
    }

    /* The two methods mark a beat at slightly different points of the same fall: remove the median offset. */
    static double offs[MAXN]; int no = 0;
    for (int i = 0; i < nr; i++) {
        double best = 1e9;
        for (int j = 0; j < ng; j++) if (fabs(got[j] - ref[i]) < fabs(best)) best = got[j] - ref[i];
        if (fabs(best) < 0.25) offs[no++] = best;
    }
    qsort(offs, no, sizeof(double), cmp_d);
    double lag = no ? offs[no / 2] : 0;

    /* match: a reference beat is found if a detected beat lies within 120 ms of it (after the lag) */
    static int match[MAXN]; int hit = 0;
    for (int i = 0; i < nr; i++) {
        match[i] = -1;
        for (int j = 0; j < ng; j++) if (fabs(got[j] - lag - ref[i]) < 0.12) { match[i] = j; break; }
        if (match[i] >= 0) hit++;
    }
    int used = 0;
    for (int j = 0; j < ng; j++) {
        if (got[j] < ref[0] - 0.5 || got[j] > ref[nr - 1] + 0.5) { used++; continue; } /* outside the reference's span */
        for (int i = 0; i < nr; i++) if (match[i] == j) { used++; break; }
    }
    int extra = ng - used;
    /* interval agreement on consecutive matched pairs */
    static double dib[MAXN]; int nd = 0; double sum_ref = 0, sum_got = 0;
    for (int i = 1; i < nr; i++) {
        if (match[i] < 0 || match[i - 1] < 0 || match[i] != match[i - 1] + 1) continue;
        double ir = (ref[i] - ref[i - 1]) * 1000, ig = (got[match[i]] - got[match[i - 1]]) * 1000;
        if (ir > 1600) continue;                  /* across a restart gap */
        dib[nd++] = fabs(ig - ir); sum_ref += ir; sum_got += ig;
    }
    qsort(dib, nd, sizeof(double), cmp_d);
    double sens = 100.0 * hit / nr, ppv = ng ? 100.0 * (ng - extra) / ng : 0;
    double med = nd ? dib[nd / 2] : 0, p95 = nd ? dib[(int)(nd * 0.95)] : 0;
    double hr_ref = nd ? 60000.0 * nd / sum_ref : 0, hr_got = nd ? 60000.0 * nd / sum_got : 0;
    printf("%-20s %5d samples  ref %3d  found %3d  sensitivity %5.1f%%  precision %5.1f%%  lag %+4.0f ms  "
           "interval error median %4.1f ms, 95%% %4.1f ms  HR %.1f vs %.1f\n",
           name, n, nr, ng, sens, ppv, lag * 1000, med, p95, hr_got, hr_ref);
    CHECK(sens >= min_sens, "%s: sensitivity %.1f%% < %.1f%%", name, sens, min_sens);
    CHECK(ppv >= min_ppv, "%s: precision %.1f%% < %.1f%%", name, ppv, min_ppv);
    CHECK(fabs(lag) <= 0.020, "%s: beats sit %.0f ms from the reference", name, lag * 1000);
    CHECK(med <= 12, "%s: median interval error %.1f ms", name, med);
    CHECK(p95 <= 40, "%s: 95th percentile interval error %.1f ms", name, p95);
    CHECK(fabs(hr_got - hr_ref) <= 1.0, "%s: heart rate %.1f vs %.1f", name, hr_got, hr_ref);
}

int main(void)
{
    printf("beats\n");
    run("sitting_22s", 23.6, 90, 90);
    run("lying_5min_restarts", 24.2, 97, 97);
    run("lying_5min", 24.2, 98, 98);
    printf(check_failures ? "beats: %d FAILED\n" : "beats: ok\n", check_failures);
    return check_failures != 0;
}
