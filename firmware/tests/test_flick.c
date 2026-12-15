/*
 * The flick detector (core/pk_flick.c) on synthetic signals at 50 and 100 readings a second. The 50 Hz signals are
 * the app's own (core/src/test/kotlin/panko/core/FlickDetectorTest.kt, Signals50), so both detectors are held to the
 * same answers; at 100 Hz each signal is the same movement read twice as often.
 */
#include <math.h>
#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif
#include <stdlib.h>
#include <string.h>
#include "check.h"
#include "../core/pk_flick.h"
#include "../core/pk_steps.h"

int check_failures;

#define MAXN 8000
typedef struct { double x[MAXN], y[MAXN], z[MAXN]; int n; } sig_t;

static sig_t S, T;   /* the signal and a 100 Hz copy */

static double rnd(void) { return ((rand() % 2001) - 1000) / 1000.0; }
static void push(sig_t *s, double x, double y, double z) { if (s->n < MAXN) { s->x[s->n] = x; s->y[s->n] = y; s->z[s->n] = z; s->n++; } }

/* Signals50.move: rest (gravity rx, ry, rz), then `p` on `axis`, then rest; noise up to `nz` g */
static void move(sig_t *s, int axis, const double *p, int np, int pre, int post, double rx, double ry, double rz, double nz)
{
    for (int i = 0; i < pre; i++) push(s, rx + nz * rnd(), ry + nz * rnd(), rz + nz * rnd());
    for (int i = 0; i < np; i++)
        push(s, rx + (axis == 0 ? p[i] : 0) + nz * rnd(), ry + (axis == 1 ? p[i] : 0) + nz * rnd(), rz + (axis == 2 ? p[i] : 0) + nz * rnd());
    for (int i = 0; i < post; i++) push(s, rx + nz * rnd(), ry + nz * rnd(), rz + nz * rnd());
}

static const double FLICK[] = {1.6, 2.2, 1.4, 0.2, -0.7, -0.5, -0.2};
static const double SNAP[] = {2.5, 3.0, -2.8, -2.6, 0.3};
static const double SHAKE[] = {2.0, 2.2, -2.1, -2.0, 2.2, 2.0, -2.1, -1.9, 0.0};
static const double KNOCK[] = {1.5, 0.0};

static void scaled(double *out, const double *p, int n, double k) { for (int i = 0; i < n; i++) out[i] = p[i] * k; }

/* the same movement read at 100 a second: each reading, then halfway to the next */
static void to100(const sig_t *s, sig_t *t)
{
    t->n = 0;
    for (int i = 0; i < s->n; i++) {
        push(t, s->x[i], s->y[i], s->z[i]);
        int j = i + 1 < s->n ? i + 1 : i;
        push(t, (s->x[i] + s->x[j]) / 2, (s->y[i] + s->y[j]) / 2, (s->z[i] + s->z[j]) / 2);
    }
}

static int16_t q(double v) { return (int16_t)lround(v * 256); }

#define MAXEV 64
static pk_flick_event_t ev[MAXEV];
static pk_flick_t F;

/* FlickDetector.run: every event, with the detector let settle at the end; returns the count */
static int run(const sig_t *s, int fs, const pk_flick_cfg_t *cfg)
{
    pk_flick_cfg_t d;
    if (!cfg) { pk_flick_defaults(&d); cfg = &d; }
    pk_flick_reset(&F, cfg, (uint16_t)fs);
    int n = 0;
    pk_flick_event_t e;
    for (int i = 0; i < s->n; i++)
        if (pk_flick_feed(&F, q(s->x[i]), q(s->y[i]), q(s->z[i]), 0, &e) && n < MAXEV) ev[n++] = e;
    int16_t gx = (int16_t)(F.g[0] / 256), gy = (int16_t)(F.g[1] / 256), gz = (int16_t)(F.g[2] / 256);
    for (int i = 0; i < 100 * fs / 1000 + 2; i++) if (pk_flick_feed(&F, gx, gy, gz, 0, &e) && n < MAXEV) ev[n++] = e;
    return n;
}

static int moves(int n) { int m = 0; for (int i = 0; i < n; i++) if (ev[i].prim != PK_FLICK_KNOCK) m++; return m; }

/* both rates: S at 50, its copy at 100 */
static int run_both(int rate, const pk_flick_cfg_t *cfg) { if (rate == 100) { to100(&S, &T); return run(&T, 100, cfg); } return run(&S, 50, cfg); }

