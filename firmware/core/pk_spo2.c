#include "pk_spo2.h"
#include <string.h>

#define LEVEL_ZERO 260000           /* stock passes each word less this to its routine (0x07fc5808) */
#define OFFSET_STEP 130000          /* and adds this for each step of the channel's offset (0x07fca09a) */
#define LEVEL_MIN 50000
#define X_A 136000                  /* stock's two constants (its parameter block at 0x07fcb7b0) */
#define X_B 50000
#define SLOPE_MIN_SQ 400            /* the infrared slope's mean square must reach this: 20 counts */

/* stock's table 0x07fcad38, entries 70..99 */
static const uint8_t percent[30] = {
    79, 80, 80, 81, 81, 82, 82, 83, 83, 84, 84, 85, 85, 86, 87, 88, 88, 89, 90, 91, 92, 93, 94, 95, 95, 96, 97, 98, 98, 99,
};

void pk_spo2_reset(pk_spo2_t *s)
{
    memset(s, 0, sizeof *s);
    s->settle = PK_SPO2_SETTLE;
    s->fs_x10 = 250;
}

static void window_start(pk_spo2_t *s)
{
    s->n = 0; s->moved = 0;
    s->sum_r = 0; s->sum_i = 0;
    s->srr = 0; s->sii = 0; s->sri = 0;
}

void pk_spo2_gap(pk_spo2_t *s)
{
    s->settle = PK_SPO2_SETTLE; s->have = 0;
    window_start(s);
}

void pk_spo2_offsets(pk_spo2_t *s, uint8_t red, uint8_t ir)
{
    if (red == s->o_r && ir == s->o_i) return;
    s->o_r = red; s->o_i = ir;
    pk_spo2_gap(s);
}

void pk_spo2_moved(pk_spo2_t *s, uint16_t amount)
{
    uint32_t m = (uint32_t)s->moved + amount;
    s->moved = (uint16_t)(m > 0xFFFF ? 0xFFFF : m);
}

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

/* How alike the window is to itself `lag` samples earlier: the correlation x 1024. */
static int32_t self_alike(const int16_t *d, uint8_t lag)
{
    int64_t num = 0, e1 = 0, e2 = 0;
    for (uint8_t n = lag; n < PK_SPO2_WIN; n++) {
        int32_t a = d[n], b = d[n - lag];
        num += a * b; e1 += a * a; e2 += b * b;
    }
    uint32_t den = isqrt64((uint64_t)(e1 >> 8) * (uint64_t)(e2 >> 8));
    if (!den) return 0;
    int64_t c = (num >> 8) * 1024 / den;
    return (int32_t)(c > 1024 ? 1024 : c < -1024 ? -1024 : c);
}

/*
 * The interval at which the infrared slope repeats, in 1/256 sample; 0 if it doesn't: the shortest interval whose
 * correlation is a peak within an eighth of the best one, at least 0.5, and at least 0.2 above the correlation at
 * half that interval (a slow swing is alike at every short interval).
 */
static uint32_t beat_interval(const int16_t *d)
{
    int32_t c[PK_SPO2_MAXLAG + 2];
    int32_t best = 0;
    for (uint8_t l = 4; l <= PK_SPO2_MAXLAG + 1; l++) {
        c[l] = self_alike(d, l);
        if (l >= PK_SPO2_MINLAG && l <= PK_SPO2_MAXLAG && c[l] > best) best = c[l];
    }
    if (best < 512) return 0;
    for (uint8_t l = PK_SPO2_MINLAG; l <= PK_SPO2_MAXLAG; l++) {
        if (c[l] < best - best / 8 || c[l] < c[l - 1] || c[l] < c[l + 1]) continue;
        if (c[l] < 512 || c[l] - c[l / 2] < 205) return 0;
        int32_t bend = c[l - 1] - 2 * c[l] + c[l + 1];
        int32_t shift = bend < 0 ? (c[l - 1] - c[l + 1]) * 128 / bend : 0;      /* the peak's place between samples */
        if (shift > 128) shift = 128; else if (shift < -128) shift = -128;
        return (uint32_t)((int32_t)l * 256 + shift);
    }
    return 0;
}

