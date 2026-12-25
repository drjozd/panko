package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OffFingerTest {
    private val t0 = 1_796_000_000L - 1_796_000_000L % 300

    /** Chip temperature every 5 minutes: [cold] readings (by index) at 22 °C, the rest at 35 °C. */
    private fun temps(n: Int, cold: IntRange) = (0 until n).associate { i -> (t0 + i * 300L) to if (i in cold) 22_00 else 35_00 }

    @Test fun aWarmRingIsNeverOff() {
        assertEquals(emptyList<LongRange>(), OffFinger.spans(temps(48, IntRange.EMPTY)))
    }

    @Test fun coldReadingsMergeIntoOneStretchWithCoolingAndWarmingMargins() {
        val s = OffFinger.spans(temps(48, 10..20))
        assertEquals(1, s.size)
        assertEquals(t0 + 10 * 300 - OffFinger.COOLING_S, s[0].first)
        assertEquals(t0 + 20 * 300 + OffFinger.WARMING_S, s[0].last)
    }

    @Test fun twoSeparateStretchesStaySeparate() {
        val m = temps(60, 5..8) + temps(60, 40..44).filterValues { it < OffFinger.WORN_MIN_CENTI }
        val s = OffFinger.spans(m)
        assertEquals(2, s.size)
        assertFalse(OffFinger.covers(s, t0 + 25 * 300))
        assertTrue(OffFinger.covers(s, t0 + 6 * 300 + 17))
        assertTrue(OffFinger.covers(s, t0 + 40 * 300 - 60)) // cooling down, before the first cold reading
        assertFalse(OffFinger.covers(s, t0 + 44 * 300 + OffFinger.WARMING_S + 60))
    }

    @Test fun thirtyDegreesCountsAsWorn() {
        assertEquals(emptyList<LongRange>(), OffFinger.spans(mapOf(t0 to 30_00, t0 + 300 to 30_01)))
        assertEquals(1, OffFinger.spans(mapOf(t0 to 29_99)).size)
    }

    @Test fun aColdReadingOnAWalkIsACoolHandNotARingOnATable() {
        // cold from reading 10 to 20; steps up to four minutes before reading 14, then none
        val steps = (0..(14 * 5 - 4)).associate { m -> (t0 + m * 60L) to 40 }
        val s = OffFinger.spans(temps(48, 10..20), steps)
        // readings 10..15 have steps in the ten minutes before them; 16 is the first that counts
        assertEquals(1, s.size)
        assertEquals(t0 + 16 * 300L - OffFinger.COOLING_S, s[0].first)
        assertEquals(t0 + 20 * 300L + OffFinger.WARMING_S, s[0].last)
        assertEquals(emptyList<LongRange>(), OffFinger.spans(temps(12, 4..8), (0..60).associate { m -> (t0 + m * 60L) to 12 }))
    }

    @Test fun offFingerWindowsAreImplausible() {
        // what 1.209 logged on the bedside table, 7 Dec: 157 bpm, no breathing value
        assertTrue(OffFinger.implausibleWindow(157, null))
        assertFalse(OffFinger.implausibleWindow(66, null))
        assertFalse(OffFinger.implausibleWindow(66, 13.2))
        assertFalse("a fast pulse with a breathing rhythm is a real (if unusual) one", OffFinger.implausibleWindow(118, 16.0))
        assertFalse(OffFinger.implausibleWindow(null, null))
    }
}
