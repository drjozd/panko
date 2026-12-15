/* The step counter on synthetic accelerometer signals (50 a second, raw +-8 g units: 4096 = 1 g). */
#include <math.h>
#ifndef M_PI
#define M_PI 3.14159265358979323846
#endif
#include <stdlib.h>
#include "check.h"
#include "../core/pk_steps.h"

int check_failures;

static double noise(void) { return ((rand() % 2001) - 1000) / 1000.0; }

/* gravity along a slowly turning direction, plus a bounce per step and an arm swing every two steps */
static int walk(double seconds, double cadence_hz, double bounce_g, double noise_g, double swing_g)
{
    pk_steps_t s; pk_steps_reset(&s);
    int steps = 0;
    for (int i = 0; i < (int)(seconds * 50); i++) {
        double t = i / 50.0;
        double gx = sin(0.05 * t) * 0.3, gy = 0.4, gz = sqrt(1 - gx * gx - gy * gy);
        double b = bounce_g * pow(sin(M_PI * cadence_hz * t), 8) * (cadence_hz > 0);
        double sw = swing_g * sin(M_PI * cadence_hz * t);
        double x = gx + sw + noise_g * noise(), y = gy + noise_g * noise(), z = gz + b + noise_g * noise();
        steps += pk_steps_feed(&s, (int16_t)(x * 4096), (int16_t)(y * 4096), (int16_t)(z * 4096), 4);
    }
    return steps;
}

/* random hand movements: bursts of motion at irregular times */
static int fidget(double seconds)
{
    pk_steps_t s; pk_steps_reset(&s);
    int steps = 0; double next = 1, end = 0, f = 0;
    for (int i = 0; i < (int)(seconds * 50); i++) {
        double t = i / 50.0;
        if (t > next) { end = t + 0.3 + (rand() % 100) / 100.0; f = 2 + rand() % 6; next = end + 1 + (rand() % 400) / 100.0; }
        double a = t < end ? 0.35 * sin(2 * M_PI * f * t) : 0;
        steps += pk_steps_feed(&s, (int16_t)((0.2 + a) * 4096), (int16_t)((0.3 + 0.02 * noise()) * 4096),
                               (int16_t)((0.93 + a * 0.5) * 4096), 4);
    }
    return steps;
}

int main(void)
{
    printf("steps\n");
    srand(7);
    int still = walk(300, 0, 0, 0.01, 0);
    int w1 = walk(60, 1.8, 0.35, 0.03, 0.2);       /* 108 steps */
    int w2 = walk(60, 1.4, 0.25, 0.03, 0.3);       /* 84 steps, slow walk */
    int run = walk(60, 2.8, 0.9, 0.05, 0.4);       /* 168 steps */
    int fid = fidget(600);
    printf("  still %d, walk 1.8 Hz %d/108, slow 1.4 Hz %d/84, run 2.8 Hz %d/168, 10 min fidgeting %d\n", still, w1, w2, run, fid);
    CHECK(still == 0, "still: %d steps", still);
    CHECK(w1 >= 100 && w1 <= 110, "walk: %d", w1);
    CHECK(w2 >= 76 && w2 <= 86, "slow walk: %d", w2);
    CHECK(run >= 155 && run <= 170, "run: %d", run);
    CHECK(fid <= 30, "fidgeting: %d steps", fid);
    printf(check_failures ? "steps: %d FAILED\n" : "steps: ok\n", check_failures);
    return check_failures != 0;
}
