#include "pk_log.h"

typedef struct { uint32_t magic, seq, minute, nseq; } hdr_t;

static uint32_t sec_addr(const pk_log_t *l, uint16_t s) { return l->base + (uint32_t)s * PK_LOG_SECTOR; }
static uint32_t rec_addr(const pk_log_t *l, uint16_t s, uint32_t i) { return sec_addr(l, s) + PK_LOG_HEADER + i * PK_LOG_REC; }

/* 1 valid, 0 not a log sector, -1 flash error */
static int read_hdr(const pk_log_t *l, uint16_t s, hdr_t *h)
{
    if (l->f->read(sec_addr(l, s), h, sizeof *h)) return -1;
    return (h->magic == l->magic && h->nseq == ~(h->seq ^ h->minute)) ? 1 : 0;
}

static uint8_t check(const uint8_t *b) { uint8_t c = 0x5A; for (int i = 0; i < 7; i++) c ^= b[i]; return c; }

static int rec_state(const uint8_t *b)   /* 0 erased, 1 good, -1 torn */
{
    for (int i = 0; i < 8; i++) if (b[i] != 0xFF) return b[7] == check(b) ? 1 : -1;
    return 0;
}

/* The valid sector furthest back from the current one: its first sequence number is the oldest kept. */
static uint32_t scan_first(const pk_log_t *l)
{
    uint32_t far = 0;
    for (uint16_t s = 0; s < l->sectors; s++) {
        hdr_t h;
        if (read_hdr(l, s, &h) != 1) continue;
        uint32_t d = l->cur_seq - h.seq;
        if (d < 0x80000000u && d > far) far = d;
    }
    return l->cur_seq - far;
}

static uint32_t rec_offset(const uint8_t *b) { return ((uint32_t)(b[5] >> 4) << 8) | b[6]; }

int pk_log_open(pk_log_t *l, const pk_flash_ops_t *f, uint32_t base, uint16_t sectors)
{
    return pk_log_open_as(l, f, base, sectors, PK_LOG_MAGIC);
}

int pk_log_open_as(pk_log_t *l, const pk_flash_ops_t *f, uint32_t base, uint16_t sectors, uint32_t magic)
{
    l->f = f; l->base = base; l->sectors = sectors; l->magic = magic;
    l->empty = 1; l->cur = 0; l->next = 0; l->cur_seq = 0; l->cur_base = 0; l->cur_minute = 0; l->first = 0;
    /* the current sector is the valid one with the highest first sequence number */
    hdr_t h, best = {0, 0, 0, 0};
    int found = 0;
    for (uint16_t s = 0; s < sectors; s++) {
        int v = read_hdr(l, s, &h);
        if (v < 0) return -1;
        if (v && (!found || (int32_t)(h.seq - best.seq) > 0)) { best = h; l->cur = s; found = 1; }
    }
    if (!found) { l->first = 0; return 0; }
    l->empty = 0; l->cur_seq = best.seq; l->cur_base = best.minute; l->cur_minute = best.minute;
    /* walk the records: the first erased slot is where writing continues */
    uint8_t b[8];
    uint16_t i;
    for (i = 0; i < PK_LOG_PER_SECTOR; i++) {
        if (f->read(rec_addr(l, l->cur, i), b, 8)) return -1;
        int st = rec_state(b);
        if (st == 0) break;
        if (st > 0) l->cur_minute = l->cur_base + rec_offset(b);
    }
    l->next = i;
    l->first = scan_first(l);
    return 0;
}

static int start_sector(pk_log_t *l, uint32_t minute)
{
    /* A current sector with no records (power cut after its header) is reused, so no sequence number is shared. */
    uint16_t s = l->empty ? 0 : (l->next == 0 ? l->cur : (uint16_t)((l->cur + 1) % l->sectors));
    uint32_t seq = l->empty ? 0 : l->cur_seq + l->next;
    l->empty = 0; l->cur = s; l->cur_seq = seq; l->cur_base = minute; l->cur_minute = minute; l->next = 0;
    if (l->f->erase(sec_addr(l, s))) return -1;
    /* Magic last: a header cut short by a power loss never reads as valid. */
    hdr_t h = { l->magic, seq, minute, ~(seq ^ minute) };
    if (l->f->write(sec_addr(l, s) + 4, (const uint8_t *)&h + 4, sizeof h - 4)) return -1;
    if (l->f->write(sec_addr(l, s), &h, 4)) return -1;
    l->first = scan_first(l);
    return 0;
}

int pk_log_append(pk_log_t *l, uint32_t minute, const pk_log_rec_t *r)
{
    if (!l->empty && l->next > 0 && minute == l->cur_minute) return 0;   /* one record a minute: keep the first */
    /* A clock step back within the sector's span is just a smaller offset; the sequence number keeps the order. */
    if (l->empty || l->next >= PK_LOG_PER_SECTOR || minute < l->cur_base || minute - l->cur_base > 4095) {
        if (start_sector(l, minute)) return -1;
    }
    uint32_t off = minute - l->cur_base;
    uint8_t b[8] = { r->steps, r->hr, r->motion, r->temp, r->battery,
                     (uint8_t)((r->flags & 0x0F) | ((off >> 8) << 4)), (uint8_t)off, 0 };
    b[7] = check(b);
    uint16_t slot = l->next++;   /* a failed write leaves a torn slot behind: never write over it */
    l->cur_minute = minute;
    return l->f->write(rec_addr(l, l->cur, slot), b, 8) ? -1 : 0;
}

