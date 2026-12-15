package panko.core

import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * Sleep bank: sleep debt as a signed balance. Over the last [DAYS] nights, each night adds what you slept beyond your
 * need or takes what you fell short; older nights count less (last night 1.0, two weeks ago 0.35). A surplus banks
 * only up to [CAP_MIN]: sleeping long stores a little, it doesn't store a week. Missing nights count as nothing.
 * Negative = owed, positive = banked. An estimate built on Panko's sleep times, not a measure of anything in you.
 *
 * Banking ahead: before a known short stretch (a trip, an early start), go to bed a little earlier for a few nights.
 * [plan] spreads the gap to [TARGET_MIN] over the nights left, between 15 and 60 minutes a night.
 */
object SleepBank {
    const val DAYS = 14
    const val CAP_MIN = 5 * 60
    const val MIN_NIGHTS = 3
    /** What a bank-ahead plan aims to have banked by the day. */
    const val TARGET_MIN = 2 * 60
    /** The longest a plan looks ahead. */
    const val MAX_PLAN_NIGHTS = 7

    /** [minutes] signed (positive = banked); [history] the balance as it stood on each of the last [DAYS] days, oldest first. */
    data class Balance(val minutes: Int, val nights: Int, val history: List<Pair<LocalDate, Int?>>) {
        val banked: Boolean get() = minutes > 0
    }

    /** The balance on the morning of [today]; null with fewer than [MIN_NIGHTS] nights in the window. */
    fun on(nights: List<NightSummary>, today: LocalDate, needMin: Int): Int? {
        val window = nights.filter { it.date in today.minusDays(DAYS - 1L)..today }.sortedBy { it.date }
        if (window.size < MIN_NIGHTS) return null
        var bal = 0.0
        for (n in window) {
            val age = today.toEpochDay() - n.date.toEpochDay()
            val w = 1.0 - age * 0.05
            bal = (bal + (n.asleepMin - needMin) * w).coerceAtMost(CAP_MIN.toDouble())
        }
        return bal.roundToInt()
    }

    /** Today's balance and the last [DAYS] days of it (null where there weren't enough nights yet). */
    fun balance(nights: List<NightSummary>, today: LocalDate, needMin: Int): Balance? {
        val now = on(nights, today, needMin) ?: return null
        val count = nights.count { it.date in today.minusDays(DAYS - 1L)..today }
        val history = (DAYS - 1 downTo 0).map { d -> val day = today.minusDays(d.toLong()); day to on(nights, day, needMin) }
        return Balance(now, count, history)
    }

    /** A bank-ahead plan: [extraMin] earlier each night for [nights] nights before [until]. */
    data class Plan(val until: LocalDate, val nights: Int, val extraMin: Int, val alreadyBanked: Boolean)

    /**
     * The plan for banking before [until] (the day of the short night), from [today]'s balance. Null once the day has
     * come or when it is more than [MAX_PLAN_NIGHTS] nights away.
     */
    fun plan(balanceMin: Int?, today: LocalDate, until: LocalDate): Plan? {
        val nights = (until.toEpochDay() - today.toEpochDay()).toInt()
        if (nights < 1 || nights > MAX_PLAN_NIGHTS) return null
        val gap = TARGET_MIN - (balanceMin ?: 0)
        if (gap <= 0) return Plan(until, nights, 0, true)
        val per = (gap.toDouble() / nights / 5).roundToInt() * 5
        return Plan(until, nights, per.coerceIn(15, 60), false)
    }

    /** The bedtime window moved earlier by a plan's extra (on top of what it already adds for debt, at most 60 in all). */
    fun shift(w: SleepHabits.BedtimeWindow, plan: Plan?): SleepHabits.BedtimeWindow {
        if (plan == null || plan.extraMin == 0) return w
        val add = (plan.extraMin - w.paybackMin).coerceAtLeast(0)
        if (add == 0) return w
        return w.copy(startMin = Math.floorMod(w.startMin - add, 1440), endMin = Math.floorMod(w.endMin - add, 1440), bankMin = add)
    }
}
