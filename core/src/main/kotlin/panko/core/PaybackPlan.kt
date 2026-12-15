package panko.core

import java.time.LocalDate

/**
 * Paying back sleep owed: how many nights it takes to bring the sleep bank ([SleepBank]) back to even if you go to bed
 * a little earlier and keep your usual wake time.
 *
 * The next [NIGHTS] nights are simulated through the bank's own arithmetic: each night you sleep your need plus an
 * extra of up to [MAX_EXTRA_MIN] minutes (whatever is still owed, rounded up to five minutes), and old nights age
 * out of the two-week window as they would. Extra sleep comes from an earlier bedtime only; the wake time stays
 * where it usually is. Worked out again every morning from the nights that actually happened, so a missed evening
 * just moves the plan. An estimate on Panko's sleep times, not a prescription.
 */
object PaybackPlan {
    const val NIGHTS = 7
    /** The most a plan asks earlier on any one night. */
    const val MAX_EXTRA_MIN = 60
    /** A plan starts once at least this much is owed. */
    const val START_OWED_MIN = 30
    /** The sleep bank card reads "Even" from here up: that is cleared. */
    const val EVEN_MIN = -10

    /** One planned night (dated the morning it ends, like every night in Panko) and the balance it would leave. */
    data class Night(val date: LocalDate, val extraMin: Int, val balanceAfter: Int)

    data class Plan(
        /** Owed this morning (positive minutes). */
        val owedMin: Int,
        val nights: List<Night>,
        /** Nights until the bank reads even; null when [NIGHTS] aren't enough. */
        val clearInNights: Int?,
        /** Minutes earlier than your need alone tonight. */
        val tonightExtraMin: Int,
        /** Tonight's target bedtime (minute of the day), when your usual wake time is known. */
        val bedtimeMin: Int?,
    )

    /**
     * The plan from this morning's ([today]) balance; null when less than [START_OWED_MIN] is owed or the bank has
     * too few nights. [wakeMin] = your usual wake time (minute of the day), [settleMin] the time allowed to fall asleep.
     */
    fun plan(nights: List<NightSummary>, today: LocalDate, needMin: Int, wakeMin: Int?, settleMin: Int = 15): Plan? {
        val now = SleepBank.on(nights, today, needMin) ?: return null
        if (now > -START_OWED_MIN) return null
        val sim = nights.filter { it.date > today.minusDays(SleepBank.DAYS.toLong()) && it.date <= today }.toMutableList()
        var bal = now
        var clear: Int? = null
        val out = ArrayList<Night>(NIGHTS)
        for (k in 1..NIGHTS) {
            val date = today.plusDays(k.toLong())
            val extra = if (bal >= EVEN_MIN) 0 else roundUp5(-bal).coerceAtMost(MAX_EXTRA_MIN)
            sim += NightSummary(date, 0, 0, needMin + extra, 0, 0, 0, null, null)
            bal = SleepBank.on(sim, date, needMin) ?: bal
            out += Night(date, extra, bal)
            if (clear == null && bal >= EVEN_MIN) clear = k
        }
        val tonight = out.first().extraMin
        val bed = wakeMin?.let { roundTo5(Math.floorMod(it - needMin - settleMin - tonight, 1440)) }
        return Plan(-now, out, clear, tonight, bed)
    }

    /**
     * The bedtime window with tonight's payback in place of the window's own allowance for debt
     * ([SleepHabits.BedtimeWindow.paybackMin]), so the window and the plan name the same bedtime.
     */
    fun shift(w: SleepHabits.BedtimeWindow, plan: Plan?): SleepHabits.BedtimeWindow {
        if (plan == null) return w
        val delta = plan.tonightExtraMin - w.paybackMin
        if (delta == 0) return w
        return w.copy(startMin = Math.floorMod(w.startMin - delta, 1440), endMin = Math.floorMod(w.endMin - delta, 1440), paybackMin = plan.tonightExtraMin)
    }

    private fun roundUp5(min: Int): Int = (min + 4) / 5 * 5
    private fun roundTo5(min: Int): Int = Math.floorMod(Math.round(min / 5.0).toInt() * 5, 1440)
}
