package panko.core

import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PulseLineTest {
    /** A 72 bpm pulse of 1,500 counts on a level of -95,000 that drifts 4,000 counts over the window. */
    private fun pulse(n: Int) = IntArray(n) { i -> (-95_000 + 4_000.0 * i / n - 750 * sin(2 * PI * 1.2 * i / 24.2)).toInt() }

    @Test fun nothingUntilThereIsEnough() {
        assertEquals(0, PulseLine.heights(IntArray(0)).size)
        assertEquals(0, PulseLine.heights(pulse(7)).size)
        assertEquals(8, PulseLine.heights(pulse(8)).size)
    }

    @Test fun beatsFillTheHeightAndTheDriftIsGone() {
        val h = PulseLine.heights(pulse(PulseLine.KEEP))
        assertEquals(PulseLine.KEEP, h.size)
        assertTrue("inside the card", h.all { it in 0f..1f })
        assertTrue("uses the height: ${h.min()}..${h.max()}", h.max() > 0.85f && h.min() < 0.15f)
        // no trend left: the first and last second sit around the same baseline
        val first = h.take(24).average(); val last = h.takeLast(24).average()
        assertTrue("first $first, last $last", kotlin.math.abs(first - last) < 0.12)
        // about seven beats in six seconds: count upward crossings of the baseline
        val beats = (1 until h.size).count { h[it - 1] < 0.5f && h[it] >= 0.5f }
        assertTrue("beats $beats", beats in 6..8)
    }

    @Test fun aRestartDropsWhatCameBefore() {
        val raw = pulse(100)
        raw[60] = -240                      // the sensor's restart sample
        val h = PulseLine.heights(raw)
        assertEquals("only the samples after the restart", 39, h.size)
        assertTrue(h.all { it in 0f..1f })
    }

    @Test fun sensorNoiseStaysFlat() {
        val h = PulseLine.heights(IntArray(100) { 20 + (it * 7) % 11 })   // the dark channel: a few counts of noise
        assertTrue("${h.min()}..${h.max()}", h.all { it in 0.4f..0.6f })
    }
}
