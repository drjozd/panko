package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PaybackPlanTest {
    private val today = LocalDate.of(2026, 12, 11)
    private fun n(daysAgo: Int, asleep: Int) = NightSummary(today.minusDays(daysAgo.toLong()), 0, 0, asleep, 80, 20, 80, 52, 58)
    private val need = 480

    @Test fun noPlanWhenLittleOwed() {
        assertNull(PaybackPlan.plan((0 until 7).map { n(it, 480) }, today, need, 7 * 60))
        assertNull(PaybackPlan.plan(listOf(n(0, 300), n(1, 300)), today, need, 7 * 60)) // too few nights for a bank
    }

    @Test fun oneShortNightClearsInOneNight() {
        // 40 minutes short last night, otherwise even: one night 40 minutes earlier clears it (old nights age a little too)
        val p = PaybackPlan.plan((1 until 7).map { n(it, 480) } + n(0, 440), today, need, 7 * 60)!!
        assertEquals(40, p.owedMin)
        assertEquals(40, p.tonightExtraMin)
        assertEquals(1, p.clearInNights)
        assertEquals(7, p.nights.size)
        assertEquals(today.plusDays(1), p.nights.first().date)
        // nothing more asked once it's clear
        assertTrue(p.nights.drop(1).all { it.extraMin == 0 })
        // 07:00 wake − 8 h − 15 min to fall asleep − 40 min = 22:05
        assertEquals(22 * 60 + 5, p.bedtimeMin)
    }

    @Test fun bigDebtIsCappedAndTakesSeveralNights() {
        val p = PaybackPlan.plan((0 until 7).map { n(it, 400) }, today, need, 6 * 60 + 30)!!
        assertTrue(p.owedMin > 300)
        assertTrue(p.nights.all { it.extraMin <= PaybackPlan.MAX_EXTRA_MIN })
        assertEquals(60, p.tonightExtraMin)
        val clear = p.clearInNights
        assertNotNull(clear)
        assertTrue(clear!! in 2..7)
        // the balance only gets better night by night while paying back
        val bal = p.nights.map { it.balanceAfter }
        assertTrue(bal.zipWithNext().all { (a, b) -> b >= a })
        assertTrue(p.nights[clear - 1].balanceAfter >= PaybackPlan.EVEN_MIN)
    }

    @Test fun hugeDebtMayNotClearInAWeek() {
        val p = PaybackPlan.plan((0 until 14).map { n(it, 240) }, today, need, 7 * 60)!!
        assertNull(p.clearInNights)
        assertTrue(p.nights.all { it.extraMin == 60 })
    }

    @Test fun noWakeTimeNoBedtime() {
        assertNull(PaybackPlan.plan((0 until 7).map { n(it, 400) }, today, need, null)!!.bedtimeMin)
    }

    @Test fun shiftReplacesTheWindowsDebtAllowance() {
        val w = SleepHabits.BedtimeWindow(22 * 60 + 5, 22 * 60 + 35, 7 * 60, 7, 15, paybackMin = 20)
        val p = PaybackPlan.Plan(90, emptyList(), 2, 50, null)
        val s = PaybackPlan.shift(w, p)
        assertEquals(50, s.paybackMin)
        assertEquals(21 * 60 + 35, s.startMin)
        assertEquals(22 * 60 + 5, s.endMin)
        assertEquals(w, PaybackPlan.shift(w, null))
    }
}