static void test_flicks(void)
{
    for (int rate = 50; rate <= 100; rate += 50)
        for (int axis = 0; axis < 3; axis++)
            for (int sign = 1; sign >= -1; sign -= 2) {
                double p[7]; scaled(p, FLICK, 7, sign);
                S.n = 0; move(&S, axis, p, 7, 25, 50, 0, 0, 1, 0);
                int n = run_both(rate, NULL);
                CHECK(n == 1, "%d Hz axis %d sign %d: %d events", rate, axis, sign, n);
                if (n < 1) continue;
                CHECK(ev[0].prim == PK_FLICK_FLICK, "%d Hz axis %d sign %d: prim %d", rate, axis, sign, ev[0].prim);
                CHECK(ev[0].dir == axis * 2 + (sign < 0), "%d Hz axis %d sign %d: dir %d", rate, axis, sign, ev[0].dir);
                CHECK(ev[0].dur_4ms * 4 >= 28 && ev[0].dur_4ms * 4 <= 150, "dur %d ms", ev[0].dur_4ms * 4);
                CHECK(ev[0].pose == 4, "pose %d", ev[0].pose);
                CHECK(ev[0].strength >= 30 && ev[0].strength <= 40, "strength %d/16 g", ev[0].strength);
            }
}

static void test_snap_shake_knock(void)
{
    for (int rate = 50; rate <= 100; rate += 50) {
        S.n = 0; move(&S, 1, SNAP, 5, 25, 50, 0, 0, 1, 0);
        int n = run_both(rate, NULL);
        CHECK(n == 1 && ev[0].prim == PK_FLICK_SNAP && ev[0].dir == 2, "%d Hz snap: %d events, prim %d", rate, n, n ? ev[0].prim : 0);
        S.n = 0; move(&S, 0, SHAKE, 9, 25, 50, 0, 0, 1, 0);
        n = run_both(rate, NULL);
        CHECK(n == 1 && ev[0].prim == PK_FLICK_SHAKE && ev[0].lobes >= 3, "%d Hz shake: %d events, prim %d", rate, n, n ? ev[0].prim : 0);
    }
    S.n = 0; move(&S, 2, KNOCK, 2, 25, 50, 0, 0, 1, 0);
    int n = run(&S, 50, NULL);
    CHECK(n == 1 && ev[0].prim == PK_FLICK_KNOCK, "knock: %d events, prim %d", n, n ? ev[0].prim : 0);
    /* at 100 Hz a ringing knock is still told as a knock's jolt */
    static const double ring[] = {2.5, -1.6, 0.9, -0.5, 0.2};
    T.n = 0; move(&T, 2, ring, 5, 40, 40, 0, 0, 1, 0);
    n = run(&T, 100, NULL);
    CHECK(n == 1 && ev[0].prim == PK_FLICK_KNOCK, "ringing knock at 100 Hz: %d events, prim %d", n, n ? ev[0].prim : 0);
}

/* knocks as the ring feels them at 100 a second: a one-reading jolt that rings, on any axis, hard or soft */
static void test_knocks_are_not_moves(void)
{
    static const double ring1[] = {2.5, -1.6, 0.9, -0.5, 0.2};
    static const double ring2[] = {3.5, 0.0, -2.0, 0.0, 1.0, 0.0, -0.4};
    static const double ring3[] = {2.0, 1.8, -1.7, -0.6, 0.3};          /* two readings (20 ms) then a ring back */
    const double *rings[] = {ring1, ring2, ring3};
    int lens[] = {5, 7, 5};
    int false_moves = 0, total = 0;
    srand(11);
    for (int r = 0; r < 3; r++)
        for (int axis = 0; axis < 3; axis++)
            for (int sign = 1; sign >= -1; sign -= 2) {
                double p[8]; scaled(p, rings[r], lens[r], sign);
                /* written straight at 100 Hz: no interpolation */
                T.n = 0;
                for (int k = 0; k < 6; k++) move(&T, axis, p, lens[r], 40, 40, 0, 0.3, 0.95, 0.02);
                int n = run(&T, 100, NULL);
                false_moves += moves(n);
                total += 6;
            }
    printf("  %d knocks with ringing at 100 Hz: %d taken for a flick, snap or shake\n", total, false_moves);
    CHECK(false_moves == 0, "knocks: %d false moves", false_moves);
    /* a double knock (250 ms apart) is no snap or shake either */
    T.n = 0; move(&T, 2, ring1, 5, 40, 20, 0, 0, 1, 0); move(&T, 2, ring1, 5, 0, 60, 0, 0, 1, 0);
    CHECK(moves(run(&T, 100, NULL)) == 0, "double knock taken for a move");
}

