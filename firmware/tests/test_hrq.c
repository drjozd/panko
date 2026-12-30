/*
 * A reading judged as a whole (core/pk_hrq.h), on a tester's recorded pulse and on the same pulse with a walking
 * arm's swing added. The swing is made up (no recording of a moving hand exists yet): the fundamental at half the
 * step rate with harmonics in several mixes. What the tests pin down is the mechanism, not how often it happens on a
 * real walk.
 */
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include "check.h"
#include "../core/pk_hr.h"
#include "../core/pk_hrq.h"

int check_failures;

#define MAXN 60000
static int32_t rec[MAXN];
static double sig[MAXN];

static int load(const char *name, int times)
{
    char p[256]; snprintf(p, sizeof p, "tests/data/%s.txt", name);
    FILE *f = fopen(p, "r"); if (!f) { printf("cannot open %s\n", p); exit(2); }
    char line[128]; long t, v; int n = 0;
    while (fgets(line, sizeof line, f)) {
        if (line[0] == '#' || sscanf(line, "%ld %ld", &t, &v) != 2) continue;
        if (n < MAXN) rec[n++] = (int32_t)v;
    }
    fclose(f);
    int one = n;
    for (int k = 1; k < times; k++) for (int i = 0; i < one && n < MAXN; i++) rec[n++] = rec[i];
    return n;
}

typedef struct { uint8_t bpm, grade, last, cadence; int secs; } verdict_t;

/*
 * One automatic reading as pk_app.c runs it: samples from `from`, a vote a second, over at 20 s or later once it has
 * settled on a still hand, at 40 s otherwise. `motion` is added per pulse sample; `cadence` > 0 feeds steps at that
 * rate. `last` is what firmware up to 1.209 would have logged: the value on show when the reading ended (it ended at
 * 20 s or later as soon as a value was on show with nine intervals behind it).
 */
static verdict_t reading(const double *x, int n, int from, uint32_t motion, int cadence)
{
    pk_hr_t h; pk_hrq_t q; pk_hr_reset(&h); pk_hrq_reset(&q);
    verdict_t v; memset(&v, 0, sizeof v);
    int sec = 0, old_done = 0;
    double next_step = cadence ? 24.2 * 60.0 / cadence : 0, step_at = 0;    /* step_at: in accelerometer samples (50 a second) */
    for (int i = 0; from + i < n && i < (int)(40 * 24.2); i++) {
        pk_hr_feed(&h, (int32_t)x[from + i]);
        if (motion) pk_hrq_motion(&q, motion);
        if (cadence && i >= next_step) {                /* whole samples, as the ring counts them: 25, 26, 26, 25, ... */
            double at = step_at + 3000.0 / cadence;
            pk_hrq_step(&q, (uint32_t)((long)at - (long)step_at));
            step_at = at; next_step += 24.2 * 60.0 / cadence;
        }
        if ((i + 1) * 10 / 242 > sec) {
            sec = (i + 1) * 10 / 242;
            uint8_t now = pk_hr_bpm(&h), g;
            pk_hrq_second(&q, now);
            if (!old_done) { if (now) v.last = now; if (sec >= 20 && now && h.n >= PK_HR_KEEP) old_done = 1; }
            if (sec >= 20 && pk_hrq_result(&q, &g) && g == PK_HRQ_STILL) break;
        }
    }
    v.bpm = pk_hrq_result(&q, &v.grade);
    v.cadence = pk_hrq_cadence(&q);
    v.secs = sec;
    return v;
}

