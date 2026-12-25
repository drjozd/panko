package panko.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import panko.app.ui.Format
import panko.app.ui.components.heartChartTime
import panko.app.ui.components.mergeSlivers
import panko.app.ui.components.nearestReading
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

    /** Exploring the heart chart by touch: the finger's place is a time of day, and the nearest reading answers it. */
    @Test fun aTouchOnTheHeartChartFindsTheNearestReading() {
        val day = 1_000_000L
        // a 30 px gutter and a 750 px chart: the plot is 720 px for 24 hours, so 30 px an hour
        assertEquals(day + 12 * 3600L, heartChartTime(day, 390f, 30f, 750f))
        assertEquals(day, heartChartTime(day, 5f, 30f, 750f))               // in the gutter: the start of the day
        assertEquals(day + 86_399L, heartChartTime(day, 900f, 30f, 750f))   // dragged off the right edge: the end
        val minutes = listOf(day + 3600L to 58, day + 7200L to 61, day + 50_000L to 84)
        val spots = listOf(day + 30_000L to 72)
        assertEquals(day + 7200L to 61, nearestReading(minutes, spots, day + 9000L))
        assertEquals(day + 30_000L to 72, nearestReading(minutes, spots, day + 31_000L))  // spot checks count too
        assertEquals(day + 50_000L to 84, nearestReading(minutes, spots, day + 86_000L))
        assertEquals(null, nearestReading(emptyList(), emptyList(), day))
    }
}
