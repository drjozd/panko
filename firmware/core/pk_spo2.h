/*
 * Blood oxygen from the red and infrared channels of the optical sensor (25 frames a second).
 *
 * The value is stock's own formula (V114/V125, 0x07fca5d6-0x07fca650), read from its code and checked by running
 * that code on the same signals (tests/test_spo2.c, tests/data/spo2):
 *     R = (red pulse / red level) / (infrared pulse / infrared level)
 *     x = (136000 - 50000 R) / 1024, and the percentage is a table over x = 70..99 (79..99 %).
 * A channel's level is its FIFO word - 260000 + 130000 x its offset setting, as stock takes it (0x07fca098).
 *
 * What differs from stock, on purpose:
 *   - Stock shows any result of 99 as 97, 98 or 99, picked anew every six seconds from a sample's remainder
 *     (0x07fca660), and raises anything below 93 to 92 before sending it (0x07fc15ca). Neither is done here: the
 *     number sent is the number worked out. x above 99 gives 99; x below 70 (R above 1.29) gives no value.
 *   - How the pulse is sized. Here: four-second windows; in each, the two channels' slopes (three samples minus the
 *     three before) are compared, and red's pulse relative to infrared's is the least-squares slope between them.
 *     A window counts only if the two channels move together (correlation 0.9 or more), the infrared slope repeats
 *     at a heartbeat's interval, the hand kept still, and both levels are sound. The result is the median over the
 *     windows that count, from three windows on.
 */
#ifndef PK_SPO2_H
#define PK_SPO2_H

#include <stdint.h>

#define PK_SPO2_WIN 100             /* samples a window */
#define PK_SPO2_SETTLE 25           /* samples dropped after a start or a change of offset */
#define PK_SPO2_KEEP 7              /* windows kept for the median */
#define PK_SPO2_MIN_WINDOWS 3
#define PK_SPO2_MINLAG 8            /* heartbeat intervals looked for, in samples: 187 down to */
#define PK_SPO2_MAXLAG 39           /* 38 beats a minute */
#define PK_SPO2_MOVED_MAX 160       /* movement allowed in a window (the caller's units: see pk_spo2_moved) */

/* why a window did not count */
enum { PK_SPO2_OK, PK_SPO2_NO_LEVEL, PK_SPO2_MOVED, PK_SPO2_NO_PULSE, PK_SPO2_NOT_ALIKE, PK_SPO2_NOT_PERIODIC, PK_SPO2_WHYS };

typedef struct {
    int32_t r[6], i[6];             /* the last six samples of each channel, newest at pos - 1 */
    uint8_t pos, have;
    uint8_t n;                      /* samples in the window so far */
    uint8_t settle;                 /* samples still to drop */
    uint8_t o_r, o_i;               /* the offsets in use */
    uint8_t nval;                   /* windows held (<= PK_SPO2_KEEP) */
    uint8_t windows;                /* windows finished, counted or not */
    uint8_t why[PK_SPO2_WHYS];      /* windows by outcome */
    uint16_t moved;
    uint16_t fs_x10;                /* samples a second x 10 (250 after a reset; the caller may measure it) */
    int32_t sum_r, sum_i;
    int64_t srr, sii, sri;          /* sums over the window of the slopes' products */
    int16_t d[PK_SPO2_WIN];         /* the infrared slope, halved */
    int32_t x[PK_SPO2_KEEP];        /* 136000 - 50000 R of the windows that counted, oldest first */
    uint8_t bpm[PK_SPO2_KEEP];
} pk_spo2_t;

void pk_spo2_reset(pk_spo2_t *s);
/* The sensor's offset settings for red and infrared. A change starts the window afresh. */
void pk_spo2_offsets(pk_spo2_t *s, uint8_t red, uint8_t ir);
/* The frames stopped for a while (the sensor searched its offsets again): the window starts afresh. */
void pk_spo2_gap(pk_spo2_t *s);
/* Movement since the last call: the sum over the accelerometer's samples of the change in magnitude (1/256 g)
 * beyond a dead band of 2. */
void pk_spo2_moved(pk_spo2_t *s, uint16_t amount);
/* One frame (the FIFO's words). Returns 1 when a window finished, counted or not. */
int pk_spo2_feed(pk_spo2_t *s, int32_t red, int32_t ir);
/* Percent (79..99), or 0: fewer than three windows counted, or the result is below the table. */
uint8_t pk_spo2_value(const pk_spo2_t *s);
/* 136000 - 50000 R, the median over the windows held (stock's value before its table); 0 with none. */
int32_t pk_spo2_x(const pk_spo2_t *s);
/* Beats a minute from the interval at which the infrared slope repeats (the median over the windows); 0 if none. */
uint8_t pk_spo2_bpm(const pk_spo2_t *s);

#endif
