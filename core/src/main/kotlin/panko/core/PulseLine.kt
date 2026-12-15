package panko.core

import kotlin.math.abs

/**
 * Prepares the ring's raw pulse (optical channel 1, about 24 samples a second) for the live line on the measuring card.
 *
 * The raw signal rides on a large, drifting level, and it falls when blood arrives. So the line shows the signal with
 * its slow part removed (a one-second moving average), turned upside down (a beat points up), and scaled to what is
 * on screen. A sensor restart shows as one sample far from the rest: only the samples after the last one are drawn.
 */
object PulseLine {
    /** Samples kept for the line: about six seconds. */
    const val KEEP = 150
    /** A step this large between two samples is a sensor restart or a glitch, not blood (as the firmware's detector). */
    const val GLITCH = 30_000
    private const val WINDOW = 25
    /** Below this swing (raw counts) the line is drawn flat instead of blowing sensor noise up to full height. */
    private const val MIN_SWING = 60f

    /** Heights 0..1 (0.5 = the baseline), one per sample drawn, oldest first. Empty until there is enough to draw. */
    fun heights(raw: IntArray): FloatArray {
        var start = 0
        for (i in 1 until raw.size) if (abs(raw[i].toLong() - raw[i - 1]) > GLITCH) start = i
        val n = raw.size - start
        if (n < 8) return FloatArray(0)
        val v = FloatArray(n)
        var peak = 0f
        for (i in 0 until n) {
            val lo = maxOf(0, i - WINDOW / 2); val hi = minOf(n - 1, i + WINDOW / 2)
            var sum = 0L
            for (k in lo..hi) sum += raw[start + k]
            v[i] = (sum.toFloat() / (hi - lo + 1)) - raw[start + i]
            peak = maxOf(peak, abs(v[i]))
        }
        val scale = maxOf(peak, MIN_SWING) * 2.2f
        return FloatArray(n) { 0.5f + v[it] / scale }
    }
}
