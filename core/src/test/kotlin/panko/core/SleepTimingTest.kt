package panko.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepTimingTest {
    // a Friday: its night ended this morning (a weekday night)
    private val today = LocalDate.of(2026, 12, 11)
    private fun n(daysAgo: Int, onset: Int, wake: Int) = SleepTiming.Night(today.minusDays(daysAgo.toLong()), onset, wake)

    @Test fun axisClampsToItsEnds() {
        assertEquals(0, SleepTiming.axis(21 * 60))
        assertEquals(3 * 60, SleepTiming.axis(0))
        assertEquals(14 * 60, SleepTiming.axis(11 * 60))
        assertEquals(14 * 60, SleepTiming.axis(13 * 60))   // a lie-in past 11:00 sits at the end
        assertEquals(0, SleepTiming.axis(19 * 60 + 30))     // an evening nap-like start sits at the start
    }

    @Test fun needsThreeNights() {
        assertNull(SleepTiming.map(listOf(n(0, 23 * 60, 7 * 60), n(1, 23 * 60, 7 * 60)), today, 30))
    }

    @Test fun histogramsCountByHour() {
        val m = SleepTiming.map(listOf(n(0, 23 * 60 + 10, 7 * 60), n(1, 23 * 60 + 50, 7 * 60 + 20), n(2, 30, 8 * 60)), today, 30)!!
        val asleep = IntArray(14).also { it[2] = 2; it[3] = 1 }
        val wake = IntArray(14).also { it[10] = 2; it[11] = 1 }
        assertArrayEquals(asleep, m.asleepByHour)
        assertArrayEquals(wake, m.wakeByHour)
        assertEquals(3, m.nights.size)
        assertTrue(m.flags.isEmpty())
    }

    @Test fun weekendsLaterAreMeasuredAndFlagged() {
        // weekday nights 23:00–07:00, weekend nights 00:30–09:00
        val nights = (0 until 28).map { d ->
            val date = today.minusDays(d.toLong())
            val weekend = date.dayOfWeek.value >= 6
            SleepTiming.Night(date, if (weekend) 30 else 23 * 60, if (weekend) 9 * 60 else 7 * 60)
        }
        val m = SleepTiming.map(nights, today, 30)!!
        assertEquals(90, m.weekendAsleepShiftMin)
        assertEquals(120, m.weekendWakeShiftMin)
        val f = m.flags.single()
        assertEquals(SleepTiming.FlagKind.WEEKEND_SHIFT, f.kind)
        assertEquals("Weekend sleep runs 1h 45m later than weekdays", f.text)
    }

    @Test fun lateStreakIsFlaggedAndCountedForAdvice() {
        val nights = listOf(n(0, 2 * 60 + 30, 9 * 60), n(1, 3 * 60, 9 * 60), n(2, 2 * 60 + 10, 9 * 60), n(3, 23 * 60, 7 * 60), n(4, 23 * 60, 7 * 60))
        val m = SleepTiming.map(nights, today, 30)!!
        val f = m.flags.first { it.kind == SleepTiming.FlagKind.LATE_STREAK }
        assertEquals(3, f.nights)
        assertTrue(f.ongoing)
        assertEquals("3 nights in a row asleep after 02:00, up to last night", f.text)
        assertEquals(3, SleepTiming.currentLateStreak(nights, today))
        // a gap in the dates breaks a run
        assertEquals(1, SleepTiming.currentLateStreak(listOf(n(0, 3 * 60, 9 * 60), n(2, 3 * 60, 9 * 60)), today))
        assertEquals(0, SleepTiming.currentLateStreak(listOf(n(0, 23 * 60, 7 * 60)), today))
    }

    @Test fun earlyWakesInARow() {
        val m = SleepTiming.map(listOf(n(5, 22 * 60, 4 * 60 + 30), n(6, 22 * 60, 4 * 60 + 40), n(7, 22 * 60, 4 * 60), n(8, 22 * 60, 6 * 60)), today, 30)!!
        val f = m.flags.single()
        assertEquals(SleepTiming.FlagKind.EARLY_STREAK, f.kind)
        assertEquals(3, f.nights)
        assertTrue(!f.ongoing)
    }

    @Test fun fromUtc() {
        val zone = ZoneId.of("Europe/Rome")
        val onset = today.minusDays(1).atTime(23, 40).atZone(zone).toEpochSecond()
        val wake = today.atTime(7, 5).atZone(zone).toEpochSecond()
        assertEquals(SleepTiming.Night(today, 23 * 60 + 40, 7 * 60 + 5), SleepTiming.night(today, onset, wake, zone))
    }

    @Test fun adviceRule() {
        val i = DailyAdvice.Input(nowMin = 9 * 60, hasNight = true, lateStreakNights = 3, bedtimeMin = 23 * 60)
        val a = DailyAdvice.all(i).first { it.id == "late_streak" }
        assertEquals("You've fallen asleep after 02:00 3 nights in a row.", a.reason)
        assertTrue(DailyAdvice.all(i.copy(lateStreakNights = 2)).none { it.id == "late_streak" })
    }
}