static void still(const char *name, int lo, int hi)
{
    int n = load(name, 1), count = 0, good = 0, slow = 0;
    for (int i = 0; i < n; i++) sig[i] = rec[i];
    int vlo = 255, vhi = 0;
    for (int from = 0; from + (int)(20 * 24.2) <= n; from += (int)(10 * 24.2)) {
        verdict_t v = reading(sig, n, from, 0, 0);
        count++;
        if (v.bpm && v.grade == PK_HRQ_STILL && v.bpm >= lo && v.bpm <= hi) good++;
        if (v.bpm) { if (v.bpm < vlo) vlo = v.bpm; if (v.bpm > vhi) vhi = v.bpm; }
        if (v.secs > 30) slow++;
    }
    printf("  %-20s %2d readings: %2d with a still value in %d-%d (values %d-%d), %d took over 30 s\n", name, count, good, lo, hi, vlo, vhi, slow);
    CHECK(good == count, "%s: %d of %d readings gave a still value in range", name, good, count);
    CHECK(slow * 5 <= count, "%s: %d of %d readings took over 30 s", name, slow, count);
}

static void no_finger(void)
{
    int values = 0;
    for (int seed = 0; seed < 40; seed++) {
        srand((unsigned)seed + 1);
        static const int amps[] = {2, 3, 5, 20, 60};
        int amp = amps[seed % 5]; long level = 20000;
        int n = (int)(45 * 24.2);
        for (int i = 0; i < n; i++) {
            level += (rand() % 7) - 3;
            sig[i] = level + (rand() % (2 * amp + 1)) - amp + (i % 311 == 0 ? 40 * amp : 0);
        }
        if (reading(sig, n, 0, 0, 0).bpm) values++;
    }
    printf("  no finger, 40 readings on noise: %d with a value\n", values);
    CHECK(values == 0, "noise gave a heart rate in %d of 40 readings", values);
}

/* the recorded pulse plus an arm swing: fundamental at half the step rate, harmonics h[0..2], `amp` counts */
static void swing(int n, int cadence, double amp, const double *h)
{
    double ph = 0;
    for (int i = 0; i < n; i++) {
        double f = cadence / 120.0 * (1 + 0.03 * sin(2 * 3.14159265358979 * i / (24.2 * 17)));
        ph += 2 * 3.14159265358979 * f / 24.2;
        double a = 0;
        for (int k = 0; k < 3; k++) a += h[k] * sin((k + 1) * ph + 0.7 * k);
        sig[i] = rec[i] + amp * a;
    }
}

typedef struct { int n, old_wrong, old_right, new_wrong, new_right, new_rhythm, new_still_wrong; } tally_t;

static void walking(const char *name, int times, int truth, double beat, int steps_counted, tally_t *t)
{
    static const double mixes[5][3] = {{1, 0, 0}, {1, 0.5, 0.25}, {1, 0.6, 0.8}, {0.3, 1, 0}, {0.5, 0.5, 1}};
    static const int cadences[] = {92, 100, 108, 116, 124};
    int n = load(name, times);
    for (int m = 0; m < 5; m++) for (int c = 0; c < 5; c++) for (int mult = 1; mult <= 4; mult *= 2) {
        swing(n, cadences[c], beat * mult, mixes[m]);
        for (int from = (int)(5 * 24.2); from + (int)(40 * 24.2) <= n && from < (int)(100 * 24.2); from += (int)(45 * 24.2)) {
            verdict_t v = reading(sig, n, from, 40, steps_counted ? cadences[c] : 0);
            t->n++;
            if (v.last) { if (abs(v.last - truth) <= 10) t->old_right++; else t->old_wrong++; }
            if (v.bpm) {
                if (abs(v.bpm - truth) <= 10) t->new_right++;
                else { t->new_wrong++; if (v.grade == PK_HRQ_STILL) t->new_still_wrong++; }
            }
            if (v.grade == PK_HRQ_RHYTHM) t->new_rhythm++;
            if (steps_counted) CHECK(abs(v.cadence - cadences[c]) <= 1, "cadence %d read as %d", cadences[c], v.cadence);
        }
    }
}

