package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSleepTest {
    // a day starting at local midnight = UTC 0, so minute of day = (utc / 60) % 1440
    private val day = 10 * 86_400L
    private fun at(h: Int, m: Int = 0) = day + h * 3600L + m * 60L
    private fun mod(t: Long) = ((t / 60) % 1440).toInt()

    private fun input(now: Long, steps: Map<Long, Int> = emptyMap(), hr: Map<Long, Int> = emptyMap(), level: Double? = 62.0,
                      worn: Boolean = true, wornSince: Long = at(18), from: Long = at(18), motion: Map<Long, Int> = emptyMap()) =
        LiveSleep.Input(now, mod(now), 22 * 60 + 30, 7 * 60, worn, wornSince, from, steps, motion, hr, level)

    /** Steps every minute from [a] to [b] (exclusive). */
    private fun walk(a: Long, b: Long, n: Int = 20) = (a until b step 60).associateWith { n }

    @Test fun fallsAsleepAfterFifteenStillMinutesWithALowHeartRate() {
        val steps = walk(at(22, 30), at(23, 0))
        val hr = mapOf(at(23, 5) to 58, at(23, 12) to 57)
        // 14 minutes still: not yet
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 14), steps, hr)).event)
        val s = LiveSleep.step(LiveSleep.State(), input(at(23, 15), steps, hr))
        assertEquals(LiveSleep.Event.FELL_ASLEEP, s.event)
        assertTrue(s.state.asleep)
        assertEquals(at(23, 0), s.state.onsetUtc)
        // heart rate above the evening's still level: reading in bed, not asleep
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 40), steps, mapOf(at(23, 10) to 75, at(23, 20) to 74))).event)
    }

    @Test fun withoutHeartRateItWaitsLonger() {
        val steps = walk(at(22, 30), at(23, 0))
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 20), steps)).event)
        assertEquals(LiveSleep.Event.FELL_ASLEEP, LiveSleep.step(LiveSleep.State(), input(at(23, 30), steps)).event)
        // an unknown evening level is the same
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 20), steps, mapOf(at(23, 10) to 50), level = null)).event)
    }

    @Test fun neverOutsideTheWindowOrOffTheFinger() {
        // a still afternoon
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(15, 0), from = at(13))).event)
        // 21:00 is inside the 90 minutes before 22:30 (with the lead-up's stricter rules)
        assertEquals(LiveSleep.Event.FELL_ASLEEP, LiveSleep.step(LiveSleep.State(), input(at(21, 30), walk(at(20, 0), at(21, 0)),
            hr = mapOf(at(21, 20) to 58))).event)
        // the ring on the bedside table: still, but not worn
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 59), worn = false)).event)
        // put back on 10 minutes ago: stillness counts only from then
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 59), wornSince = at(23, 49))).event)
        // the watch began 10 minutes ago: nothing known before
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 59), from = at(23, 49))).event)
    }

    @Test fun theLeadUpBeforeTheWindowNeedsMore() {
        val sofa = walk(at(20, 0), at(21, 0))
        // 20 minutes still on the sofa with the heart rate at the evening level: fine inside the window, not before it
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(21, 20), sofa, mapOf(at(21, 10) to 62))).event)
        // 30 still minutes, but the heart rate only at the evening level (62) or just under: not asleep
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(21, 30), sofa, mapOf(at(21, 20) to 62))).event)
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(21, 30), sofa, mapOf(at(21, 20) to 60))).event)
        // no heart rate at all: not before the window, however long it's still
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(22, 0), sofa)).event)
        // no evening level: same
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(22, 0), sofa, mapOf(at(21, 50) to 50), level = null)).event)
        // 3 bpm below, but only 25 still minutes: not yet
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(21, 25), sofa, mapOf(at(21, 20) to 59))).event)
        // 3 bpm below and 30 still minutes: asleep
        val s = LiveSleep.step(LiveSleep.State(), input(at(21, 30), sofa, mapOf(at(21, 20) to 59)))
        assertEquals(LiveSleep.Event.FELL_ASLEEP, s.event); assertEquals(at(21, 0), s.state.onsetUtc)
        // inside the window the usual rules: 15 still minutes, heart rate at the level
        assertEquals(LiveSleep.Event.FELL_ASLEEP, LiveSleep.step(LiveSleep.State(),
            input(at(22, 45), walk(at(22, 0), at(22, 30)), mapOf(at(22, 40) to 63))).event)
    }

    @Test fun overnightMotionBreaksStillness() {
        val motion = mapOf(at(23, 10) to 12, at(23, 11) to 2)
        assertNull(LiveSleep.step(LiveSleep.State(), input(at(23, 20), walk(at(22, 0), at(22, 30)), motion = motion,
            hr = mapOf(at(23, 15) to 55))).event)
        // a twitch under the threshold doesn't
        assertEquals(LiveSleep.Event.FELL_ASLEEP, LiveSleep.step(LiveSleep.State(), input(at(23, 20), walk(at(22, 0), at(22, 30)),
            motion = mapOf(at(23, 10) to 3), hr = mapOf(at(23, 15) to 55))).event)
    }

    @Test fun wakesOnSustainedMovementInTheMorning() {
        val asleep = LiveSleep.State(true, at(23, 0), at(23, 15))
        val next = day + 86_400L
        fun nat(h: Int, m: Int = 0) = next + h * 3600L + m * 60L
        // a bathroom trip at 03:00: 30 steps
        assertNull(LiveSleep.step(asleep, input(nat(3, 5), walk(nat(3, 0), nat(3, 3), 10))).event)
        // in the morning, 40 steps in 10 minutes
        val w = LiveSleep.step(asleep, input(nat(7, 10), walk(nat(7, 5), nat(7, 9), 12)))
        assertEquals(LiveSleep.Event.WOKE, w.event)
        assertFalse(w.state.asleep)
        assertEquals(nat(7, 10), w.state.lastWokeUtc)
        // the last hour of the night counts as morning: 06:30
        assertEquals(LiveSleep.Event.WOKE, LiveSleep.step(asleep, input(nat(6, 30), walk(nat(6, 22), nat(6, 27), 10))).event)
        // a real night-time get-up: 200 steps over 20 minutes
        assertEquals(LiveSleep.Event.WOKE, LiveSleep.step(asleep, input(nat(3, 20), walk(nat(3, 0), nat(3, 20), 10))).event)
        // not straight after falling asleep
        val just = LiveSleep.State(true, at(23, 50), at(23, 55))
        assertNull(LiveSleep.step(just, input(nat(0, 5) , walk(nat(0, 0), nat(0, 5), 50))).event)
    }

    @Test fun offTheFingerNoEventsButTheNightExpiresInTheMorning() {
        val asleep = LiveSleep.State(true, at(23, 0), at(23, 15))
        val next = day + 86_400L
        val tooSoon = LiveSleep.step(asleep, input(next + 8 * 3600, walk(next + 8 * 3600 - 300, next + 8 * 3600), worn = false, wornSince = next + 8 * 3600 - 600))
        assertNull(tooSoon.event); assertTrue(tooSoon.state.asleep)
        val gone = LiveSleep.step(asleep, input(next + 8 * 3600, worn = false, wornSince = next + 8 * 3600 - 25 * 60))
        assertEquals(LiveSleep.Event.EXPIRED, gone.event); assertFalse(gone.state.asleep)
        // off at 03:00: just waits
        assertNull(LiveSleep.step(asleep, input(next + 3 * 3600, worn = false, wornSince = next + 2 * 3600)).event)
        // over 16 hours asleep
        assertEquals(LiveSleep.Event.EXPIRED, LiveSleep.step(asleep, input(at(23, 0) + 17 * 3600)).event)
    }

    @Test fun debouncedAfterAWake() {
        val woke = LiveSleep.State(false, at(22, 0), at(23, 0), at(23, 0))
        // still since the wake, but within 20 minutes of it
        assertNull(LiveSleep.step(woke, input(at(23, 16), hr = mapOf(at(23, 10) to 55))).event)
        assertEquals(LiveSleep.Event.FELL_ASLEEP, LiveSleep.step(woke, input(at(23, 20), hr = mapOf(at(23, 10) to 55))).event)
    }

    @Test fun theAlarmIsAWakeOnce() {
        val asleep = LiveSleep.State(true, at(23, 0), at(23, 15))
        val w = LiveSleep.alarmDismissed(asleep, at(30))
        assertEquals(LiveSleep.Event.WOKE, w.event)
        assertNull(LiveSleep.alarmDismissed(w.state, at(30, 5)).event)
        assertEquals(LiveSleep.Event.WOKE, LiveSleep.alarmDismissed(LiveSleep.State(), at(30)).event)
    }

    @Test fun stillLevelIgnoresMinutesNearSteps() {
        val hr = (0 until 10).associate { at(19, it * 6) to 60 + it } + mapOf(at(20, 30) to 110)
        val steps = mapOf(at(20, 27) to 30)
        assertEquals(64.5, LiveSleep.stillLevel(hr, steps, at(18), at(22))!!, 0.01)
        assertNull(LiveSleep.stillLevel(hr.filterKeys { it < at(19, 20) }, steps, at(18), at(22)))
    }

    @Test fun windowWrapsMidnight() {
        assertTrue(LiveSleep.inWindow(23 * 60, 22 * 60, 7 * 60))
        assertTrue(LiveSleep.inWindow(3 * 60, 22 * 60, 7 * 60))
        assertTrue(LiveSleep.inWindow(21 * 60, 22 * 60, 7 * 60))
        assertFalse(LiveSleep.inWindow(8 * 60, 22 * 60, 7 * 60))
        assertFalse(LiveSleep.inWindow(19 * 60, 22 * 60, 7 * 60))
        assertTrue(LiveSleep.isMorning(6 * 60 + 15, 22 * 60, 7 * 60))
        assertFalse(LiveSleep.isMorning(3 * 60, 22 * 60, 7 * 60))
        assertEquals(LiveSleep.State(true, 5, 6, 7), LiveSleep.State.decode(LiveSleep.State(true, 5, 6, 7).encode()))
        assertEquals(LiveSleep.State(), LiveSleep.State.decode("junk"))
    }

    @Test fun ringWearChangesOnlyOnceItHolds() {
        var s = RingWear.State()
        s = RingWear.step(s, true, 0).also { assertNull(it.second) }.first
        assertEquals(true, s.worn)
        // unknown: nothing
        assertEquals(s, RingWear.step(s, null, 60).first)
        // off for one look, then back: nothing
        s = RingWear.step(s, false, 100).first
        s = RingWear.step(s, true, 200).first
        assertNull(s.pending)
        s = RingWear.step(s, false, 300).first
        assertNull(RingWear.step(s, false, 500).second)
        val off = RingWear.step(s, false, 600)
        assertEquals(RingWear.Event.RING_OFF, off.second)
        assertEquals(300L, off.first.changedUtc)
        assertEquals(off.first, RingWear.State.decode(off.first.encode()))
    }
}
