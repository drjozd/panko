/*
 * Heart-rate variability from the beat detector's beat times, over one measuring window of a few minutes with the
 * hand at rest. Fed one beat at a time; keeps sums only.
 *
 *   mean interval      of the beats that count
 *   RMSSD              root mean square of the differences between neighbouring intervals (both must count)
 *   breathing rate     the heart speeds up breathing in and slows breathing out, so the intervals swing at the
 *                      breathing rate: the lag (in beats) at which the swing repeats best, times the mean interval
 *   irregular beats    intervals that don't fit their neighbours and aren't a plainly missed beat
 *
 * An interval counts when it lies within a quarter of the mean of the last eight that counted (and within 0.3-2 s).
 * One about twice that mean is a beat the detector missed: left out, not called irregular.
 *
 * Checked on the recordings in tests/data against beat times found off-line (tests/test_hrv.c): RMSSD within 3 ms.
 */
#ifndef PK_HRV_H
#define PK_HRV_H

#include <stdint.h>
#include "pk_beats.h"

#define PK_HRV_MEAN_OF 8            /* intervals in the running mean */
#define PK_HRV_LAGS 12              /* longest lag, in beats, looked at for the breathing rate */
#define PK_HRV_MIN_PAIRS 40         /* pairs of neighbouring intervals before there is a result */
#define PK_HRV_IV_MIN (7u * 256u)   /* shortest and longest interval taken, 1/256 sample (0.29 s and 2.1 s at 24.2 */
#define PK_HRV_IV_MAX (50u * 256u)  /* samples a second) */

typedef struct {
    pk_beat_time_t last;            /* the previous beat */
    uint8_t have_last;
    uint8_t have_prev;              /* prev is the interval just before this one, and it counted */
    uint8_t rn, rpos;               /* the last intervals that counted */
    uint8_t xn, xpos;               /* their swings about the running mean, an unbroken run */
    uint8_t rejects;                /* intervals in a row that didn't count */
    uint16_t ring[PK_HRV_MEAN_OF];
    uint32_t rsum;
    uint16_t prev;
    int16_t x[PK_HRV_LAGS];         /* 1/64 sample */
    int32_t acc[PK_HRV_LAGS + 1];   /* sums of x[n] x[n - lag] */
    uint64_t ssd;                   /* sum of squared neighbour differences, (1/256 sample)^2 */
    uint32_t sum;                   /* of the intervals that counted, 1/256 sample */
    uint16_t pairs, n;
    uint16_t odd, total;            /* irregular intervals, and all intervals between 0.3 and 2 s or so */
} pk_hrv_t;

typedef struct {
    uint16_t mean_ms;               /* mean interval */
    uint16_t rmssd_ms;
    uint8_t breaths_x4;             /* breaths a minute x 4; 0 = no clear swing */
    uint8_t odd_pct;                /* irregular intervals, percent */
    uint16_t pairs;
} pk_hrv_out_t;

void pk_hrv_reset(pk_hrv_t *h);
/* A beat, at the detector's time (1/256 sample). After the detector restarted, times start again: the next beat
 * simply begins a new run. */
void pk_hrv_beat(pk_hrv_t *h, pk_beat_time_t t);
/*
 * The beat detector started again (a sensor restart): its times begin again from zero, so the next beat is the first
 * of a new run and no interval is taken across the break. Without this a restart in a window's first seconds could
 * pass for an interval (the new time a little above the old one).
 */
void pk_hrv_gap(pk_hrv_t *h);
/* The window's result. fs_x10: samples a second x 10. Returns 0 (and zeroes *o but for pairs) with too few pairs. */
int pk_hrv_result(const pk_hrv_t *h, uint16_t fs_x10, pk_hrv_out_t *o);

#endif
