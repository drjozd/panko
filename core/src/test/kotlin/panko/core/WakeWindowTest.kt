package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.core.WakeWindow.Input
import panko.core.WakeWindow.Reason
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

class WakeWindowTest {
    private val start = 1_800_000_000L / 60 * 60      // window opens (minute-aligned)
    private val deadline = start + 30 * 60
    private fun min(m: Int) = start + m * 60L

    /** A quiet night: a second or two of movement a minute for the two hours before the window. */
    private val quietNight = (-120 until 0).associate { min(it) to (it % 3).let { r -> if (r == 0) 1 else 0 } }
    private val steadyHr = (-120 until 0 step 10).associate { min(it) to 54 }

    @Test fun neverBeforeTheWindow() {
        val d = WakeWindow.decide(Input(start, deadline, start - 60, motion = quietNight + (min(-1) to 50)))
        assertFalse(d.ring)
    }

    @Test fun alwaysAtTheDeadline() {
        val d = WakeWindow.decide(Input(start, deadline, deadline, motion = quietNight))
        assertTrue(d.ring); assertEquals(Reason.DEADLINE, d.reason)
    }

    @Test fun stillInTheWindowWaits() {
        val d = WakeWindow.decide(Input(start, deadline, min(12), motion = quietNight + (0..12).associate { min(it) to 1 }, heartRate = steadyHr + (min(5) to 55)))
        assertFalse(d.ring)
    }

    @Test fun aMovementBurstRings() {
        val d = WakeWindow.decide(Input(start, deadline, min(12) + 30, motion = quietNight + mapOf(min(11) to 1, min(12) to 14)))
        assertTrue(d.ring); assertEquals(Reason.MOVEMENT, d.reason)
    }

    @Test fun restlessMinutesInARowRing() {
        val d = WakeWindow.decide(Input(start, deadline, min(12) + 30, motion = quietNight + mapOf(min(10) to 5, min(11) to 4, min(12) to 5)))
        assertTrue(d.ring); assertEquals(Reason.MOVEMENT, d.reason)
    }

    @Test fun aRestlessSleeperNeedsMoreThanUsual() {
        val restless = (-120 until 0).associate { min(it) to 5 }   // settled at 5 s a minute
        // 10 s is a burst for a quiet sleeper but not for this one (needs 19)
        assertFalse(WakeWindow.decide(Input(start, deadline, min(12) + 30, motion = restless + mapOf(min(12) to 10))).ring)
        assertTrue(WakeWindow.decide(Input(start, deadline, min(12) + 30, motion = restless + mapOf(min(12) to 25))).ring)
    }

    @Test fun movementBeforeTheWindowDoesntCount() {
        val d = WakeWindow.decide(Input(start, deadline, start + 30, motion = quietNight + mapOf(min(-1) to 40)))
        assertFalse(d.ring)
    }

    @Test fun heartRateRiseRings() {
        val d = WakeWindow.decide(Input(start, deadline, min(20), motion = quietNight, heartRate = steadyHr + (min(18) to 64)))
        assertTrue(d.ring); assertEquals(Reason.HEART_RATE, d.reason)
        // a stale reading doesn't
        assertFalse(WakeWindow.decide(Input(start, deadline, min(29), motion = quietNight, heartRate = steadyHr + (min(5) to 64))).ring)
        // nor a small rise
        assertFalse(WakeWindow.decide(Input(start, deadline, min(20), motion = quietNight, heartRate = steadyHr + (min(18) to 58))).ring)
    }

    @Test fun lightSleepNeedsAStir() {
        assertFalse(WakeWindow.decide(Input(start, deadline, min(15), motion = quietNight, stageNow = SleepStager.LIGHT)).ring)
        val d = WakeWindow.decide(Input(start, deadline, min(15), motion = quietNight + (min(15) to 2), stageNow = SleepStager.REM))
        assertTrue(d.ring); assertEquals(Reason.LIGHT_SLEEP, d.reason)
        assertFalse(WakeWindow.decide(Input(start, deadline, min(15), motion = quietNight + (min(15) to 2), stageNow = SleepStager.DEEP)).ring)
    }

    @Test fun nextDeadlineFollowsTheDays() {
        val zone = ZoneId.of("Australia/Sydney")
        val weekdays = (0..4).sumOf { 1 shl it }
        // Friday 11 Dec 2026, 22:00
        val fri = ZonedDateTime.of(2026, 12, 11, 22, 0, 0, 0, zone)
        val next = WakeWindow.nextDeadline(fri, 7 * 60, weekdays)!!
        assertEquals(DayOfWeek.MONDAY, next.dayOfWeek); assertEquals(7, next.hour)
        // before 07:00 on a weekday: today
        val early = ZonedDateTime.of(2026, 12, 10, 5, 0, 0, 0, zone)
        assertEquals(10, WakeWindow.nextDeadline(early, 7 * 60, weekdays)!!.dayOfMonth)
        assertEquals(12, WakeWindow.nextDeadline(fri, 7 * 60, WakeWindow.dayBit(DayOfWeek.SATURDAY))!!.dayOfMonth)
        assertNull(WakeWindow.nextDeadline(fri, 7 * 60, 0))
    }

    @Test fun nextDeadlineKeepsTheWallClockOverDst() {
        val zone = ZoneId.of("Australia/Sydney")
        // clocks go forward 02:00 → 03:00 on Sunday 4 Oct 2026
        val sat = ZonedDateTime.of(2026, 10, 3, 22, 0, 0, 0, zone)
        val next = WakeWindow.nextDeadline(sat, 7 * 60, WakeWindow.dayBit(DayOfWeek.SUNDAY))!!
        assertEquals(4, next.dayOfMonth); assertEquals(7, next.hour); assertEquals(0, next.minute)
        // and back 03:00 → 02:00 on Sunday 5 Apr 2026
        val sat2 = ZonedDateTime.of(2026, 4, 4, 22, 0, 0, 0, zone)
        val next2 = WakeWindow.nextDeadline(sat2, 6 * 60 + 30, WakeWindow.dayBit(DayOfWeek.SUNDAY))!!
        assertEquals(5, next2.dayOfMonth); assertEquals(6, next2.hour); assertEquals(30, next2.minute)
    }

    @Test fun aHandledAlarmDoesNotRingAgainThatMorning() {
        val zone = ZoneId.of("Australia/Sydney")
        val everyDay = 0x7f
        // today's 07:00 alarm, dismissed at 06:50 (inside the window, before the deadline)
        val today7 = ZonedDateTime.of(2026, 12, 10, 7, 0, 0, 0, zone)
        val dismissedAt = today7.minusMinutes(10)
        // without the handled deadline it would find today's 07:00 again
        assertEquals(today7, WakeWindow.nextDeadline(dismissedAt, 7 * 60, everyDay))
        val next = WakeWindow.nextDeadline(dismissedAt, 7 * 60, everyDay, today7.toEpochSecond())!!
        assertEquals(11, next.dayOfMonth); assertEquals(7, next.hour)
        // snoozed past the deadline then dismissed: tomorrow too
        assertEquals(11, WakeWindow.nextDeadline(today7.plusMinutes(20), 7 * 60, everyDay, today7.toEpochSecond())!!.dayOfMonth)
        // an old handled deadline doesn't matter
        assertEquals(today7, WakeWindow.nextDeadline(dismissedAt, 7 * 60, everyDay, today7.minusDays(1).toEpochSecond()))
        assertEquals(today7, WakeWindow.nextDeadline(dismissedAt, 7 * 60, everyDay, 0))
    }
}