/* walking and running with the arm swinging (test_steps.c's walk, read at 100 a second): no moves */
static int walk(double seconds, double cadence_hz, double bounce_g, double swing_g, double noise_g)
{
    T.n = 0;
    for (int i = 0; i < (int)(seconds * 100); i++) {
        double t = i / 100.0;
        double gx = sin(0.05 * t) * 0.3, gy = 0.4, gz = sqrt(1 - gx * gx - gy * gy);
        double b = bounce_g * pow(sin(M_PI * cadence_hz * t), 8);
        double sw = swing_g * sin(M_PI * cadence_hz * t);
        push(&T, gx + sw + noise_g * rnd(), gy + noise_g * rnd(), gz + b + noise_g * rnd());
    }
    return moves(run(&T, 100, NULL));
}

static void test_walking(void)
{
    srand(5);
    int w1 = walk(60, 1.8, 0.35, 0.2, 0.03), w2 = walk(60, 2.2, 0.5, 0.4, 0.05), w3 = walk(60, 1.4, 0.25, 0.3, 0.03);
    int run1 = walk(60, 2.8, 0.9, 0.4, 0.05), run2 = walk(60, 2.6, 1.2, 0.6, 0.05);   /* running: the bounce passes 1.2 g */
    /* typing / fidgeting: bursts of quick small movements */
    T.n = 0;
    double next = 1, end = 0, fr = 0;
    for (int i = 0; i < 100 * 300; i++) {
        double t = i / 100.0;
        if (t > next) { end = t + 0.3 + (rand() % 100) / 100.0; fr = 2 + rand() % 6; next = end + 1 + (rand() % 400) / 100.0; }
        double a = t < end ? 0.35 * sin(2 * M_PI * fr * t) : 0;
        push(&T, 0.2 + a, 0.3 + 0.02 * rnd(), 0.93 + a * 0.5);
    }
    int fid = moves(run(&T, 100, NULL));
    printf("  walking 1.8 Hz %d, brisk 2.2 Hz %d, slow 1.4 Hz %d, running %d %d, 5 min fidgeting %d moves\n", w1, w2, w3, run1, run2, fid);
    CHECK(run1 == 0 && run2 == 0, "running: %d %d moves", run1, run2);
    CHECK(w1 == 0 && w2 == 0 && w3 == 0, "walking: %d %d %d moves", w1, w2, w3);
    CHECK(fid == 0, "fidgeting: %d moves", fid);
}

static void test_rest_and_tilts(void)
{
    S.n = 0; for (int i = 0; i < 200; i++) push(&S, 0, 0, 1);
    CHECK(run(&S, 50, NULL) == 0, "rest");
    for (int k = 0; k < 2; k++) {
        double deg = k ? -170 : 60; int ms = k ? 800 : 500, n = ms / 20;
        S.n = 0;
        for (int i = 0; i < 25; i++) push(&S, 0, 0, 1);
        double r = 0;
        for (int i = 0; i < n; i++) { r = deg * (i + 1) / n * M_PI / 180; push(&S, sin(r), 0, cos(r)); }
        for (int i = 0; i < 40; i++) push(&S, sin(r), 0, cos(r));
        for (int rate = 50; rate <= 100; rate += 50) CHECK(run_both(rate, NULL) == 0, "tilt %.0f at %d Hz", deg, rate);
    }
}

static void test_thresholds(void)
{
    double p[7]; scaled(p, FLICK, 7, 0.5);    /* peaks at 1.1 g */
    S.n = 0; move(&S, 0, p, 7, 25, 50, 0, 0, 1, 0);
    CHECK(run(&S, 50, NULL) == 0, "soft flick with the defaults");
    pk_flick_cfg_t c; pk_flick_defaults(&c); c.a_min_mg = 800; c.j_min_mg = 250;
    int n = run(&S, 50, &c);
    CHECK(n == 1 && ev[0].prim == PK_FLICK_FLICK, "soft flick with a lower threshold: %d", n);
    /* nonsense from a phone is clipped */
    memset(&c, 0, sizeof c); c.max_lobe_ms = 255; c.shake_lobes = 200; c.dom_x10 = 255;
    pk_flick_clip(&c);
    CHECK(c.a_min_mg == 300 && c.max_lobe_ms == 250 && c.shake_lobes == PK_FLICK_GROUP && c.dom_x10 == 50 && c.tau_10ms == 10,
          "clip: %d %d %d %d", c.a_min_mg, c.max_lobe_ms, c.shake_lobes, c.dom_x10);
}

