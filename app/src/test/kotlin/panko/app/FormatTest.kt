package panko.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import panko.app.ui.Format
import panko.app.ui.components.mergeSlivers
import panko.core.SleepScorer.AWAKE
import panko.core.SleepScorer.DEEP
import panko.core.SleepScorer.LIGHT
import java.time.LocalDate
import java.time.ZoneId

class FormatTest {
    private val zone = ZoneId.of("Australia/Sydney")

    /** A duration shown beside a rounded time range must match the range a reader can subtract in their head. */
    @Test fun durationsAgreeWithRoundedTimes() {
        val onset = LocalDate.of(2026, 10, 26).atTime(23, 3, 20).atZone(zone).toEpochSecond()
        val wake = LocalDate.of(2026, 10, 27).atTime(6, 41, 50).atZone(zone).toEpochSecond()
        assertEquals("23:05–06:40", Format.approxRange(onset, wake, zone))
        assertEquals("7h 35m", Format.duration(Format.approxSpanMin(onset, wake)))
    }

    @Test fun compactLabels() {
        assertEquals("8k", Format.stepsShort(8000))
        assertEquals("12.5k", Format.stepsShort(12_500))
        assertEquals("950", Format.stepsShort(950))
    }

    @Test fun shortSleepRunsJoinTheirNeighbourWhenDrawn() {
        val s = intArrayOf(LIGHT, LIGHT, LIGHT, DEEP, LIGHT, LIGHT, LIGHT, AWAKE, LIGHT, LIGHT, LIGHT, LIGHT)
        // the one-minute deep sliver becomes light; the one-minute wake stays, it's real news
        assertArrayEquals(intArrayOf(LIGHT, LIGHT, LIGHT, LIGHT, LIGHT, LIGHT, LIGHT, AWAKE, LIGHT, LIGHT, LIGHT, LIGHT), mergeSlivers(s))
    }
}
