/*
 * Step counting on the ring's accelerometer (50 samples a second).
 *
 * The magnitude of the acceleration (in 1/256 g) loses its slow part (gravity, posture) through a moving baseline and
 * is smoothed over four samples. A step is a rise above +threshold after a dip below -threshold/2, at least 0.3 s after
 * the previous one. Hands move all day without walking, so steps only count in a rhythm: the first PK_STEPS_RUN
 * candidates must come 0.3-1.4 s apart; then they are all counted at once, and every further step counts as long as the
 * gaps stay under 2 s.
 */
#ifndef PK_STEPS_H
#define PK_STEPS_H

#include <stdint.h>

#define PK_STEPS_FS 50
#define PK_STEPS_RUN 6
#define PK_STEPS_THRESH 20          /* 0.08 g */

typedef struct {
    int32_t base;                   /* baseline x 64 */
    int16_t lp[4];
    uint8_t lp_pos;
    uint8_t armed;                  /* dipped below -threshold/2 since the last step */
    uint8_t candidates;             /* steps in the current rhythm not yet counted */
    uint8_t counting;               /* the rhythm is established */
    uint16_t since;                 /* samples since the last step */
    uint8_t started;
} pk_steps_t;

void pk_steps_reset(pk_steps_t *s);
/* Feeds one sample (any unit; `shift` turns it into 1/256 g: 4 for the ring's raw +-8 g readings).
 * Returns the number of steps that became countable with this sample (usually 0 or 1, PK_STEPS_RUN when a rhythm
 * is first recognised). */
uint8_t pk_steps_feed(pk_steps_t *s, int16_t x, int16_t y, int16_t z, uint8_t shift);

/* Integer square root (rounded down). */
uint32_t pk_isqrt(uint32_t v);

#endif