static void test_messy_and_cooldown(void)
{
    /* the same push on x and y at once: no clear direction */
    S.n = 0; move(&S, 0, FLICK, 7, 25, 50, 0, 0, 1, 0);
    sig_t *b = &T; b->n = 0; move(b, 1, FLICK, 7, 25, 50, 0, 0, 1, 0);
    for (int i = 0; i < S.n; i++) S.y[i] = b->y[i];
    int n = run(&S, 50, NULL), flicks = 0;
    for (int i = 0; i < n; i++) flicks += ev[i].prim == PK_FLICK_FLICK;
    CHECK(flicks == 0, "messy flick: %d", flicks);
    /* two flicks 100 ms apart are one move; 1 s apart, two */
    double two[14]; memcpy(two, FLICK, sizeof FLICK); memcpy(two + 7, FLICK, sizeof FLICK);
    S.n = 0; move(&S, 0, two, 14, 25, 10, 0, 0, 1, 0); for (int i = 0; i < 40; i++) push(&S, 0, 0, 1);
    CHECK(run(&S, 50, NULL) == 1, "close flicks");
    S.n = 0; move(&S, 0, FLICK, 7, 25, 50, 0, 0, 1, 0); move(&S, 0, FLICK, 7, 0, 50, 0, 0, 1, 0);
    CHECK(run(&S, 50, NULL) == 2, "flicks 1 s apart");
}

static void test_pose_and_claims(void)
{
    S.n = 0; move(&S, 0, FLICK, 7, 25, 50, 0, 0, -1, 0);      /* palm up */
    int n = run(&S, 50, NULL);
    CHECK(n == 1 && ev[0].pose == 5, "palm-up pose: %d", n ? ev[0].pose : -1);
    /* a ring knock 20 ms into a flick (100 Hz) is the flick's, a knock at rest isn't */
    S.n = 0; move(&S, 0, FLICK, 7, 25, 50, 0, 0, 1, 0); to100(&S, &T);
    pk_flick_cfg_t c; pk_flick_defaults(&c); pk_flick_reset(&F, &c, 100);
    pk_flick_event_t e; int claimed_move = 0, claimed_rest = 1;
    for (int i = 0; i < T.n; i++) {
        pk_flick_feed(&F, q(T.x[i]), q(T.y[i]), q(T.z[i]), 0, &e);
        if (i == 20) claimed_rest = pk_flick_claims(&F, 20 - 30);
        if (i == 52 + 12) claimed_move = pk_flick_claims(&F, 52 - 30);   /* knock at reading 52, held 120 ms */
    }
    CHECK(claimed_move, "a knock during a flick not claimed");
    CHECK(!claimed_rest, "a knock at rest claimed");
    CHECK(!pk_flick_busy(&F), "busy after the move");
    /* long after it (past the 16-bit wrap of reading numbers), a knock at rest is not claimed by that old move */
    int stale = 0;
    for (int i = 0; i < 140000; i++) {
        pk_flick_feed(&F, 0, 0, 256, 0, &e);
        if (i % 997 == 0 && pk_flick_claims(&F, F.idx - 42)) stale++;
    }
    CHECK(stale == 0, "an old move claimed %d knocks", stale);
}

/*
 * Armed, the ring reads 100 a second and pk_app.c feeds steps and the minute's movement the mean of each two readings.
 * The same walk read at 50 a second and read at 100 then halved that way must count the same steps and about the same
 * movement (the sum of |change of magnitude| over the 2/256 g deadband, as pk_app.c's motion_acc).
 */
