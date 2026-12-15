/*
 * The rest-block log: one record for each measuring window the ring takes while the hand is at rest (every ten
 * minutes or so, day or night). It is a second pk_log with its own magic, so the same 8-byte records, check bytes
 * and sequence numbers; the record's bytes mean something else:
 *
 *   rmssd      heart-rate variability, ms (255 = 255 or more)            [pk_log_rec_t.steps]
 *   bpm        heart rate over the window, from the mean beat interval   [.hr]
 *   breaths_x4 breaths a minute x 4; 0 = no clear rhythm                 [.motion]
 *   odd_pct    irregular beat intervals, percent                         [.temp]
 *   ox         blood-oxygen figure x (core/pk_spo2.h: 99 and up reads    [.battery]
 *              99 %, 70 reads 79 %), 0 = not measured or no value
 *   flags      PK_BLOCK_*                                                [.flags]
 * The record's minute is the UTC minute in which the window ended, or its oxygen check when one followed (up to
 * 45 seconds later).
 */
#ifndef PK_BLOCK_H
#define PK_BLOCK_H

#include "pk_log.h"

#define PK_BLOCK_MAGIC 0x31424B50u  /* "PKB1" little-endian */

#define PK_BLOCK_STEADY 0x01        /* a steady pulse through the window: rmssd, bpm, breaths and odd are real */
#define PK_BLOCK_OX 0x02            /* the oxygen check ran and counted enough windows: ox is real */
#define PK_BLOCK_MOVED 0x04         /* the hand moved: the window was cut short */

typedef struct {
    uint8_t rmssd, bpm, breaths_x4, odd_pct, ox, flags;
} pk_block_t;

static inline pk_log_rec_t pk_block_pack(const pk_block_t *b)
{
    pk_log_rec_t r = {0};
    r.steps = b->rmssd; r.hr = b->bpm; r.motion = b->breaths_x4; r.temp = b->odd_pct; r.battery = b->ox;
    r.flags = (uint8_t)(b->flags & 0x0F);
    return r;
}

static inline pk_block_t pk_block_unpack(const pk_log_rec_t *r)
{
    pk_block_t b = { r->steps, r->hr, r->motion, r->temp, r->battery, (uint8_t)(r->flags & 0x0F) };
    return b;
}

#endif
