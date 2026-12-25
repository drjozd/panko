#include "pk_hr.h"
#include "pk_steps.h"   /* pk_isqrt */

/* 60 s x samples a second x 256: an interval of I (1/256 sample) is K / I beats a minute */
static uint32_t k_of(const pk_hr_t *h) { return 60u * h->fs_x10 * 256u / 10u; }

void pk_hr_reset(pk_hr_t *h)
{
    pk_beats_reset(&h->beats);
    h->have_last = 0;
    h->n = h->pos = 0;
    h->beats_total = 0;
    h->fs_x10 = PK_HR_FS_X10;
    h->sd_pos = 0; h->sd_n = 0; h->x_n = 0; h->periodic = 0;
}

static int32_t sd_back(const pk_hr_t *h, uint16_t k)   /* k = 0: the newest; k < PK_HR_SD */
{
    uint16_t i = (uint16_t)(h->sd_pos + PK_HR_SD - 1u - k);
    if (i >= PK_HR_SD) i = (uint16_t)(i - PK_HR_SD);
    return h->sd[i];
}

/* Correlation (x 1000) of the last PK_HR_WIN differences with the same stretch `lag` samples earlier; -1000 when there
 * isn't enough signal yet. */
static int32_t corr_at(const pk_hr_t *h, uint8_t lag)
{
    if (lag == 0 || h->sd_n < PK_HR_WIN + lag) return -1000;
    int32_t maxabs = 1;
    for (uint16_t k = 0; k < PK_HR_WIN + lag; k++) { int32_t v = sd_back(h, k); if (v < 0) v = -v; if (v > maxabs) maxabs = v; }
    uint8_t shift = 0;
    while ((maxabs >> shift) > 2047) shift++;           /* products below 2^22, sums of 96 below 2^29 */
    int32_t num = 0; uint32_t da = 0, db = 0;
    for (uint16_t k = 0; k < PK_HR_WIN; k++) {
        int32_t a = sd_back(h, k) >> shift, b = sd_back(h, (uint16_t)(k + lag)) >> shift;
        num += a * b; da += (uint32_t)(a * a); db += (uint32_t)(b * b);
    }
    uint32_t den = pk_isqrt(da) * pk_isqrt(db);
    if (den == 0) return 0;                             /* a flat signal */
    if (den < 1000000u) return num * 1000 / (int32_t)den;      /* small differences: no rounding of the divisor */
    return num / (int32_t)(den / 1000u);
}

/*
 * A pulse repeats at its beat interval and not at half of it. Slow swings of the signal (breathing, a moving hand, a
 * drifting level) correlate at every short lag, half the interval included: they fail the second test.
 */
static void check_periodic(pk_hr_t *h, uint32_t interval)
{
    uint32_t lag = (interval + 128u) / 256u;
    h->periodic = 0;
    if (lag < 6u || lag > PK_HR_MAXLAG - 2u) return;
    int32_t best = -1000, half = -1000;
    for (uint32_t l = lag - 2u; l <= lag + 2u; l++) { int32_t r = corr_at(h, (uint8_t)l); if (r > best) best = r; }
    if (best < 450) return;
    for (uint32_t l = lag / 2u - 1u; l <= lag / 2u + 1u; l++) { int32_t r = corr_at(h, (uint8_t)l); if (r > half) half = r; }
    h->periodic = (uint8_t)(best - half >= 200);
}

static uint32_t median_interval(const pk_hr_t *h)
{
    uint16_t s[PK_HR_KEEP];
    for (uint8_t i = 0; i < h->n; i++) s[i] = h->iv[i];
    for (uint8_t i = 1; i < h->n; i++) {             /* insertion sort: at most 9 values */
        uint16_t v = s[i]; int8_t j = (int8_t)(i - 1);
        while (j >= 0 && s[j] > v) { s[j + 1] = s[j]; j--; }
        s[j + 1] = v;
    }
    return h->n & 1 ? s[h->n / 2] : (uint32_t)(s[h->n / 2 - 1] + s[h->n / 2]) / 2u;
}

int pk_hr_feed(pk_hr_t *h, int32_t sample)
{
    pk_beat_time_t t;
    int r = pk_beats_feed(&h->beats, sample, &t);
    if (r < 0) { h->have_last = 0; h->sd_n = 0; h->x_n = 0; h->periodic = 0; return 0; }   /* a sensor restart: a new run */
    if (h->x_n == 3) {
        int32_t d = h->x3[0] - sample;
        h->sd[h->sd_pos] = (int16_t)(d > 32767 ? 32767 : d < -32767 ? -32767 : d);
        h->sd_pos = (uint8_t)((h->sd_pos + 1u) % PK_HR_SD);
        if (h->sd_n < PK_HR_SD) h->sd_n++;
        h->x3[0] = h->x3[1]; h->x3[1] = h->x3[2]; h->x3[2] = sample;
    } else {
        h->x3[h->x_n++] = sample;
    }
    if (r == 0) return 0;
    if (h->have_last) {
        uint32_t iv = t - h->last;
        uint32_t k = k_of(h);
        if (iv >= k / 220u && iv <= k / 30u && iv <= 0xFFFFu) {
            h->iv[h->pos] = (uint16_t)iv;
            h->pos = (uint8_t)((h->pos + 1) % PK_HR_KEEP);
            if (h->n < PK_HR_KEEP) h->n++;
        }
    }
    h->last = t;
    h->have_last = 1;
    if (h->n >= PK_HR_MIN_INTERVALS) check_periodic(h, median_interval(h));
    if (h->beats_total < 0xFFFF) h->beats_total++;
    return 1;
}

uint8_t pk_hr_bpm(const pk_hr_t *h)
{
    if (h->n < PK_HR_MIN_INTERVALS || !h->periodic) return 0;
    if (h->beats.level < PK_HR_MIN_LEVEL) return 0;   /* too small to be blood (pk_hr.h) */
    uint32_t med = median_interval(h);
    /* a pulse is regular: two thirds of the intervals lie within a fifth of the median */
    uint8_t near = 0;
    for (uint8_t i = 0; i < h->n; i++) {
        uint32_t d = h->iv[i] > med ? h->iv[i] - med : med - h->iv[i];
        if (d * 5u <= med) near++;
    }
    if (near * 3u < h->n * 2u) return 0;
    uint32_t k = k_of(h);
    uint32_t bpm = (k + med / 2u) / med;
    return (uint8_t)(bpm > 255u ? 255u : bpm);
}
