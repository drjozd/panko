/*
 * Heart rate from the beat detector: the median of the last beat-to-beat intervals.
 * The sensor delivers about 24.2 samples a second in the heart-rate mode the ring uses (stock V114's set-up).
 */
#ifndef PK_HR_H
#define PK_HR_H

#include <stdint.h>
#include "pk_beats.h"

#define PK_HR_FS_X10 242            /* samples a second x 10 */
#define PK_HR_KEEP 9                /* intervals kept for the median */
#define PK_HR_MIN_INTERVALS 5       /* before a value is reported */
/*
 * Heartbeat proof (1.221): a pulse is not only regular, it is big. Each beat pushes blood through the finger and the
 * signal swings with it; with no finger there is only a small ripple, which can be just as regular (a ring on a desk
 * logged 136-161 beats a minute from one). So no value while the beat detector's own measure of a beat's size
 * (pk_beats_t.level: the peak of the smoothed fall, x4) is under this.
 * Measured 15 Dec 2026 (firmware 1.214, LED at its cap, 10 s runs; swing = 5th to 95th percentile of the signal less
 * its one-second mean): desk 138-156, fabric 73-92, box 108-122, torch on the sensor 244-272; a warm finger, hand
 * still, 921-1088. The level runs at 0.8 (noise) to 1.3 (a pulse) times that swing, so off the finger it stays under
 * about 250 and on that finger over about 1000. Set low on purpose: a cold finger's pulse is weaker and has not been
 * measured, and a value lost on a worn ring costs more than a ripple let through.
 */
#define PK_HR_MIN_LEVEL 350
#define PK_HR_WIN 96                /* samples compared for the periodicity check (4 s) */
#define PK_HR_MAXLAG 40             /* longest beat interval checked, in samples (36 beats a minute) */
#define PK_HR_SD (PK_HR_WIN + PK_HR_MAXLAG + 2)

typedef struct {
    pk_beats_t beats;
    pk_beat_time_t last;            /* time of the previous beat in this run */
    uint8_t have_last;
    uint16_t iv[PK_HR_KEEP];        /* intervals, 1/256 sample */
    uint8_t n;                      /* intervals held (<= PK_HR_KEEP) */
    uint8_t pos;                    /* next slot */
    uint16_t beats_total;
    uint16_t fs_x10;                /* samples a second x 10 (PK_HR_FS_X10 after a reset; the caller may measure it) */
    /* the periodicity check: the last samples' three-sample differences, newest at sd_pos - 1 */
    int32_t x3[3];
    int16_t sd[PK_HR_SD];
    uint8_t sd_pos;
    uint8_t sd_n;                   /* differences held (<= PK_HR_SD) */
    uint8_t x_n;
    uint8_t periodic;               /* the signal repeats at the beat interval (checked at every beat) */
} pk_hr_t;

void pk_hr_reset(pk_hr_t *h);
/* Feeds one sample of the pulse channel. Returns 1 when a new beat arrived. */
int pk_hr_feed(pk_hr_t *h, int32_t sample);
/*
 * Beats a minute from the median interval. 0 until there is a pulse to speak of:
 *   - at least PK_HR_MIN_INTERVALS plausible intervals, two thirds of them within a fifth of the median, and
 *   - the signal itself repeats at that interval and not at half of it: the last four seconds correlate with
 *     themselves one beat earlier (r >= 0.45), and at least 0.2 better than half a beat earlier. Sensor noise (a ring
 *     on a table) makes the detector tick at its fastest rate, quite regularly, but does not repeat (r under 0.45);
 *     a slowly swinging level repeats at every short lag, half the interval included. A real pulse gives r 0.7-0.9
 *     at the beat and below 0.1 at half of it (tests/test_hr.c).
 */
uint8_t pk_hr_bpm(const pk_hr_t *h);

#endif
