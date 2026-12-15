package panko.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NightDipTest {
    private val today = LocalDate.of(2026, 12, 11)

    /** Readings every ten minutes from 23:00 (t = 0) for 8 hours. */
    private fun sleep(vararg low: Pair<Int, Int>): Map<Long, Int> {
        val m = (0 until 48).associate { it * 600L to 60 }.toMutableMap()
        for ((i, v) in low) m[i * 600L] = v
        return m
    }

    @Test fun theLowestThirtyMinutesNotOneReading() {
        // one reading of 40 alone is a blip; three in a row of 50 are the low
        val hr = sleep(5 to 40, 20 to 50, 21 to 50, 22 to 50)
        assertEquals(50.0, NightDip.lowest30(hr)!!, 0.01)
        assertNull(NightDip.lowest30(mapOf(0L to 50)))
    }

    @Test fun dipIsTheShareBelowStillDaytime() {
        val n = NightDip.night(today, List(60) { 70 }, sleep(20 to 56, 21 to 56, 22 to 56))!!
        assertEquals(70, n.dayStillHr)
        assertEquals(56, n.sleepLowHr)
        assertEquals(20.0, n.dipPct, 0.01)
        assertFalse(n.flat)
        // too few still daytime minutes: nothing said
        assertNull(NightDip.night(today, List(5) { 70 }, sleep()))
    }

    @Test fun threeFlatNightsInAWeekAreFlagged() {
        fun n(back: Long, dip: Double) = NightDip.Night(today.minusDays(back), 70, 60, dip)
        val ok = NightDip.trend(today, listOf(n(0, 15.0), n(1, 8.0), n(2, 9.0), n(3, 14.0), n(10, 5.0)))
        assertFalse(ok.flagged)
        assertEquals(2, ok.flatRecent)
        val flat = NightDip.trend(today, listOf(n(0, 7.0), n(1, 8.0), n(2, 9.0), n(3, 14.0)))
        assertTrue(flat.flagged)
        assertEquals(today, flat.last!!.date)
    }

    @Test fun discoveriesCompareTheDip() {
        val tags = HashMap<LocalDate, Set<String>>()
        val nights = (1..20).map { i ->
            val d = today.minusDays(i.toLong())
            val late = i % 2 == 0
            if (late) tags[d.minusDays(1)] = setOf("Late meal")
            NightSummary(d, 0, 0, 420, 80, 20, 80, 52, 58, dipPct = if (late) 7.0 + i % 3 else 15.0 + i % 3)
        }
        val f = Discoveries.find(tags, nights).first { it.metric == Discoveries.Metric.NIGHT_DIP }
        assertEquals("Late meal", f.tag)
        assertFalse(f.better)
        assertTrue(f.summary.contains("smaller"))
    }
}
