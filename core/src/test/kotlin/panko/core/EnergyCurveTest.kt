package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EnergyCurveTest {
    private val zone = ZoneId.of("Europe/Rome")
    private val day = LocalDate.of(2026, 12, 10)
    private fun at(h: Int, m: Int = 0) = day.atTime(h, m).atZone(zone).toEpochSecond()
    private fun clock(utc: Long) = Instant.ofEpochSecond(utc).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }

    @Test fun aUsualDayPeaksInTheMorningDipsAfterLunchAndWindsDownInTheEvening() {
        val p = EnergyCurve.predict(at(7), 3 * 60 + 30, zone)
        assertTrue("peak ${clock(p.peakUtc)}", clock(p.peakUtc) in 9 * 60..11 * 60)
        assertTrue("dip ${clock(p.dipUtc)}", clock(p.dipUtc) in 13 * 60..15 * 60 + 30)
        assertTrue("wind-down ${clock(p.windDownUtc)}", clock(p.windDownUtc) in 20 * 60..22 * 60 + 30)
        assertEquals(EnergyCurve.SPAN_H * 4 + 1, p.points.size)
        assertTrue(p.points.all { it.level in 0..100 })
        // groggy at first, then well up by the peak
        assertTrue(p.points.first().level + 20 < p.levelAt(p.peakUtc)!!)
        assertTrue(p.levelAt(p.dipUtc)!! < p.levelAt(p.peakUtc)!!)
    }

    @Test fun aLaterBodyClockMovesEverythingLater() {
        val early = EnergyCurve.predict(at(7), 3 * 60, zone)
        val late = EnergyCurve.predict(at(7), 5 * 60, zone)
        assertTrue(late.dipUtc > early.dipUtc)
        assertTrue(late.windDownUtc > early.windDownUtc)
    }

    @Test fun sleepDebtLowersTheCurve() {
        val rested = EnergyCurve.predict(at(7), 3 * 60 + 30, zone, debtMin = 0)
        val owed = EnergyCurve.predict(at(7), 3 * 60 + 30, zone, debtMin = 300)
        assertTrue(owed.levelAt(owed.peakUtc)!! < rested.levelAt(rested.peakUtc)!! - 15)
        // the same times: debt lowers, it doesn't shift
        assertEquals(rested.dipUtc, owed.dipUtc)
    }

    private val base = DayTension.Baseline(calmBelow = 60.0, tenseAbove = 80.0, samples = 500)

    @Test fun aQuietDayDrainsSlowly() {
        val hr = (0 until 8 * 60).associate { at(8) + it * 60L to 70 }
        val g = EnergyCurve.gauge(at(8), at(16), 80, 62, hr, emptyMap(), base, at(16))
        // 48 blocks of the awake drain only
        assertEquals(80 - (48 * EnergyCurve.AWAKE_DRAIN).toInt(), g.level)
        assertEquals(49, g.series.size)
        assertTrue(g.events.isEmpty())
    }

    @Test fun activityAndTensionDrainCalmAndNapsCharge() {
        val hr = HashMap<Long, Int>(); val steps = HashMap<Long, Int>()
        // 08:00–09:00 a brisk walk: 100 steps a minute, heart rate 120
        for (m in 0 until 60) { hr[at(8) + m * 60L] = 120; steps[at(8) + m * 60L] = 100 }
        // 10:00–11:00 sitting tense
        for (m in 0 until 60) hr[at(10) + m * 60L] = 90
        // 12:00–13:00 calm rest
        for (m in 0 until 60) hr[at(12) + m * 60L] = 56
        // a nap 14:00–14:40
        val nap = at(14)..at(14, 40)
        val g = EnergyCurve.gauge(at(8), at(15), 70, 55, hr, steps, base, at(15), listOf(nap))
        val kinds = g.events.map { it.kind }
        assertEquals(listOf(EnergyCurve.Kind.ACTIVITY, EnergyCurve.Kind.TENSE, EnergyCurve.Kind.CALM, EnergyCurve.Kind.NAP), kinds)
        assertTrue(g.events[0].delta < -10)
        assertTrue(g.events[1].delta < 0)
        assertTrue(g.events[2].delta > 0)
        assertTrue(g.events[3].delta > 0)
        assertTrue(g.charged > 0 && g.drained > 0)
        assertEquals((70 + g.charged - g.drained).toDouble(), g.level.toDouble(), 1.5)
    }

    @Test fun theLevelStaysWithinZeroAndHundred() {
        val hr = (0 until 16 * 60).associate { at(6) + it * 60L to 170 }
        val steps = hr.mapValues { 150 }
        assertEquals(0, EnergyCurve.gauge(at(6), at(22), 50, 50, hr, steps, base, at(22)).level)
        val calm = (0 until 16 * 60).associate { at(6) + it * 60L to 50 }
        assertEquals(100, EnergyCurve.gauge(at(6), at(22), 90, 50, calm, emptyMap(), base, at(22)).level)
    }
}
