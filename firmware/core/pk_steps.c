#include "pk_steps.h"

uint32_t pk_isqrt(uint32_t v)
{
    uint32_t r = 0, bit = 1u << 30;
    while (bit > v) bit >>= 2;
    while (bit) {
        if (v >= r + bit) { v -= r + bit; r = (r >> 1) + bit; }
        else r >>= 1;
        bit >>= 2;
    }
    return r;
}

void pk_steps_reset(pk_steps_t *s)
{
    s->base = 0; s->lp_pos = 0; s->armed = 0; s->candidates = 0; s->counting = 0; s->since = 0; s->started = 0;
    for (int i = 0; i < 4; i++) s->lp[i] = 0;
}

#define MIN_GAP (PK_STEPS_FS * 3 / 10)      /* 0.3 s */
#define RHYTHM_GAP (PK_STEPS_FS * 14 / 10)  /* 1.4 s */
#define MAX_GAP (PK_STEPS_FS * 2)           /* 2 s */

uint8_t pk_steps_feed(pk_steps_t *s, int16_t x, int16_t y, int16_t z, uint8_t shift)
{
    int32_t ax = x >> shift, ay = y >> shift, az = z >> shift;
    int32_t m = (int32_t)pk_isqrt((uint32_t)(ax * ax + ay * ay + az * az));
    if (!s->started) { s->base = m * 64; s->started = 1; }
    s->base += m - s->base / 64;                     /* baseline over about 1.3 s */
    int32_t hp = m - s->base / 64;
    if (hp > 2000) hp = 2000;
    if (hp < -2000) hp = -2000;
    s->lp[s->lp_pos] = (int16_t)hp;
    s->lp_pos = (uint8_t)((s->lp_pos + 1) & 3);
    int32_t v = (s->lp[0] + s->lp[1] + s->lp[2] + s->lp[3]) / 4;
    if (s->since < 0xFFFF) s->since++;

    uint8_t out = 0;
    if (s->since > MAX_GAP) { s->candidates = 0; s->counting = 0; }     /* the walk stopped */
    if (v < -PK_STEPS_THRESH / 2) s->armed = 1;
    if (s->armed && v > PK_STEPS_THRESH && s->since >= MIN_GAP) {
        s->armed = 0;
        if (s->counting) {
            out = 1;
        } else if (s->candidates == 0 || s->since <= RHYTHM_GAP) {
            if (++s->candidates >= PK_STEPS_RUN) { out = s->candidates; s->candidates = 0; s->counting = 1; }
        } else {
            s->candidates = 1;                       /* too slow for a rhythm: start again from this one */
        }
        s->since = 0;
    }
    return out;
}
