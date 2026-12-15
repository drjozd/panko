/*
 * Flicks, wrist snaps and shakes in the accelerometer stream (ring spells, firmware 1.214).
 *
 * The integer twin of the app's core/FlickDetector.kt: the same steps and the same default thresholds, so moves
 * recorded and thresholds fitted in the app carry over. Hardware independent and tested on the computer
 * (tests/test_flick.c). Readings come in 1/256 g at `fs` readings a second (50 or 100); inside, gravity and the
 * hand's own acceleration are kept in 1/65536 g.
 *
 * Per reading:
 *  - gravity `g`: a slow average of the readings (time constant tau_ms), frozen while the reading's size is more than
 *    freeze away from 1 g; the hand's own acceleration is `l = a - g`;
 *  - lobes: a run of readings where one axis of `l` keeps its sign above a_min / 2. A lobe is strong when its peak
 *    reaches a_min and its sharpest change between readings (jerk, in g per 10 ms) reaches j_min;
 *  - strong lobes close together form a group, decided once none has come for settle_ms: shake_lobes alternating lobes
 *    on one axis within shake_win_ms = shake; two opposite lobes above snap_g, the second at least snap_pct % of the
 *    first, within snap_win_ms = snap; else a flick if the first lobe lasted min_lobe_ms..max_lobe_ms and its axis is
 *    dom_x10 / 10 times the others; a group of lobes of 20 ms or less is a knock's jolt (PK_FLICK_KNOCK);
 *  - after an event nothing for cool_ms, and then only after quiet_ms of calm (|l| < quiet).
 * Direction and pose: 0..5 = +x -x +y -y +z -z. A flick's direction is its first lobe's axis and sign; the pose is
 * the axis gravity pointed along 150 ms before the move began.
 */
#ifndef PK_FLICK_H
#define PK_FLICK_H

#include <stdint.h>

#define PK_FLICK_FLICK 1
#define PK_FLICK_SNAP 2
#define PK_FLICK_SHAKE 3
#define PK_FLICK_KNOCK 4            /* a knock's jolt: decided, but not a move (the firmware sends no 06 03 for it) */

#define PK_FLICK_GROUP 6            /* lobes kept in a group (more are left out of the decision) */
#define PK_FLICK_HIST 16            /* poses kept for "150 ms before": enough up to 100 a second */

/* Thresholds (the app's FlickDetector.Config). Kept small: the detector's state lives in retained RAM. */
typedef struct {
    uint16_t a_min_mg;              /* 1200: a lobe's peak, mg */
    uint16_t j_min_mg;              /* 500: its sharpest change, mg per 10 ms */
    uint16_t snap_mg;               /* 1500 */
    uint8_t min_lobe_ms;            /* 30 */
    uint8_t max_lobe_ms;            /* 150 */
    uint8_t dom_x10;                /* 16 */
    uint8_t cool_10ms;              /* 25 */
    uint8_t quiet_ms;               /* 60 */
    uint8_t snap_pct;               /* 60 */
    uint8_t shake_lobes;            /* 3 */
    uint8_t settle_10ms;            /* 10 */
    uint8_t snap_win_10ms;          /* 25 */
    uint8_t shake_win_10ms;         /* 60 */
    uint8_t quiet_10mg;             /* 30 */
    uint8_t freeze_10mg;            /* 30 */
    uint8_t tau_10ms;               /* 40 */
} pk_flick_cfg_t;

typedef struct {
    uint16_t start, end;            /* reading numbers (low 16 bits) */
    uint16_t peak;                  /* 1/256 g */
    uint8_t dir;                    /* axis * 2 + (negative) */
} pk_flick_lobe_t;

typedef struct {
    uint8_t prim;                   /* PK_FLICK_* */
    uint8_t dir;                    /* 0..5 */
    uint8_t strength;               /* peak of the first lobe, 1/16 g (255 = more) */
    uint8_t pose;                   /* 0..5 */
    uint8_t dur_4ms;                /* the first lobe's length, 4 ms units */
    uint8_t lobes;
} pk_flick_event_t;

#define PK_FLICK_NONE 0xff          /* open_dir: no lobe open */

typedef struct {
    pk_flick_cfg_t cfg;
    uint8_t fs;                     /* 50 or 100 */
    uint8_t dt_ms;                  /* 1000 / fs */
    uint8_t started;
    uint8_t flags;                  /* bit 0 wait for calm, 1 long_end set, 2 move_idx set */
    uint32_t idx;                   /* readings fed since the reset, minus one */
    int32_t g[3];                   /* gravity, 1/65536 g */
    int16_t lprev[3];               /* the last reading's own acceleration, 1/256 g */
    uint8_t hist[PK_FLICK_HIST / 2];   /* pose of gravity at each of the last readings, two a byte */
    uint8_t hist_pos, hist_n;
    /* the open lobe */
    uint8_t open_dir;               /* PK_FLICK_NONE: none */
    uint8_t group_pose;
    uint16_t open_start, open_end;
    uint16_t open_peak, open_other, open_jerk;   /* 1/256 g */
    /* the group */
    pk_flick_lobe_t group[PK_FLICK_GROUP];
    uint16_t first_other;           /* the first lobe's largest other axis, 1/256 g */
    uint16_t group_start, group_end;            /* first lobe's start, last lobe's end (counting lobes left out) */
    uint8_t n_group;
    /* after an event */
    uint8_t cool;                   /* readings until armed again (counts down) */
    uint8_t quiet_run;              /* calm readings in a row (stops at 255) */
    uint16_t long_end;              /* last reading of the last lobe longer than 20 ms */
    uint16_t move_idx;              /* reading that decided the last flick, snap or shake */
    uint16_t events, rejects;
} pk_flick_t;

/* The thresholds of the app's FlickDetector.Config(). */
void pk_flick_defaults(pk_flick_cfg_t *c);
/* Clips every threshold into a sane range (a phone can send anything). */
void pk_flick_clip(pk_flick_cfg_t *c);
/* Starts again at `fs` readings a second (50 or 100) with `cfg` (clipped). */
void pk_flick_reset(pk_flick_t *f, const pk_flick_cfg_t *cfg, uint16_t fs);
/* Feeds one reading (`shift` turns it into 1/256 g: 4 for the ring's raw +-8 g readings, 0 if it already is).
 * Returns 1 and fills `ev` when this reading decided a move (or a knock's jolt), else 0. */
int pk_flick_feed(pk_flick_t *f, int16_t x, int16_t y, int16_t z, uint8_t shift, pk_flick_event_t *ev);
/* A lobe is open or a group waits to be decided. */
int pk_flick_busy(const pk_flick_t *f);
/* A move touched the readings from `from` (an idx, at most 30 s back) on: a lobe longer than 20 ms, open or closed, or a decided flick,
 * snap or shake. A ring knock then is the move's jolt. */
int pk_flick_claims(const pk_flick_t *f, uint32_t from);
/* The 6D pose (0..5 = +x -x +y -y +z -z) of a vector. */
uint8_t pk_flick_pose(int32_t x, int32_t y, int32_t z);

#endif
