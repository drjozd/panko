/*
 * A heart-rate reading's verdict: what a 20-40 s reading may put in the minute log.
 *
 * pk_hr gives a value from the last nine beat intervals, sample by sample. Up to 1.209 the minute log took the last
 * such value of the reading, whatever the seconds before it had said, and the accelerometer had no say. On a walking
 * hand the pulse signal carries the arm's swing, which repeats as regularly as a pulse does: the detector follows
 * whichever multiple of the swing is strongest, and the log got 150-170 beats a minute (one and a half times the step
 * rate), the step rate itself, or half of it (tests/test_hrq.c reproduces all three on a tester's recorded pulse).
 *
 * Here a reading is judged as a whole:
 *   - the seconds must agree: one vote a second for the value on show, and the best 12-beat-wide stretch must hold
 *     PK_HRQ_MIN_VOTES votes and two thirds of all votes. The value is that stretch's mean.
 *   - a value that sits on the walking rhythm is not a heart rate: with steps counted during the reading, a value
 *     within PK_HRQ_RHYTHM_PCT of 0.5, 1, 1.5 or 2 times the step rate gives no value. (A real heart rate that happens
 *     to equal one of them is lost too. Nothing in this signal can tell the two apart.)
 *   - the hand's movement during the reading grades what is left: still, or moving.
 *
 * From 1.224 the minute log keeps a walking-rhythm value too (pk_hrq_verdict), marked as read on a moving hand like
 * any other moving reading: the wearer asked to see them labelled instead of losing them. The log's four flag bits
 * are all taken, so the mark doesn't say which of the two it was; the phone works that out from the minute's steps.
 *
 * Measured basis for the grade (tests/data/night_26nov.txt, firmware 1.205): of 293 minutes with a heart rate and a
 * logged movement count of 5 or less, one lay 15 beats or more from its neighbours; of 81 with more movement, 12 did.
 */
#ifndef PK_HRQ_H
#define PK_HRQ_H

#include <stdint.h>

#define PK_HRQ_LO 30                /* beats a minute at the first bin */
#define PK_HRQ_BINS 100             /* two beats a minute each: 30-229 */
#define PK_HRQ_SPAN 6               /* bins that count as agreeing: 12 beats a minute */
#define PK_HRQ_MIN_VOTES 8          /* seconds that must agree */
#define PK_HRQ_STILL_PER_MIN 96u    /* movement a minute (pk_app.c's sum, before its division by 16) up to which the
                                       hand counts as still: a logged count of 5, the rest windows' limit */
#define PK_HRQ_MIN_STEPS 8          /* step gaps before the walking rhythm is taken as known */
#define PK_HRQ_RHYTHM_PCT 8

#define PK_HRQ_NONE 0               /* no value: the seconds didn't agree */
#define PK_HRQ_STILL 1              /* a value; the hand was still */
#define PK_HRQ_MOVING 2             /* a value; the hand moved */
#define PK_HRQ_RHYTHM 3             /* it sat on the walking rhythm: no value from pk_hrq_result, one from pk_hrq_verdict */

typedef struct {
    uint8_t votes[PK_HRQ_BINS];
    uint16_t secs;                  /* seconds fed */
    uint16_t valued;                /* ... with a value (the sum of the votes: halved with them when a bin fills) */
    uint32_t motion;                /* movement during the reading */
    uint16_t gap_sum;               /* step gaps, 1/50 s */
    uint8_t gaps;
} pk_hrq_t;

void pk_hrq_reset(pk_hrq_t *q);
/* Once a second while the reading runs: the value on show (0 = none). */
void pk_hrq_second(pk_hrq_t *q, uint8_t bpm);
/* Movement, in the units pk_app.c adds to its minute sum. */
void pk_hrq_motion(pk_hrq_t *q, uint32_t d);
/* A step, `gap` accelerometer samples (50 a second) after the one before. */
void pk_hrq_step(pk_hrq_t *q, uint32_t gap);

/* Steps a minute during the reading; 0 when fewer than PK_HRQ_MIN_STEPS gaps were seen. */
uint8_t pk_hrq_cadence(const pk_hrq_t *q);
/* 1 when the hand moved: more movement than a still minute's share, or a walking rhythm. */
int pk_hrq_moved(const pk_hrq_t *q);
/* The reading's heart rate (0 = none) and its grade (PK_HRQ_*): what the ring trusts. A value on the walking rhythm
 * gives 0 here. */
uint8_t pk_hrq_result(const pk_hrq_t *q, uint8_t *grade);
/* The same, but a value on the walking rhythm is handed over with its grade (PK_HRQ_RHYTHM) instead of dropped: what
 * the minute log keeps from 1.224, marked as read on a moving hand, for the phone to show as such or leave out. */
uint8_t pk_hrq_verdict(const pk_hrq_t *q, uint8_t *grade);

#endif
