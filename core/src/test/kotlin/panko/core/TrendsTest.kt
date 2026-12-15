package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class TrendsTest {
    private val end = LocalDate.of(2026, 12, 11)

    private fun days(from: LocalDate, count: Int, f: (Int) -> Trends.Day): Map<LocalDate, Trends.Day> =
        (0 until count).associate { from.plusDays(it.toLong()) to f(it) }

    @Test fun bucketsGrowWithThePeriod() {
        assertEquals(1, Trends.bucketDays(30))
        assertEquals(3, Trends.bucketDays(90))
        assertEquals(7, Trends.bucketDays(365))
    }

    @Test fun seriesAndPreviousPeriod() {
        // 60 days: the older 30 sleep 420 min, the newer 30 sleep 450
        val start = end.minusDays(59)
        val map = days(start, 60) { i -> Trends.Day(start.plusDays(i.toLong()), asleepMin = if (i < 30) 420 else 450) }
        val s = Trends.series(map, end, 30, Trends.Metric.SLEEP_MIN)
        assertEquals(30, s.points.size)
        assertEquals(30, s.previous.size)
        assertEquals(450.0, s.mean!!, 1e-9)
        assertEquals(420.0, s.previousMean!!, 1e-9)
        assertEquals(30.0, s.change!!, 1e-9)
        assertEquals(30, s.days)
    }

    @Test fun gapsStayGapsAndBucketsAverage() {
        val start = end.minusDays(89)
        // a value every other day only, rising
        val map = days(start, 90) { i -> Trends.Day(start.plusDays(i.toLong()), restingHr = if (i % 2 == 0) 50 + i / 10 else null) }
        val s = Trends.series(map, end, 90, Trends.Metric.RESTING_HR)
        assertEquals(30, s.points.size)
        assertTrue(s.points.all { it != null })
        assertTrue(s.previous.all { it == null })
        assertNull(s.previousMean)
        assertNull(s.change)
        // the year view is weekly
        assertEquals(53, Trends.series(map, end, 365, Trends.Metric.RESTING_HR).points.size)
    }

    @Test fun zeroStepsIsNotMeasured() {
        assertNull(Trends.Metric.STEPS.of(Trends.Day(end, steps = 0)))
        assertEquals(4000.0, Trends.Metric.STEPS.of(Trends.Day(end, steps = 4000))!!, 0.0)
    }

    @Test fun biggestChangesRankBySizeAgainstSpread() {
        val prev = (0 until 20).map { Trends.Day(end, sleepScore = 70 + it % 5, restingHr = 55 + it % 2, steps = 8000 + (it % 7) * 500) }
        // score +4 on a spread of ~1.4 (large), resting HR -1 (under its minimum), steps +600 (under its minimum)
        val cur = (0 until 20).map { Trends.Day(end, sleepScore = 74 + it % 5, restingHr = 54 + it % 2, steps = 8600 + (it % 7) * 500) }
        val ch = Trends.biggestChanges(cur, prev)
        assertEquals(listOf(Trends.Metric.SLEEP_SCORE), ch.map { it.metric })
        assertTrue(ch[0].better!!)
        assertEquals("Sleep score up 4 points", Trends.describe(ch[0]))
    }

    @Test fun orderAndLimit() {
        val prev = (0 until 20).map { Trends.Day(end, sleepScore = 70 + it % 5, asleepMin = 400 + (it % 5) * 20, restingHr = 55 + it % 3, hrvMs = 40 + it % 5) }
        val cur = (0 until 20).map { Trends.Day(end, sleepScore = 80 + it % 5, asleepMin = 420 + (it % 5) * 20, restingHr = 52 + it % 3, hrvMs = 36 + it % 5) }
        val ch = Trends.biggestChanges(cur, prev)
        assertEquals(3, ch.size)
        assertTrue(ch.zipWithNext().all { (a, b) -> a.size >= b.size })
        assertEquals(Trends.Metric.SLEEP_SCORE, ch[0].metric)
        val hrv = Trends.biggestChanges(cur, prev, 10).first { it.metric == Trends.Metric.HRV }
        assertFalse(hrv.better!!)
        val rhr = Trends.biggestChanges(cur, prev, 10).first { it.metric == Trends.Metric.RESTING_HR }
        assertTrue(rhr.better!!)
    }

    @Test fun monthSummary() {
        val nov = YearMonth.of(2026, 11)
        val start = LocalDate.of(2026, 10, 1)
        val map = days(start, 61) { i ->
            val d = start.plusDays(i.toLong())
            Trends.Day(d, sleepScore = if (d.monthValue == 11) 82 + i % 3 else 72 + i % 3, asleepMin = 430 + i % 4)
        }
        val tag = Discoveries.Finding("alcohol", Discoveries.Metric.SCORE, 70.0, 80.0, 5, 20, -3.2)
        val weak = Discoveries.Finding("alcohol", Discoveries.Metric.ASLEEP, 400.0, 430.0, 5, 20, -2.1)
        val s = Trends.monthSummary(map, nov, listOf(weak, tag))!!
        assertEquals(30, s.days)
        assertEquals(Trends.Metric.SLEEP_SCORE, s.changes.first().metric)
        assertEquals(listOf(tag), s.tags)
        // too few days in the month
        assertNull(Trends.monthSummary(map, YearMonth.of(2026, 8), emptyList()))
    }
}
