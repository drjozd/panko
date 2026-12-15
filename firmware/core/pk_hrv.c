#include "pk_hrv.h"
#include <string.h>

void pk_hrv_reset(pk_hrv_t *h) { memset(h, 0, sizeof *h); }

static uint32_t isqrt64(uint64_t v)
{
    uint64_t r = 0, bit = (uint64_t)1 << 62;
    while (bit > v) bit >>= 2;
    while (bit) {
        if (v >= r + bit) { v -= r + bit; r = (r >> 1) + bit; }
        else r >>= 1;
        bit >>= 2;
    }
    return (uint32_t)r;
}

static void chain_break(pk_hrv_t *h) { h->have_prev = 0; h->xn = 0; }

void pk_hrv_gap(pk_hrv_t *h) { h->have_last = 0; chain_break(h); }

void pk_hrv_beat(pk_hrv_t *h, pk_beat_time_t t)
{
    uint32_t iv = t - h->last;
    int first = !h->have_last;
    h->last = t; h->have_last = 1;
    if (first) return;
    if (iv < PK_HRV_IV_MIN || iv > PK_HRV_IV_MAX) {         /* a gap, a restart (times began again), or a glitch */
        chain_break(h);
        /* the running mean may be stale after a long gap: let the next intervals set it afresh */
        if (iv > 4u * PK_HRV_IV_MAX) { h->rn = 0; h->rsum = 0; h->rejects = 0; }
        return;
    }
    if (h->total < 0xFFFF) h->total++;
    uint32_t mean = h->rn ? h->rsum / h->rn : iv;
    uint32_t dev = iv > mean ? iv - mean : mean - iv;
    if (h->rn >= PK_HRV_MEAN_OF / 2 && dev * 4 > mean) {
        /* doesn't fit. About twice the mean: a beat the detector missed. Anything else: irregular. */
        uint32_t dev2 = iv > 2 * mean ? iv - 2 * mean : 2 * mean - iv;
        if (dev2 * 4 > 2 * mean && h->odd < 0xFFFF) h->odd++;
        chain_break(h);
        /* four in a row: the heart rate has moved; start the running mean afresh */
        if (++h->rejects >= 4) { h->rn = 0; h->rsum = 0; h->rejects = 0; }
        return;
    }
    h->rejects = 0;
    if (h->n < 0xFFFF) { h->n++; h->sum += iv; }
    if (h->have_prev && h->pairs < 0xFFFF) {
        int32_t d = (int32_t)iv - (int32_t)h->prev;
        h->ssd += (uint64_t)((int64_t)d * d);
        h->pairs++;
    }
    h->prev = (uint16_t)iv; h->have_prev = 1;
    /* the swing about the mean of the intervals before this one */
    if (h->rn >= PK_HRV_MEAN_OF / 2 && h->n < 2000) {       /* (2000 beats: the sums below can't overflow) */
        int32_t x = ((int32_t)iv - (int32_t)mean) / 4;
        for (uint8_t lag = 1; lag <= h->xn; lag++)
            h->acc[lag] += x * h->x[(uint8_t)(h->xpos + PK_HRV_LAGS - lag) % PK_HRV_LAGS];
        h->acc[0] += x * x;
        h->x[h->xpos] = (int16_t)x;
        h->xpos = (uint8_t)((h->xpos + 1) % PK_HRV_LAGS);
        if (h->xn < PK_HRV_LAGS) h->xn++;
    }
    if (h->rn == PK_HRV_MEAN_OF) h->rsum -= h->ring[h->rpos]; else h->rn++;
    h->ring[h->rpos] = (uint16_t)iv; h->rsum += iv;
    h->rpos = (uint8_t)((h->rpos + 1) % PK_HRV_MEAN_OF);
}

/* 1/256 sample to milliseconds */
static uint32_t to_ms(uint32_t units, uint16_t fs_x10) { return (units * 10000u + 128u * fs_x10) / (256u * fs_x10); }

int pk_hrv_result(const pk_hrv_t *h, uint16_t fs_x10, pk_hrv_out_t *o)
{
    memset(o, 0, sizeof *o);
    o->pairs = h->pairs;
    if (h->pairs < PK_HRV_MIN_PAIRS || !h->n || !fs_x10) return 0;
    uint32_t mean = h->sum / h->n;
    o->mean_ms = (uint16_t)to_ms(mean, fs_x10);
    uint32_t r = to_ms(isqrt64(h->ssd / h->pairs), fs_x10);
    o->rmssd_ms = (uint16_t)(r > 0xFFFF ? 0xFFFF : r);
    o->odd_pct = (uint8_t)(h->total ? (uint32_t)h->odd * 100u / h->total : 0);
    /* breathing: the swing repeats at its own period and, a little less well, at twice that. Take the shortest lag
     * from 2 beats up that is a peak and within six tenths of the best peak, if it repeats at all (r >= 0.2). */
    uint8_t best = 0, top = 0;
    for (uint8_t lag = 2; lag < PK_HRV_LAGS; lag++) {
        if (h->acc[lag] <= h->acc[lag - 1] || h->acc[lag] < h->acc[lag + 1]) continue;
        if (!top || h->acc[lag] > h->acc[top]) top = lag;
    }
    for (uint8_t lag = 2; top && lag <= top; lag++) {
        if (h->acc[lag] <= h->acc[lag - 1] || h->acc[lag] < h->acc[lag + 1]) continue;
        if ((int64_t)h->acc[lag] * 10 >= (int64_t)h->acc[top] * 6) { best = lag; break; }
    }
    if (best && h->acc[0] > 0 && (int64_t)h->acc[best] * 5 >= h->acc[0]) {
        int64_t bend = (int64_t)h->acc[best - 1] - 2 * (int64_t)h->acc[best] + h->acc[best + 1];
        int64_t shift = bend < 0 ? ((int64_t)h->acc[best - 1] - h->acc[best + 1]) * 128 / bend : 0;
        if (shift > 128) shift = 128; else if (shift < -128) shift = -128;
        uint32_t lag_q8 = (uint32_t)((int32_t)best * 256 + (int32_t)shift);
        /* breaths a minute x 4 = 240 s / (lag x mean interval) */
        uint32_t b4 = (240u * 1000u * 256u + (lag_q8 * o->mean_ms) / 2) / (lag_q8 * o->mean_ms);
        if (b4 >= 6u * 4u && b4 <= 30u * 4u) o->breaths_x4 = (uint8_t)b4;
    }
    return 1;
}
