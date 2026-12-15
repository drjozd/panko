#include "pk_beats.h"

void pk_beats_reset(pk_beats_t *b)
{
    b->prev = 0;
    b->d[0] = b->d[1] = b->d[2] = 0;
    b->s[0] = b->s[1] = b->s[2] = 0;
    b->n = 0;
    b->level = 0;
    b->warm_max = 0;
    b->last_beat = 0;
    b->last_peak_n = 0;
    b->have_beat = 0;
}

static int32_t abs32(int32_t v) { return v < 0 ? -v : v; }

int pk_beats_feed(pk_beats_t *b, int32_t x, pk_beat_time_t *beat)
{
    if (abs32(x) < PK_BEATS_RESTART_ABS || (b->n > 0 && abs32(x - b->prev) > PK_BEATS_GLITCH)) {
        pk_beats_reset(b);
        b->prev = x;
        return -1;
    }
    if (b->n == 0) { b->prev = x; b->n = 1; return 0; }

    b->d[0] = b->d[1]; b->d[1] = b->d[2]; b->d[2] = b->prev - x;
    b->prev = x;
    b->n++;
    if (b->n < 4) return 0;
    /* smoothed difference centred on d[1], times 4 */
    b->s[0] = b->s[1]; b->s[1] = b->s[2]; b->s[2] = b->d[0] + 2 * b->d[1] + b->d[2];
    if (b->n < 6) return 0;

    int32_t s0 = b->s[0], s1 = b->s[1], s2 = b->s[2];
    if (b->n <= PK_BEATS_WARMUP) {
        if (s1 > b->warm_max) b->warm_max = s1;
        if (b->n == PK_BEATS_WARMUP) b->level = b->warm_max;
        return 0;
    }
    /* s1 belongs to sample n - 3 (d[1] is the step into sample n - 2, smoothed one later) */
    uint32_t k = b->n - 3;

    /* No beat for 2 s: let the threshold fall so a weaker pulse (a cold finger, a squeeze) is picked up again. */
    if (k - b->last_peak_n > PK_BEATS_QUIET && b->level > 0) {
        b->level -= b->level >> 3;
        b->last_peak_n = k;
    }

    if (!(s1 > s0 && s1 >= s2)) return 0;
    if (s1 * 5 < b->level * 2) return 0;               /* below 40 % of a typical beat */

    /* parabola through (−1, s0), (0, s1), (1, s2): vertex offset = (s0 − s2) / (2 (s0 − 2 s1 + s2)), in 1/256 */
    int32_t den = s0 - 2 * s1 + s2;                    /* negative at a peak */
    int32_t off = 0;
    if (den != 0) {
        int32_t num = (s0 - s2) * 128;
        off = num / den;                                /* software divide, once per beat */
        if (off > 128) off = 128;
        if (off < -128) off = -128;
    }
    /* the smoothed difference at k sits halfway between samples k−1 and k */
    uint32_t t = (k << 8) - 128 + (uint32_t)off;

    if (b->have_beat && t - b->last_beat < (PK_BEATS_REFRACTORY << 8)) return 0;
    b->last_peak_n = k;
    b->level = b->level - (b->level >> 3) + (s1 >> 3);  /* follow the pulse's strength slowly */
    b->last_beat = t;
    b->have_beat = 1;
    *beat = t;
    return 1;
}
