#include <string.h>
#include "pk_hist.h"
#include "pk_sleep.h"

static void put32(uint8_t *d, uint32_t v) { d[0] = (uint8_t)v; d[1] = (uint8_t)(v >> 8); d[2] = (uint8_t)(v >> 16); d[3] = (uint8_t)(v >> 24); }

int pk_hist_wear(uint8_t found, uint8_t tried, uint8_t *worn, uint8_t *doubt)
{
    if (tried == 0) return *worn;
    if ((found >= 2 && found * 4u >= tried) || (tried == 1 && found == 1)) { *worn = 1; *doubt = 0; }
    else if ((tried >= 6 && found <= 1) || *doubt) { *worn = 0; *doubt = 1; }
    else *doubt = 1;
    return *worn;
}

/* A heart rate of the day asked for, in a block taken as worn. */
static int hr_kept(const pk_hist_t *h, uint32_t minute, const pk_log_rec_t *r)
{
    if (minute - h->from >= 1440u || !r->hr) return 0;
    uint32_t blk = (minute - h->from) / 15u;
    return (h->keep[blk / 8u] >> (blk % 8u)) & 1;
}

/* The walk again from the start, ending where the first one did: a minute logged meanwhile is in none of the three
 * (or the packets could outnumber the count announced). */
static void hr_again(pk_hist_t *h, const pk_log_t *l)
{
    uint32_t stop = h->it.stop;
    pk_log_iter_start(l, &h->it);
    pk_log_iter_range(&h->it, h->from, h->to);
    h->it.stop = stop;
}

void pk_hist_start(pk_hist_t *h, const pk_log_t *l, uint8_t kind, uint8_t day_offset, uint32_t now_local_min, int32_t off_min)
{
    memset(h, 0, sizeof *h);
    h->kind = kind;
    h->off_min = off_min;
    uint32_t day = now_local_min / 1440u - day_offset;
    h->from = (uint32_t)((int32_t)(day * 1440u) - off_min);
    h->to = h->from + 1440u;
    h->block = 0xFFFFFFFFu;
    h->tail_block = 0xFFFFFFFFu;
    h->worn = 1;
    h->wear_block = 0xFFFFFFFFu;
    memset(h->motion, PK_SLEEP_NONE, 15);
    pk_log_iter_start(l, &h->it);
    pk_log_iter_range(&h->it, h->from, h->to);
}

static void step_packet(const pk_hist_t *h, uint32_t local_min, const uint8_t *vals, uint8_t *p)
{
    memset(p, 0, 20);
    p[0] = 0x10;
    put32(p + 1, local_min * 60u);
    if (vals) memcpy(p + 5, vals, 15);
}

/* Closes the block being filled: a 0x10 packet in p if it had steps (returns 1), and a 0x11 packet waiting in
 * h->sleep_pkt if a minute was asleep. */
static int flush(pk_hist_t *h, uint8_t *p)
{
    uint8_t m[23], codes[15], off[15];
    int contiguous = h->tail_block != 0xFFFFFFFFu && h->tail_block + 15u == h->block;
    for (int k = 0; k < 4; k++) m[k] = contiguous ? h->tail[k] : PK_SLEEP_NONE;
    memcpy(m + 4, h->motion, 15);
    for (int k = 0; k < 4; k++) m[19 + k] = PK_SLEEP_NONE;
    /* an hour in a row with no movement and no pulse: off the finger (on a table). Still sleep reads 0 too, so one
     * quiet block isn't enough: automatic heart rate (every 30 minutes by default) finds a pulse on a finger. */
    int still = 1, known = 0;
    for (int k = 0; k < 15; k++) if (h->motion[k] != PK_SLEEP_NONE) { known++; if (h->motion[k]) still = 0; }
    int contiguous_now = h->tail_block != 0xFFFFFFFFu && h->tail_block + 15u == h->block;
    if (still && known && !h->hr_seen) h->still_blocks = (uint8_t)(contiguous_now && h->still_blocks < 255 ? h->still_blocks + 1 : 1);
    else h->still_blocks = 0;
    int table = h->still_blocks >= 4;
    /* a gap in the records: nothing is known about the time between, so start from "worn" again */
    if (!contiguous_now) { h->worn = 1; h->doubt = 0; }
    int worn = pk_hist_wear(h->found, h->tried, &h->worn, &h->doubt);
    for (int k = 0; k < 15; k++) off[k] = (uint8_t)(h->off[k] || table || !worn);
    if (pk_sleep_block(m, off, codes)) {
        memset(h->sleep_pkt, 0, 20);
        h->sleep_pkt[0] = 0x11;
        put32(h->sleep_pkt + 1, h->block * 60u);
        memcpy(h->sleep_pkt + 5, codes, 15);
        h->sleep_pending = 1;
    }
    memcpy(h->tail, h->motion + 11, 4);
    h->tail_block = h->block;
    if (!h->any) return 0;
    step_packet(h, h->block, h->vals, p);
    return 1;
}

