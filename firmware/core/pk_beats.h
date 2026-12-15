/*
 * Beat detection on the ring's raw pulse signal (optical sensor channel 1).
 *
 * The signal falls when blood arrives at the finger, so a beat is the moment the signal falls fastest. The detector
 * takes the first difference of the samples, smooths it over three samples, finds its peaks above an adaptive
 * threshold, and places each beat between samples by fitting a parabola through the peak. Integer maths only: the
 * DA14535 (Cortex-M0) has no floating point and no hardware divide, and samples arrive about 24 times a second.
 *
 * Checked on the host against a tester's recordings of 24 Nov 2026 (tests/test_beats.c).
 */
#ifndef PK_BEATS_H
#define PK_BEATS_H

#include <stdint.h>

/*
 * A beat's time in 1/256 of a sample. Sample 0 is the first sample fed after a reset (or after a sample the detector
 * rejected as a restart). The count wraps after 2^24 samples (about 8 days at 24 Hz): compare times by difference.
 */
typedef uint32_t pk_beat_time_t;

typedef struct {
    int32_t prev;            /* last sample */
    int32_t d[3];            /* last three differences, oldest first (prev - sample: positive = falling) */
    int32_t s[3];            /* last three smoothed differences */
    uint32_t n;              /* samples since reset */
    int32_t level;           /* typical smoothed-difference peak of a beat (adaptive) */
    int32_t warm_max;        /* largest peak seen while warming up */
    uint32_t last_beat;      /* time of the last beat, 1/256 sample */
    uint32_t last_peak_n;    /* sample of the last peak above threshold, for the decay */
    uint8_t have_beat;
} pk_beats_t;

/* Sample rate assumptions, in samples (about 24 a second): refractory period 330 ms, warm-up 1 s. */
#define PK_BEATS_REFRACTORY 8
#define PK_BEATS_WARMUP 24
/* Samples without a beat (about 2 s) before the threshold starts to fall. */
#define PK_BEATS_QUIET 48
/* A jump this large between two samples is a sensor restart or a glitch, not blood. */
#define PK_BEATS_GLITCH 30000
/* The sensor's restart sample sits near zero while the real signal is far from it. */
#define PK_BEATS_RESTART_ABS 1000
/* |difference| <= GLITCH keeps every smoothed value within 4 x GLITCH; the parabola multiplies a difference of two
 * of them by 128. That must fit in an int32. */
typedef char pk_beats_glitch_fits[(PK_BEATS_GLITCH * 4LL * 2 * 128 < 2147483647LL) ? 1 : -1];

void pk_beats_reset(pk_beats_t *b);

/*
 * Feeds one sample. Returns 1 when a beat was found, with its time in *beat (1/256 sample since the last reset);
 * the beat lies about two and a half samples in the past. Returns -1 when the sample was a restart or a glitch (the detector
 * resets itself; the caller should treat the next beat as the first of a new run), 0 otherwise.
 */
int pk_beats_feed(pk_beats_t *b, int32_t sample, pk_beat_time_t *beat);

#endif