uint32_t pk_log_next(const pk_log_t *l) { return l->empty ? 0 : l->cur_seq + l->next; }

uint32_t pk_log_first(const pk_log_t *l) { return l->empty ? 0 : l->first; }

int pk_log_read(const pk_log_t *l, uint32_t seq, uint32_t *minute, pk_log_rec_t *r)
{
    if (l->empty) return -1;
    uint32_t first = pk_log_first(l);
    if (seq - first >= pk_log_next(l) - first) return -1;   /* older than the oldest kept, or not written yet */
    /* the sector holding seq is the valid one with the nearest first sequence number at or below it */
    int found = 0; uint16_t sec = 0; hdr_t best = {0, 0, 0, 0}; uint32_t bestd = 0;
    for (uint16_t s = 0; s < l->sectors; s++) {
        hdr_t h;
        if (read_hdr(l, s, &h) != 1) continue;
        uint32_t d = seq - h.seq;                         /* records from that sector's start to seq */
        if (l->cur_seq - h.seq >= 0x80000000u) continue;  /* not part of this run */
        if (d >= PK_LOG_PER_SECTOR) continue;
        if (!found || d < bestd) { found = 1; sec = s; best = h; bestd = d; }
    }
    if (!found) return -1;
    uint8_t b[8];
    if (l->f->read(rec_addr(l, sec, bestd), b, 8)) return -1;
    int st = rec_state(b);
    if (st == 0) return -1;
    if (st < 0) return 1;
    *minute = best.minute + rec_offset(b);
    r->steps = b[0]; r->hr = b[1]; r->motion = b[2]; r->temp = b[3]; r->battery = b[4]; r->flags = b[5] & 0x0F;
    return 0;
}

void pk_log_iter_start(const pk_log_t *l, pk_log_iter_t *it)
{
    it->seq = pk_log_first(l);
    it->left = 0;           /* no sector located yet */
    it->stop = pk_log_next(l);
    it->from = 0; it->to = 0xFFFFFFFFu;
}

void pk_log_iter_range(pk_log_iter_t *it, uint32_t from, uint32_t to) { it->from = from; it->to = to; }

#define CHUNK 8             /* records read at once */

int pk_log_iter_next(const pk_log_t *l, pk_log_iter_t *it, uint32_t *seq, uint32_t *minute, pk_log_rec_t *r)
{
    while (!l->empty && it->seq != it->stop) {
        if (it->left == 0) {
            /* locate the sector holding it->seq (as pk_log_read does), and the start of the one after it */
            int found = 0; uint32_t bestd = 0, nextd = 0xFFFFFFFFu;
            for (uint16_t s = 0; s < l->sectors; s++) {
                hdr_t h;
                if (read_hdr(l, s, &h) != 1) continue;
                if (l->cur_seq - h.seq >= 0x80000000u) continue;        /* not part of this run */
                uint32_t d = it->seq - h.seq;
                if (d < PK_LOG_PER_SECTOR && (!found || d < bestd)) { found = 1; bestd = d; it->sec = s; it->base = h.minute; }
                uint32_t a = h.seq - it->seq;                             /* a later sector's start */
                if (a != 0 && a < 0x80000000u && a < nextd) nextd = a;
            }
            uint32_t to_stop = it->stop - it->seq;
            if (!found) {                                                 /* lost: jump to the next sector's start */
                it->seq += nextd < to_stop ? nextd : to_stop;
                continue;
            }
            uint32_t left = PK_LOG_PER_SECTOR - bestd;
            if (nextd < left) left = nextd;                               /* a sector started early (clock step) */
            if (to_stop < left) left = to_stop;
            /* a sector's minutes lie in [base, base + 4095]: skip it whole when that misses the range */
            if (it->base >= it->to || it->base + 4095u < it->from) { it->seq += left; continue; }
            it->idx = (uint16_t)bestd;
            it->left = (uint16_t)left;
            it->have = 0;
        }
        if (it->have == 0) {                                              /* refill the buffer */
            uint8_t n = (uint8_t)(it->left < CHUNK ? it->left : CHUNK);
            /* stay inside the 4 KB sector */
            if (l->f->read(rec_addr(l, it->sec, it->idx), it->buf, (uint32_t)n * PK_LOG_REC)) {
                it->seq += n; it->idx = (uint16_t)(it->idx + n); it->left = (uint16_t)(it->left - n);
                continue;
            }
            it->have = n; it->pos = 0;
        }
        const uint8_t *b = it->buf + it->pos * PK_LOG_REC;
        uint32_t s = it->seq++;
        it->idx++; it->left--; it->pos++; it->have--;
        if (rec_state(b) != 1) continue;
        *seq = s;
        *minute = it->base + rec_offset(b);
        r->steps = b[0]; r->hr = b[1]; r->motion = b[2]; r->temp = b[3]; r->battery = b[4]; r->flags = b[5] & 0x0F;
        return 1;
    }
    return 0;
}