static void walk_at(double fs, double cadence, double bounce, double swing, int halve, int *steps, long *motion)
{
    pk_steps_t st; pk_steps_reset(&st);
    int16_t px = 0, py = 0, pz = 0; int have = 0, last = -1;
    *steps = 0; *motion = 0;
    for (int i = 0; i < (int)(120 * fs); i++) {
        double t = i / fs;
        double gx = sin(0.05 * t) * 0.3, gy = 0.4, gz = sqrt(1 - gx * gx - gy * gy);
        double b = bounce * pow(sin(M_PI * cadence * t), 8), sw = swing * sin(M_PI * cadence * t);
        int16_t x = (int16_t)lround((gx + sw) * 4096), y = (int16_t)lround(gy * 4096), z = (int16_t)lround((gz + b) * 4096);
        if (halve) {
            if (!have) { px = x; py = y; pz = z; have = 1; continue; }
            have = 0;
            x = (int16_t)(((int32_t)px + x) / 2); y = (int16_t)(((int32_t)py + y) / 2); z = (int16_t)(((int32_t)pz + z) / 2);
        }
        int32_t ax = x >> 4, ay = y >> 4, az = z >> 4;
        int mag = (int)pk_isqrt((uint32_t)(ax * ax + ay * ay + az * az));
        if (last >= 0 && abs(mag - last) > 2) *motion += abs(mag - last) - 2;
        last = mag;
        *steps += pk_steps_feed(&st, x, y, z, 4);
    }
}

static void test_halving(void)
{
    static const double w[][3] = { {1.8, 0.35, 0.2}, {1.4, 0.25, 0.3}, {2.8, 0.9, 0.4} };
    for (int k = 0; k < 3; k++) {
        int s50, s100; long m50, m100;
        walk_at(50, w[k][0], w[k][1], w[k][2], 0, &s50, &m50);
        walk_at(100, w[k][0], w[k][1], w[k][2], 1, &s100, &m100);
        printf("  %.1f Hz walk, 2 min: steps %d at 50 a second, %d at 100 halved; movement %ld / %ld\n", w[k][0], s50, s100, m50, m100);
        CHECK(abs(s50 - s100) <= 2, "steps %d vs %d", s50, s100);
        CHECK(labs(m50 - m100) * 100 <= m50 * 15, "movement %ld vs %ld", m50, m100);
    }
}

/*
 * Knocks while armed. pk_app.c's knock detector (KNOCK_JUMP 251 on the magnitude in raw >> 2, ~1000 a g, lockout 13
 * readings) runs at 50 a second. Unarmed the accelerometer reads 50 a second itself; armed it reads 100 and the knock
 * detector gets one reading for each two. The synthetic knocks of test_knocks_are_not_moves (100 Hz, ringing), at
 * several strengths, on every axis and sign: how many are found read natively at 50 (every other reading, both
 * phases, a stand-in for the sensor's own 50 Hz sampling), from the mean of each two (1.214 as first written: the
 * jolt is averaged with its ring-back and soft knocks vanish), and from the reading of each two whose magnitude moved
 * further from the last one's (what pk_app.c does now, knock_pick()).
 */
#define KNOCK_JUMP 251
#define KNOCK_LOCKOUT 13
typedef struct { int32_t last; int have; uint32_t n, knock_n; int found; } knock_det_t;
static int32_t mag4(int16_t x, int16_t y, int16_t z)
{
    int32_t bx = x >> 2, by = y >> 2, bz = z >> 2;
    return (int32_t)pk_isqrt((uint32_t)(bx * bx + by * by + bz * bz));
}
static void knock_feed(knock_det_t *k, int32_t m)
{
    k->n++;
    if (k->have && abs(m - k->last) >= KNOCK_JUMP && k->n - k->knock_n >= KNOCK_LOCKOUT) { k->knock_n = k->n; k->found++; }
    k->last = m; k->have = 1;
}
/* mode 0/1: every other reading from phase 0/1; 2: mean of each two; 3: the one of each two that moved further */
static int knocks_found(const sig_t *t, int mode)
{
    knock_det_t k; memset(&k, 0, sizeof k); k.knock_n = (uint32_t)-100;
    for (int i = (mode == 1); i + 1 < t->n || (mode < 2 && i < t->n); i += 2) {
        int16_t x0 = (int16_t)lround(t->x[i] * 4096), y0 = (int16_t)lround(t->y[i] * 4096), z0 = (int16_t)lround(t->z[i] * 4096);
        if (mode < 2) { knock_feed(&k, mag4(x0, y0, z0)); continue; }
        int16_t x1 = (int16_t)lround(t->x[i + 1] * 4096), y1 = (int16_t)lround(t->y[i + 1] * 4096), z1 = (int16_t)lround(t->z[i + 1] * 4096);
        if (mode == 2) knock_feed(&k, mag4((int16_t)((x0 + x1) / 2), (int16_t)((y0 + y1) / 2), (int16_t)((z0 + z1) / 2)));
        else {
            int32_t a = mag4(x0, y0, z0), b = mag4(x1, y1, z1);
            knock_feed(&k, !k.have || abs(a - k.last) >= abs(b - k.last) ? a : b);
        }
    }
    return k.found;
}

