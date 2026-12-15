/*
 * Sleep codes per minute in stock's 0x11 format, from the minute log's movement counts.
 *
 * Stock writes 40 (light) or 99 (deep) and decides deep for a whole 15-minute block at a time (its nights in Panko's
 * database, Oct-Nov 2026: 21-33 % deep, in runs of 15-60 minutes, hardly an awake minute inside the night).
 * Here:
 *   - a minute is asleep when the weighted mean movement of the nine minutes around it is at most 25: one turn in
 *     bed (a minute of 30-110 among still ones) stays asleep, getting up (minutes of 200+) does not;
 *   - a block asleep throughout whose movement adds up to 30 or less is deep.
 * The minutes after a block aren't known when it is scored, so its last four lean on what came before.
 *
 * Movement count (pk_app.c): per accelerometer sample, the change of the acceleration's magnitude in 1/256 g beyond a
 * dead band of 2 (sensor noise), summed over the minute and divided by 16, at most 255. Asleep reads 0-2 a minute,
 * a turn 15-110, awake and moving 255.
 *
 * Fitted on one night (tests/data/night_26nov.txt, 25-26 Nov 2026: asleep 00:09-05:50, 5 h 16 min, 33 % deep, up once
 * around 02:45). To be checked against more nights.
 */
#ifndef PK_SLEEP_H
#define PK_SLEEP_H

#include <stdint.h>

#define PK_SLEEP_LIGHT 40
#define PK_SLEEP_DEEP 99
#define PK_SLEEP_NONE 0xFF          /* a minute with no record */

/*
 * m: movement counts for 23 minutes: 4 before the block, its 15, 4 after (PK_SLEEP_NONE where unknown).
 * off: per minute of the block, 1 if the ring wasn't worn or was charging.
 * Writes 15 codes; returns how many minutes are asleep.
 */
uint8_t pk_sleep_block(const uint8_t *m, const uint8_t *off, uint8_t *codes);

#endif
