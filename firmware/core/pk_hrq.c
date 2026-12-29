#include <string.h>
#include "pk_hrq.h"

void pk_hrq_reset(pk_hrq_t *q) { memset(q, 0, sizeof *q); }

void pk_hrq_second(pk_hrq_t *q, uint8_t bpm)
{
    if (q->secs < 0xFFFF) q->secs++;
    if (bpm < PK_HRQ_LO) return;
    uint16_t i = (uint16_t)((bpm - PK_HRQ_LO) / 2u);
    if (i >= PK_HRQ_BINS) return;
    if (q->votes[i] == 255) {                           /* a reading minutes long: halve, so the newer seconds weigh more */
        uint16_t sum = 0;
        for (uint8_t k = 0; k < PK_HRQ_BINS; k++) { q->votes[k] >>= 1; sum = (uint16_t)(sum + q->votes[k]); }
        q->valued = sum;
    }
    q->valued++;
    q->votes[i]++;
}

void pk_hrq_motion(pk_hrq_t *q, uint32_t d)
{
    /* capped so that sixty times the sum fits 32 bits (pk_hrq_moved) */
    uint32_t m = q->motion + d;
    q->motion = m > 0x3FFFFFFu || m < q->motion ? 0x3FFFFFFu : m;
}

void pk_hrq_step(pk_hrq_t *q, uint32_t gap)
{
    /* 0.3-1 s: 60-200 steps a minute. A longer gap is a pause, not the rhythm. */
    if (gap < 15u || gap > 50u || q->gaps == 255) return;
    q->gap_sum = (uint16_t)(q->gap_sum + gap);
    q->gaps++;
}

uint8_t pk_hrq_cadence(const pk_hrq_t *q)
{
    if (q->gaps < PK_HRQ_MIN_STEPS || !q->gap_sum) return 0;
    uint32_t c = (3000u * q->gaps + q->gap_sum / 2u) / q->gap_sum;     /* 50 samples a second x 60 s */
    return (uint8_t)(c > 255u ? 255u : c);
}

int pk_hrq_moved(const pk_hrq_t *q)
{
    if (q->gaps >= PK_HRQ_MIN_STEPS) return 1;
    uint32_t secs = q->secs ? q->secs : 1u;
    return q->motion * 60u > PK_HRQ_STILL_PER_MIN * secs;
}

uint8_t pk_hrq_verdict(const pk_hrq_t *q, uint8_t *grade)
{
    uint16_t win = 0, best = 0;
    uint8_t at = 0;
    for (uint8_t i = 0; i < PK_HRQ_BINS; i++) {
        win = (uint16_t)(win + q->votes[i]);
        if (i >= PK_HRQ_SPAN) win = (uint16_t)(win - q->votes[i - PK_HRQ_SPAN]);
        if (win > best) { best = win; at = i; }
    }
    *grade = PK_HRQ_NONE;
    if (best < PK_HRQ_MIN_VOTES || best * 3u < q->valued * 2u) return 0;
    /* the stretch's mean: a bin holds LO + 2i and LO + 2i + 1, so its centre is LO + 2i + 1/2 */
    uint32_t sum = 0;
    uint8_t from = (uint8_t)(at >= PK_HRQ_SPAN - 1 ? at - (PK_HRQ_SPAN - 1) : 0);
    for (uint8_t i = from; i <= at; i++) sum += q->votes[i] * (2u * (PK_HRQ_LO + 2u * i) + 1u);
    uint32_t bpm = (sum + best) / (2u * best);
    uint32_t cad = pk_hrq_cadence(q);
    if (cad) {
        for (uint32_t m = 1; m <= 4; m++) {             /* half the step rate (one arm swing), 1, 1.5 and 2 times */
            uint32_t t2 = cad * m, b2 = bpm * 2u;
            uint32_t d = b2 > t2 ? b2 - t2 : t2 - b2;
            if (d * 100u <= PK_HRQ_RHYTHM_PCT * t2) { *grade = PK_HRQ_RHYTHM; return (uint8_t)bpm; }
        }
    }
    *grade = pk_hrq_moved(q) ? PK_HRQ_MOVING : PK_HRQ_STILL;
    return (uint8_t)bpm;
}

uint8_t pk_hrq_result(const pk_hrq_t *q, uint8_t *grade)
{
    uint8_t bpm = pk_hrq_verdict(q, grade);
    return *grade == PK_HRQ_RHYTHM ? 0 : bpm;
}