static void test_knock_rate_armed(void)
{
    static const double ring1[] = {2.5, -1.6, 0.9, -0.5, 0.2};
    static const double ring2[] = {3.5, 0.0, -2.0, 0.0, 1.0, 0.0, -0.4};
    static const double ring3[] = {2.0, 1.8, -1.7, -0.6, 0.3};
    static const double strengths[] = {0.1, 0.15, 0.2, 0.3, 0.5, 1.0};
    const double *rings[] = {ring1, ring2, ring3};
    int lens[] = {5, 7, 5};
    int found[4] = {0}, total = 0, extra = 0;
    srand(12);
    for (int s = 0; s < 6; s++) {
        int fs[4] = {0}, ts = 0;
        for (int r = 0; r < 3; r++)
            for (int axis = 0; axis < 3; axis++)
                for (int sign = 1; sign >= -1; sign -= 2) {
                    double p[8]; scaled(p, rings[r], lens[r], sign * strengths[s]);
                    T.n = 0;
                    for (int k = 0; k < 6; k++) move(&T, axis, p, lens[r], 40, 40, 0, 0.3, 0.95, 0.02);
                    for (int m = 0; m < 4; m++) { int f = knocks_found(&T, m); fs[m] += f; if (f > 6) extra += f - 6; }
                    ts += 6;
                }
        printf("  knocks at %.2f of full strength: %d/%d at 50 (phase 0), %d/%d (phase 1), %d/%d armed as the mean of two, %d/%d armed as the reading that moved\n",
               strengths[s], fs[0], ts, fs[1], ts, fs[2], ts, fs[3], ts);
        for (int m = 0; m < 4; m++) found[m] += fs[m];
        total += ts;
    }
    int native = (found[0] + found[1]) / 2;
    printf("  all: native 50 %d/%d, mean of two %d/%d, reading that moved %d/%d\n", native, total, found[2], total, found[3], total);
    CHECK(extra == 0, "%d knocks counted twice", extra);
    /* armed must find at least nine in ten of what 50 a second finds */
    CHECK(found[3] * 10 >= native * 9, "armed knocks %d vs %d at 50 a second", found[3], native);
    /* walking and running (test_walking's): what armed reads as knocks there, against 50 a second */
    static const double wk[][4] = { {1.8, 0.35, 0.2, 0.03}, {2.2, 0.5, 0.4, 0.05}, {2.8, 0.9, 0.4, 0.05}, {2.6, 1.2, 0.6, 0.05} };
    for (int w = 0; w < 4; w++) {
        srand(20 + w);
        walk(60, wk[w][0], wk[w][1], wk[w][2], wk[w][3]);
        int n50 = (knocks_found(&T, 0) + knocks_found(&T, 1)) / 2, nmean = knocks_found(&T, 2), npick = knocks_found(&T, 3);
        printf("  %.1f Hz walk/run, 1 min: knocks %d at 50, %d as the mean of two, %d as the reading that moved\n", wk[w][0], n50, nmean, npick);
        CHECK(npick <= n50 + n50 / 5 + 2, "walking %.1f Hz: %d knocks armed vs %d at 50", wk[w][0], npick, n50);
    }
    /* and at rest, nothing: 10 s of noise and slow tilts */
    T.n = 0; srand(13);
    for (int i = 0; i < 1000; i++) { double a = 0.4 * sin(i / 150.0); push(&T, sin(a) + 0.02 * rnd(), 0.02 * rnd(), cos(a) + 0.02 * rnd()); }
    CHECK(knocks_found(&T, 3) == 0, "knocks from rest and tilts");
}

int main(void)
{
    printf("flick\n");
    srand(3);
    test_flicks();
    test_snap_shake_knock();
    test_knocks_are_not_moves();
    test_walking();
    test_rest_and_tilts();
    test_thresholds();
    test_messy_and_cooldown();
    test_pose_and_claims();
    test_halving();
    test_knock_rate_armed();
    printf("  pk_flick_t: %d bytes\n", (int)sizeof(pk_flick_t));
    printf(check_failures ? "flick: %d FAILED\n" : "flick: ok\n", check_failures);
    return check_failures != 0;
}