static void units(void)
{
    pk_hrq_t q; uint8_t g;
    pk_hrq_reset(&q);
    CHECK(pk_hrq_result(&q, &g) == 0 && g == PK_HRQ_NONE, "an empty reading has a value");
    for (int i = 0; i < 7; i++) pk_hrq_second(&q, 70);
    CHECK(pk_hrq_result(&q, &g) == 0, "seven seconds were enough");
    pk_hrq_second(&q, 71);
    /* bins are two beats wide and a stretch's mean is taken from their centres: the value is good to a beat */
    CHECK(abs(pk_hrq_result(&q, &g) - 70) <= 1 && g == PK_HRQ_STILL, "eight agreeing seconds: %d grade %d", pk_hrq_result(&q, &g), g);
    /* the seconds must agree: 8 at 70 and 5 elsewhere is under two thirds */
    for (int i = 0; i < 5; i++) pk_hrq_second(&q, (uint8_t)(120 + 10 * i));
    CHECK(pk_hrq_result(&q, &g) == 0 && g == PK_HRQ_NONE, "8 of 13 seconds agreeing gave %d", pk_hrq_result(&q, &g));
    /* seconds without a value don't count against it */
    pk_hrq_reset(&q);
    for (int i = 0; i < 30; i++) pk_hrq_second(&q, i < 10 ? 64 : 0);
    CHECK(abs(pk_hrq_result(&q, &g) - 64) <= 1, "10 seconds at 64 and 20 without a value gave %d", pk_hrq_result(&q, &g));
    /* a value at the bins' edges, and the mean of a spread */
    pk_hrq_reset(&q);
    for (int i = 0; i < 10; i++) pk_hrq_second(&q, (uint8_t)(60 + i));
    uint8_t r = pk_hrq_result(&q, &g);
    CHECK(r >= 64 && r <= 65, "60..69 gave %d", r);
    pk_hrq_reset(&q);
    for (int i = 0; i < 10; i++) pk_hrq_second(&q, 229);
    CHECK(pk_hrq_result(&q, &g) == 229, "229 gave %d", pk_hrq_result(&q, &g));
    pk_hrq_reset(&q);
    for (int i = 0; i < 10; i++) { pk_hrq_second(&q, 29); pk_hrq_second(&q, 230); pk_hrq_second(&q, 255); }
    CHECK(pk_hrq_result(&q, &g) == 0, "values outside 30-229 counted");

    /* a reading that goes on for minutes (a pulse recording holds a live reading for five): the bins fill and are
     * halved, and the value stands */
    pk_hrq_reset(&q);
    for (int i = 0; i < 1500; i++) pk_hrq_second(&q, (uint8_t)(i < 900 ? 70 : 90));
    CHECK(abs(pk_hrq_result(&q, &g) - 90) <= 1 && g == PK_HRQ_STILL, "25 minutes, the last ten at 90: %d", pk_hrq_result(&q, &g));
    pk_hrq_reset(&q);
    for (int i = 0; i < 3000; i++) pk_hrq_second(&q, 70);
    CHECK(abs(pk_hrq_result(&q, &g) - 70) <= 1 && q.valued <= 255, "50 minutes at 70: %d, %u votes", pk_hrq_result(&q, &g), q.valued);

    /* movement: a still minute's share is 96, so 30 s may hold 48 */
    pk_hrq_reset(&q);
    for (int i = 0; i < 30; i++) pk_hrq_second(&q, 70);
    pk_hrq_motion(&q, 48);
    CHECK(pk_hrq_result(&q, &g) && g == PK_HRQ_STILL, "48 in 30 s is still");
    pk_hrq_motion(&q, 1);
    CHECK(pk_hrq_result(&q, &g) && g == PK_HRQ_MOVING, "49 in 30 s is moving");
    pk_hrq_motion(&q, 0xFFFFFFFFu);
    CHECK(pk_hrq_moved(&q) && q.motion == 0x3FFFFFFu, "movement isn't capped");

    /* the walking rhythm: 110 steps a minute (a gap of 27.3 samples) rules out 55, 110, 165 and 220 */
    static const struct { uint8_t bpm; uint8_t want; } cases[] = {
        {55, PK_HRQ_RHYTHM}, {110, PK_HRQ_RHYTHM}, {165, PK_HRQ_RHYTHM}, {172, PK_HRQ_RHYTHM}, {218, PK_HRQ_RHYTHM},
        {70, PK_HRQ_MOVING}, {88, PK_HRQ_MOVING}, {130, PK_HRQ_MOVING}, {190, PK_HRQ_MOVING},
    };
    for (unsigned c = 0; c < sizeof cases / sizeof cases[0]; c++) {
        pk_hrq_reset(&q);
        for (int i = 0; i < 12; i++) pk_hrq_second(&q, cases[c].bpm);
        for (int i = 0; i < 20; i++) pk_hrq_step(&q, i % 3 == 0 ? 28 : 27);
        CHECK(abs(pk_hrq_cadence(&q) - 110) <= 1, "cadence %d", pk_hrq_cadence(&q));
        uint8_t v = pk_hrq_result(&q, &g);
        CHECK(g == cases[c].want && (v != 0) == (g == PK_HRQ_MOVING), "%d beats at 110 steps a minute: value %d grade %d", cases[c].bpm, v, g);
        /* the minute log's view (1.224): the same grade, and the value even on the rhythm */
        uint8_t g2, kept = pk_hrq_verdict(&q, &g2);
        CHECK(g2 == g && abs(kept - cases[c].bpm) <= 1, "%d beats at 110 steps a minute: the log keeps %d grade %d", cases[c].bpm, kept, g2);
    }
    /* seven steps are no rhythm yet; pauses and bounces aren't steps of it */
    pk_hrq_reset(&q);
    for (int i = 0; i < 12; i++) pk_hrq_second(&q, 110);
    for (int i = 0; i < 7; i++) pk_hrq_step(&q, 27);
    pk_hrq_step(&q, 80); pk_hrq_step(&q, 5);
    CHECK(pk_hrq_cadence(&q) == 0 && abs(pk_hrq_result(&q, &g) - 110) <= 1 && g == PK_HRQ_STILL, "seven steps made a rhythm");
}