static void window_end(pk_spo2_t *s)
{
    uint8_t why = PK_SPO2_OK;
    int32_t dc_r = s->sum_r / PK_SPO2_WIN - LEVEL_ZERO + OFFSET_STEP * s->o_r;
    int32_t dc_i = s->sum_i / PK_SPO2_WIN - LEVEL_ZERO + OFFSET_STEP * s->o_i;
    int64_t srr = s->srr, sii = s->sii, sri = s->sri;
    uint32_t lag = 0;
    if (dc_r < LEVEL_MIN || dc_i < LEVEL_MIN) why = PK_SPO2_NO_LEVEL;
    else if (s->moved > PK_SPO2_MOVED_MAX) why = PK_SPO2_MOVED;
    else if (sii < (int64_t)PK_SPO2_WIN * SLOPE_MIN_SQ || sri <= 0) why = PK_SPO2_NO_PULSE;
    else {
        while (srr >= ((int64_t)1 << 28) || sii >= ((int64_t)1 << 28)) { srr >>= 2; sii >>= 2; sri >>= 2; }
        if (sii <= 0 || sri <= 0) why = PK_SPO2_NO_PULSE;                   /* infrared's pulse is nothing beside red's */
        else if (100 * sri * sri < 81 * srr * sii) why = PK_SPO2_NOT_ALIKE; /* correlation under 0.9 */
        else if (!(lag = beat_interval(s->d))) why = PK_SPO2_NOT_PERIODIC;
    }
    if (why == PK_SPO2_OK) {
        /* red's pulse relative to infrared's (x 65536), then each over its level */
        int64_t slope = (sri << 16) / sii;
        int64_t ratio = slope * dc_i / dc_r;
        int64_t x = X_A - ((X_B * ratio) >> 16);
        if (x < -1000000) x = -1000000;
        uint32_t bpm = lag ? (60u * 256u * s->fs_x10 / 10u + lag / 2) / lag : 0;
        if (s->nval == PK_SPO2_KEEP) {
            memmove(s->x, s->x + 1, sizeof s->x - sizeof s->x[0]);
            memmove(s->bpm, s->bpm + 1, sizeof s->bpm - 1);
            s->nval--;
        }
        s->x[s->nval] = (int32_t)x;
        s->bpm[s->nval] = (uint8_t)(bpm > 255 ? 255 : bpm);
        s->nval++;
    }
    if (s->why[why] < 255) s->why[why]++;
    if (s->windows < 255) s->windows++;
    window_start(s);
}

int pk_spo2_feed(pk_spo2_t *s, int32_t red, int32_t ir)
{
    s->r[s->pos] = red; s->i[s->pos] = ir;
    s->pos = (uint8_t)((s->pos + 1) % 6);
    if (s->have < 6) s->have++;
    if (s->settle) { s->settle--; return 0; }
    if (s->have < 6) return 0;
    int32_t dr = 0, di = 0;
    for (uint8_t k = 0; k < 6; k++) {
        uint8_t at = (uint8_t)((s->pos + 5 - k) % 6);        /* k samples back */
        if (k < 3) { dr += s->r[at]; di += s->i[at]; } else { dr -= s->r[at]; di -= s->i[at]; }
    }
    s->srr += (int64_t)dr * dr; s->sii += (int64_t)di * di; s->sri += (int64_t)dr * di;
    s->sum_r += red; s->sum_i += ir;
    int32_t h = di / 2;
    s->d[s->n++] = (int16_t)(h > 32767 ? 32767 : h < -32767 ? -32767 : h);
    if (s->n < PK_SPO2_WIN) return 0;
    window_end(s);
    return 1;
}

static int32_t median_x(const pk_spo2_t *s)
{
    int32_t v[PK_SPO2_KEEP];
    for (uint8_t a = 0; a < s->nval; a++) {
        uint8_t b = a;
        for (; b > 0 && v[b - 1] > s->x[a]; b--) v[b] = v[b - 1];
        v[b] = s->x[a];
    }
    return v[s->nval / 2];
}

int32_t pk_spo2_x(const pk_spo2_t *s) { return s->nval ? median_x(s) : 0; }

uint8_t pk_spo2_value(const pk_spo2_t *s)
{
    if (s->nval < PK_SPO2_MIN_WINDOWS) return 0;
    int32_t x = median_x(s) >> 10;      /* stock shifts too (0x07fca5e6) */
    if (x < 70) return 0;
    return percent[(x > 99 ? 99 : x) - 70];
}

uint8_t pk_spo2_bpm(const pk_spo2_t *s)
{
    uint8_t v[PK_SPO2_KEEP];
    if (s->nval < PK_SPO2_MIN_WINDOWS) return 0;
    for (uint8_t a = 0; a < s->nval; a++) {
        uint8_t b = a;
        for (; b > 0 && v[b - 1] > s->bpm[a]; b--) v[b] = v[b - 1];
        v[b] = s->bpm[a];
    }
    return v[s->nval / 2];
}