int pk_hist_next(pk_hist_t *h, const pk_log_t *l, uint8_t *p, uint16_t budget)
{
    uint32_t seq, minute; pk_log_rec_t r;
    if (h->kind == 0x10) {
        if (h->sleep_pending) { memcpy(p, h->sleep_pkt, 20); h->sleep_pending = 0; return 1; }
        while (h->phase == 0) {
            if (!budget--) return 2;
            int more = pk_log_iter_next(l, &h->it, &seq, &minute, &r);
            uint32_t local = 0, block = 0xFFFFFFFEu;
            if (more) {
                if (minute - h->from >= 1440u) continue;
                local = (uint32_t)((int32_t)minute + h->off_min);
                block = local - local % 15u;
            }
            int ready = 0;
            if (block != h->block) {
                if (h->block != 0xFFFFFFFFu) ready = flush(h, p);
                h->block = block; h->any = 0; h->hr_seen = 0; h->found = 0; h->tried = 0;
                memset(h->vals, 0, 15); memset(h->motion, PK_SLEEP_NONE, 15); memset(h->off, 0, 15);
            }
            if (!more) {
                h->phase = 1;
                if (ready) return 1;
                if (h->sleep_pending) { memcpy(p, h->sleep_pkt, 20); h->sleep_pending = 0; return 1; }
                break;
            }
            uint32_t i = local - block;
            if (r.steps) { h->vals[i] = r.steps; h->any = 1; }
            h->motion[i] = (uint8_t)(r.motion == PK_SLEEP_NONE ? PK_SLEEP_NONE - 1 : r.motion);   /* 255 = no record */
            h->off[i] = (r.flags & PK_LOG_CHARGING) ? 1 : 0;
            if (r.hr) { h->hr_seen = 1; h->found++; }
            if (r.hr || (r.flags & PK_LOG_TRIED)) h->tried++;
            if (ready) return 1;
            if (h->sleep_pending) { memcpy(p, h->sleep_pkt, 20); h->sleep_pending = 0; return 1; }
        }
        if (h->phase == 1) {
            h->phase = 2;
            uint32_t day_local = (uint32_t)((int32_t)h->from + h->off_min);
            step_packet(h, day_local + 23u * 60u + 45u, 0, p);
            return 1;
        }
        h->kind = 0;
        return 0;
    }
    if (h->kind == 0x16) {
        while (h->phase == 0) {                    /* count the heart rates of the blocks taken as worn */
            if (!budget--) return 2;
            int more = pk_log_iter_next(l, &h->it, &seq, &minute, &r);
            if (more && minute - h->from >= 1440u) continue;
            uint32_t blk = more ? (minute - h->from) / 15u : 0xFFFFFFFEu;
            if (blk != h->wear_block) {
                if (h->wear_block < 96u) {
                    if (h->wear_block != h->tail_block + 1u) { h->worn = 1; h->doubt = 0; }     /* a gap before it */
                    if (pk_hist_wear(h->found, h->tried, &h->worn, &h->doubt))
                        h->keep[h->wear_block / 8u] |= (uint8_t)(1u << (h->wear_block % 8u));
                    h->tail_block = h->wear_block;
                }
                h->wear_block = blk; h->found = 0; h->tried = 0;
            }
            if (!more) { h->phase = 5; hr_again(h, l); break; }
            if (r.hr) h->found++;
            if (r.hr || (r.flags & PK_LOG_TRIED)) h->tried++;
        }
        /* The number announced is counted the way the packets are chosen below, record by record: after a clock
         * step back a block can be met twice, and its two halves need not be judged alike. */
        while (h->phase == 5) {
            if (!budget--) return 2;
            if (!pk_log_iter_next(l, &h->it, &seq, &minute, &r)) { h->phase = 1; hr_again(h, l); break; }
            if (hr_kept(h, minute, &r)) h->count++;
        }
        if (h->phase == 1) {
            memset(p, 0, 20);
            p[0] = 0x16; p[1] = 0xf0; p[6] = (uint8_t)h->count; p[7] = (uint8_t)(h->count >> 8);
            h->phase = 2;
            return 1;
        }
        while (h->phase == 2) {
            if (!budget--) return 2;
            if (!pk_log_iter_next(l, &h->it, &seq, &minute, &r)) { h->phase = 3; break; }
            if (!hr_kept(h, minute, &r)) continue;
            memset(p, 0, 20);
            p[0] = 0x16; p[1] = 0xa0;
            put32(p + 2, (uint32_t)((int32_t)minute + h->off_min) * 60u);
            /* stock leaves bytes 6-7 zero. From 1.210: byte 6 bit 1 = read on a moving hand, byte 7 = the minute's
             * movement count, so the phone can choose what to show (and change its mind later). */
            p[6] = (r.flags & PK_LOG_MOVING) ? 0x02 : 0;
            p[7] = r.motion;
            memset(p + 8, r.hr, 12);
            return 1;
        }
        if (h->phase == 3) {
            memset(p, 0, 20);
            p[0] = 0x16; p[1] = 0xff;
            h->phase = 4;
            return 1;
        }
        h->kind = 0;
        return 0;
    }
    return 0;
}
