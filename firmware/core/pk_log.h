/*
 * The ring's minute log: one 8-byte record a minute in SPI flash, numbered by sequence so the phone can ask for
 * "everything after N" (no weekday pages, no ring-local clock).
 *
 * Layout: a run of 4 KB sectors used as a ring buffer. Each sector starts with a 16-byte header
 *   u32 magic 'PKL1', u32 first sequence number, u32 UTC minute of the first record, u32 ~(sequence ^ minute)
 * The magic is written last, so a header cut short by a power loss never reads as valid.
 * followed by 510 records of 8 bytes:
 *   steps, heart rate (bpm, 0 = none), motion score, temperature ((°C − 20) × 4, 0 = none), battery %,
 *   flags (low 4 bits) | minute offset bits 8–11 (high 4 bits), minute offset bits 0–7, check byte
 *   (XOR of bytes 0–6 ^ 0x5A). The minute offset counts from the sector's first minute, so a record lost to a power
 *   cut doesn't shift the times of the records after it.
 * Erased flash reads 0xFF, so an unwritten record is all 0xFF. A record cut short by a power loss fails its
 * check byte and is skipped, and the next record goes in the slot after it. Sequence numbers run on without gaps
 * across sectors and give the order; minutes may step back inside a sector when the phone corrects the clock. A new
 * sector starts when the current one is full, when the clock goes back before the sector's first minute, or when
 * the offset would pass 4095 minutes.
 *
 * On the ring the minute log lives at 0x51000–0x60FFF (16 sectors, about 5.6 days; 19 sectors to 0x63FFF before
 * 1.209) and the rest-block log (core/pk_block.h) at 0x61000–0x63FFF: clear of the stock firmware's data
 * (0x21000–0x50FFF), of the trial record (0x64000) and of the update staging area (0x65000).
 */
#ifndef PK_LOG_H
#define PK_LOG_H

#include <stdint.h>

#define PK_LOG_SECTOR 4096u
#define PK_LOG_HEADER 16u
#define PK_LOG_REC 8u
#define PK_LOG_PER_SECTOR ((PK_LOG_SECTOR - PK_LOG_HEADER) / PK_LOG_REC)   /* 510 */
#define PK_LOG_MAGIC 0x314C4B50u   /* "PKL1" little-endian */

typedef struct {
    /* All return 0 on success. write() may only clear bits (NOR flash); erase() sets a 4 KB sector to 0xFF. */
    int (*read)(uint32_t addr, void *buf, uint32_t n);
    int (*write)(uint32_t addr, const void *buf, uint32_t n);
    int (*erase)(uint32_t sector_addr);
} pk_flash_ops_t;

typedef struct {
    uint8_t steps;
    uint8_t hr;
    uint8_t motion;
    uint8_t flags;
    uint8_t temp;      /* (°C − 20) × 4; 0 = none */
    uint8_t battery;
} pk_log_rec_t;

/* flags: 4 bits */
#define PK_LOG_WORN 0x01
#define PK_LOG_CHARGING 0x02
#define PK_LOG_TRIED 0x04       /* a heart-rate reading ran for 20 s or more of this minute (hr 0: it found no pulse).
                                   From 1.210 not set when the hand moved and no value came of it. */
#define PK_LOG_MOVING 0x08      /* the minute's heart rate was read on a moving hand (core/pk_hrq.h; from 1.210).
                                   From 1.224 that includes a value on the walking rhythm, which was dropped before. */

typedef struct {
    const pk_flash_ops_t *f;
    uint32_t base;          /* flash address of sector 0 */
    uint16_t sectors;
    uint16_t cur;           /* sector being written */
    uint16_t next;          /* next free record slot in it (PK_LOG_PER_SECTOR = full) */
    uint32_t cur_seq;       /* sequence number of the current sector's first record */
    uint32_t cur_base;      /* UTC minute of the current sector's first record */
    uint32_t cur_minute;    /* UTC minute of the last record written */
    uint32_t first;         /* oldest sequence number kept (cached) */
    uint32_t magic;         /* what a sector of this log starts with */
    uint8_t empty;          /* no sector written yet */
} pk_log_t;

/* Scans the flash and finds where to continue. Never erases. */
int pk_log_open(pk_log_t *l, const pk_flash_ops_t *f, uint32_t base, uint16_t sectors);
/* The same for a second log with its own magic (core/pk_block.h). A sector that starts with anything else, another
 * log's sectors included, counts as unused: it is erased when this log's writing reaches it. */
int pk_log_open_as(pk_log_t *l, const pk_flash_ops_t *f, uint32_t base, uint16_t sectors, uint32_t magic);

/* Appends a record for UTC minute `minute`. Returns 0, or -1 on a flash error. */
int pk_log_append(pk_log_t *l, uint32_t minute, const pk_log_rec_t *r);

/* Sequence number of the oldest record still kept, and of the next record to be written. */
uint32_t pk_log_first(const pk_log_t *l);
uint32_t pk_log_next(const pk_log_t *l);

/* Reads record `seq`. Returns 0 with its UTC minute; 1 if that slot was lost (torn write); -1 if not kept. */
int pk_log_read(const pk_log_t *l, uint32_t seq, uint32_t *minute, pk_log_rec_t *r);

/* Walks the records from the oldest to the newest kept when it started (records appended later are not visited),
 * reading each sector's header once and records eight at a time. Torn or lost records are skipped. */
typedef struct {
    uint32_t seq;           /* next sequence number to visit */
    uint32_t stop;          /* pk_log_next() when the walk started */
    uint32_t base;          /* UTC minute of the current sector's first record */
    uint32_t from, to;      /* only sectors that can hold minutes in [from, to) are read */
    uint16_t sec, idx, left;
    uint8_t have, pos;
    uint8_t buf[8 * PK_LOG_REC];
} pk_log_iter_t;
void pk_log_iter_start(const pk_log_t *l, pk_log_iter_t *it);
/* Optional, after start: skip sectors that can't hold minutes in [from, to) (records outside may still come back). */
void pk_log_iter_range(pk_log_iter_t *it, uint32_t from, uint32_t to);
/* 1 with the next record, 0 at the end. */
int pk_log_iter_next(const pk_log_t *l, pk_log_iter_t *it, uint32_t *seq, uint32_t *minute, pk_log_rec_t *r);

#endif
