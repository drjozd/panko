/*
 * Stock-format history from the minute log, one packet at a time (the phone's Panko app reads it exactly as it reads
 * stock firmware's history: core/src/main/kotlin/panko/core/Decoder.kt).
 *
 *   10 d -> one 0x10 packet per local 15-minute block with steps: 10 <u32 local seconds> <15 x steps per minute>,
 *           and one 0x11 packet (same layout, sleep codes, core/pk_sleep.h) per block with a minute asleep;
 *           then an all-zero block dated 23:45 that day (as stock does; the app counts blocks to see an answer).
 *   16 d -> 16 f0 with the count at bytes 6-7, then one 16 a0 <u32 local seconds> <grade> <movement> <12 x bpm> per
 *           minute with a heart rate, then 16 ff. Stock sends 00 00 for grade and movement; here grade bit 1 is set
 *           when the reading was taken on a moving hand, and movement is the minute's logged count.
 * Times are local wall-clock seconds (the phone's time sync sends UTC + offset and reads history back the same way).
 * The log is in UTC minutes; the offset in force now converts them.
 */
#ifndef PK_HIST_H
#define PK_HIST_H

#include <stdint.h>
#include "pk_log.h"

typedef struct {
    uint8_t kind;           /* 0 idle, 0x10 steps, 0x16 heart rate */
    uint8_t phase;          /* 16: 0 wear, 5 counting, 1 header, 2 minutes, 3 end; 10: 0 blocks, 1 the 23:45 block */
    uint32_t from, to;      /* UTC minutes [from, to) */
    int32_t off_min;        /* local offset, minutes */
    pk_log_iter_t it;
    uint32_t block;         /* local minute of the block being filled (10) */
    uint8_t vals[15];
    uint8_t any;
    uint8_t motion[15];     /* PK_SLEEP_NONE = no record */
    uint8_t off[15];        /* charging or not worn */
    uint8_t hr_seen;
    uint8_t still_blocks;   /* blocks in a row with no movement and no heart rate */
    uint8_t found, tried;   /* minutes of the block with a heart rate, and with a reading at all */
    uint8_t worn;           /* the ring is taken to be on a finger (see pk_hist_wear) */
    uint8_t doubt;          /* a block's readings found too little pulse; a second such block means off */
    uint32_t wear_block;    /* the block the wear state was last moved by (16: the block being counted) */
    uint8_t keep[12];       /* 16: the day's 96 blocks whose heart rates are sent */
    uint8_t tail[4];        /* the previous block's last four movement counts */
    uint32_t tail_block;
    uint8_t sleep_pkt[20];
    uint8_t sleep_pending;
    uint16_t count;
} pk_hist_t;

/*
 * Is the ring on a finger? Each 15-minute block is judged by its heart-rate readings: `tried` minutes had a reading
 * running, `found` of them got a heart rate. On a finger at rest nine readings in ten find a pulse; off the finger
 * about one in thirty does (a false one: measured on the ring, 26 Nov 2026).
 *   found >= 2 and at least a quarter of tried               -> worn
 *   one reading, and it found a heart rate                   -> worn (readings half an hour apart leave one to a
 *                                                               block, and a false one is one chance in thirty)
 *   tried >= 6 and found <= 1                                -> off
 *   anything else with a reading                             -> off if the block with readings before it said the same
 *   no reading                                               -> no change
 * A rest window (image/src/pk_app.c) is two minutes of reading every ten while the hand is still, so a block of
 * the night holds two to four readings.
 * Sleep is only reported for blocks taken as worn, and heart rates only from them.
 * Returns the new state; *worn and *doubt carry it from block to block (start with 1 and 0).
 */
int pk_hist_wear(uint8_t found, uint8_t tried, uint8_t *worn, uint8_t *doubt);

/* Starts a request for the local day `day_offset` days before the one holding local minute `now_local_min`. */
void pk_hist_start(pk_hist_t *h, const pk_log_t *l, uint8_t kind, uint8_t day_offset, uint32_t now_local_min, int32_t off_min);
/* Fills p (20 bytes) with the next packet and returns 1; returns 0 when the request is complete. Reads at most
 * `budget` records per call; returns 2 when it used the budget without a packet ready (call again). */
int pk_hist_next(pk_hist_t *h, const pk_log_t *l, uint8_t *p, uint16_t budget);

#endif
