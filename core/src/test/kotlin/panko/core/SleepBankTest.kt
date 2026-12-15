package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SleepBankTest {
    private val today = LocalDate.of(2026, 12, 11)
    private fun n(daysAgo: Int, asleep: Int) = NightSummary(today.minusDays(daysAgo.toLong()), 0, 0, asleep, 80, 20, 80, 52, 58)
    private val need = 480

    @Test fun needsThreeNights() {
        assertNull(SleepBank.balance(listOf(n(0, 300), n(1, 300)), today, need))
    }

    @Test fun shortNightsOweAndRecentCountMore() {
        // one hour short last night and 13 nights ago: last night counts fully, the old one 0.35
        val b = SleepBank.balance(listOf(n(0, 420), n(5, 480), n(13, 420)), today, need)!!
        assertEquals(-(60 + 21), b.minutes)
        assertTrue(!b.banked)
        assertEquals(3, b.nights)
    }

    @Test fun surplusBanksUpToTheCap() {
        val long = (0 until 14).map { n(it, 600) }   // two hours over every night
        assertEquals(SleepBank.CAP_MIN, SleepBank.balance(long, today, need)!!.minutes)
        // a capped bank then pays out: a short night after it draws it down
        val then = (1 until 14).map { n(it, 600) } + n(0, 300)
        assertEquals(SleepBank.CAP_MIN - 180, SleepBank.balance(then, today, need)!!.minutes)
    }

    @Test fun nightsOutsideTheWindowDontCount() {
        val b = SleepBank.balance(listOf(n(0, 480), n(1, 480), n(2, 480), n(20, 100)), today, need)!!
        assertEquals(0, b.minutes)
    }

    @Test fun historyHasFourteenDays() {
        val nights = (0 until 28).map { n(it, if (it < 7) 540 else 420) }
        val b = SleepBank.balance(nights, today, need)!!
        assertEquals(14, b.history.size)
        assertEquals(today, b.history.last().first)
        assertEquals(b.minutes, b.history.last().second)
        // the last week of longer nights lifts the balance
        assertTrue(b.history.last().second!! > b.history.first().second!!)
    }

    @Test fun planSpreadsTheGap() {
        // owe an hour, three nights before the day: (120 + 60) / 3 = 60 a night
        val p = SleepBank.plan(-60, today, today.plusDays(3))!!
        assertEquals(3, p.nights); assertEquals(60, p.extraMin)
        // a small gap over many nights still asks for at least 15 minutes
        assertEquals(15, SleepBank.plan(100, today, today.plusDays(7))!!.extraMin)
        // already banked
        assertTrue(SleepBank.plan(150, today, today.plusDays(2))!!.alreadyBanked)
        // too far, or the day has come
        assertNull(SleepBank.plan(0, today, today.plusDays(10)))
        assertNull(SleepBank.plan(0, today, today))
    }

    @Test fun shiftMovesTheWindowEarlier() {
        val w = SleepHabits.BedtimeWindow(22 * 60 + 15, 22 * 60 + 45, 7 * 60, 10, paybackMin = 10)
        val s = SleepBank.shift(w, SleepBank.Plan(today.plusDays(2), 2, 40, false))
        assertEquals(21 * 60 + 45, s.startMin)
        assertEquals(30, s.bankMin)
        assertEquals(w, SleepBank.shift(w, null))
    }
}