int main(void)
{
    printf("hrq\n");
    units();
    still("lying_5min", 50, 70);
    still("lying_5min_restarts", 50, 72);       /* a sensor restart every 14 s */
    still("panko_25nov", 62, 78);
    still("sitting_22s", 60, 80);
    no_finger();

    tally_t t; memset(&t, 0, sizeof t);
    walking("panko_25nov", 8, 70, 1500, 1, &t);
    walking("lying_5min", 1, 60, 7800, 1, &t);
    printf("  walking, steps counted, %d readings: up to 1.209 logs a wrong value in %d and a right one in %d;\n"
           "    now a wrong value in %d and a right one in %d (%d turned down as the walking rhythm)\n",
           t.n, t.old_wrong, t.old_right, t.new_wrong, t.new_right, t.new_rhythm);
    CHECK(t.old_wrong * 4 >= t.n, "the swing no longer fools the old way (%d of %d): is the test still a test?", t.old_wrong, t.n);
    CHECK(t.new_wrong * 50 <= t.n, "%d of %d walking readings gave a wrong value", t.new_wrong, t.n);
    CHECK(t.new_still_wrong == 0, "%d wrong values were graded still", t.new_still_wrong);

    /* The limit: a swing the step counter doesn't see. The seconds agree with each other on the wrong value, and
     * nothing here can turn it down. Every such value carries the moving grade: that is what the phone goes by. */
    tally_t u; memset(&u, 0, sizeof u);
    walking("panko_25nov", 8, 70, 1500, 0, &u);
    printf("  the same swing with no steps counted, %d readings: a wrong value in %d, a right one in %d, none graded still\n",
           u.n, u.new_wrong, u.new_right);
    CHECK(u.new_still_wrong == 0, "%d wrong values on a moving hand were graded still", u.new_still_wrong);

    printf(check_failures ? "hrq: %d FAILED\n" : "hrq: ok\n", check_failures);
    return check_failures != 0;
}
