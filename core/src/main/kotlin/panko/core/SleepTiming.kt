package panko.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The sleep-timing map: when you fall asleep and when you wake, night by night, on one fixed axis from 21:00 to
 * 11:00. Hour-by-hour counts of both, how weekends differ from weekdays, and plain flags for runs worth noticing
 * ("3 nights in a row asleep after 02:00"). Times outside the axis are drawn at its nearest end. Weekend nights are
 * the ones ending on a Saturday or Sunday morning (Friday and Saturday nights). Times are Panko's estimates of sleep
 * and wake, not of when you went to bed.
 */
object SleepTiming {
    /** The axis runs from 21:00 for 14 hours, to 11:00. */
    const val AXIS_START_MIN = 21 * 60
    const val AXIS_HOURS = 14
    const val AXIS_LEN_MIN = AXIS_HOURS * 60
    /** Asleep after this (minute of the day, the small hours) counts as late. */
    const val LATE_AFTER_MIN = 2 * 60
    /** Up before this counts as early. */
    const val EARLY_BEFORE_MIN = 5 * 60
    /** Nights in a row for a flag. */
    const val STREAK_NIGHTS = 3
    /** A weekend shift of this many minutes or more is flagged. */
    const val SHIFT_FLAG_MIN = 60
    /** Nights of each kind needed before weekends and weekdays are compared. */
    const val MIN_SIDE_NIGHTS = 2

    data class Night(val date: LocalDate, val onsetMin: Int, val wakeMin: Int) {
        val weekend: Boolean get() = date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY
    }

    fun night(date: LocalDate, onsetUtc: Long, wakeUtc: Long, zone: ZoneId): Night =
        Night(date, SleepHabits.minuteOfDay(onsetUtc, zone), SleepHabits.minuteOfDay(wakeUtc, zone))

    /** Minutes from 21:00 along the axis, 0..[AXIS_LEN_MIN]; times off the axis go to its nearer end. */
    fun axis(minuteOfDay: Int): Int {
        val m = Math.floorMod(minuteOfDay - AXIS_START_MIN, 1440)
        if (m <= AXIS_LEN_MIN) return m
        // the 10 hours off the axis (11:00–21:00): the first half belongs to its end, the second to its start
        return if (m < AXIS_LEN_MIN + (1440 - AXIS_LEN_MIN) / 2) AXIS_LEN_MIN else 0
    }

    enum class FlagKind { LATE_STREAK, EARLY_STREAK, WEEKEND_SHIFT }

    data class Flag(val kind: FlagKind, val nights: Int, val text: String, /** The run ends with the latest night. */ val ongoing: Boolean)

    data class TimeMap(
        val days: Int,
        /** The nights in the period, oldest first. */
        val nights: List<Night>,
        /** Nights per hour of the axis (index 0 = 21:00–22:00). */
        val asleepByHour: IntArray,
        val wakeByHour: IntArray,
        /** Weekend minus weekday, minutes (positive = later at weekends); null without [MIN_SIDE_NIGHTS] of each. */
        val weekendAsleepShiftMin: Int?,
        val weekendWakeShiftMin: Int?,
        val flags: List<Flag>,
    )

    /** The map for the [days] mornings ending on [today]; null with fewer than 3 nights. */
    fun map(nights: List<Night>, today: LocalDate, days: Int): TimeMap? {
        val inPeriod = nights.filter { it.date > today.minusDays(days.toLong()) && it.date <= today }.sortedBy { it.date }
        if (inPeriod.size < 3) return null
        val asleep = IntArray(AXIS_HOURS); val wake = IntArray(AXIS_HOURS)
        for (n in inPeriod) {
            asleep[(axis(n.onsetMin) / 60).coerceAtMost(AXIS_HOURS - 1)]++
            wake[(axis(n.wakeMin) / 60).coerceAtMost(AXIS_HOURS - 1)]++
        }
        val (we, wd) = inPeriod.partition { it.weekend }
        fun shift(f: (Night) -> Int): Int? {
            if (we.size < MIN_SIDE_NIGHTS || wd.size < MIN_SIDE_NIGHTS) return null
            return (Stats.median(we.map { axis(f(it)).toDouble() })!! - Stats.median(wd.map { axis(f(it)).toDouble() })!!).roundToInt()
        }
        val asleepShift = shift { it.onsetMin }
        val wakeShift = shift { it.wakeMin }
        val flags = mutableListOf<Flag>()
        val late = longestRun(inPeriod, today) { isLate(it) }
        if (late.first >= STREAK_NIGHTS) flags += Flag(FlagKind.LATE_STREAK, late.first,
            "${late.first} nights in a row asleep after ${hm(LATE_AFTER_MIN)}" + if (late.second) ", up to last night" else "", late.second)
        val early = longestRun(inPeriod, today) { axis(it.wakeMin) < axis(EARLY_BEFORE_MIN) }
        if (early.first >= STREAK_NIGHTS) flags += Flag(FlagKind.EARLY_STREAK, early.first,
            "${early.first} mornings in a row up before ${hm(EARLY_BEFORE_MIN)}" + if (early.second) ", up to this morning" else "", early.second)
        val mid = listOfNotNull(asleepShift, wakeShift).takeIf { it.size == 2 }?.average()?.roundToInt()
        if (mid != null && abs(mid) >= SHIFT_FLAG_MIN) flags += Flag(FlagKind.WEEKEND_SHIFT, we.size,
            "Weekend sleep runs ${SleepScorer.formatDuration(abs(mid))} ${if (mid > 0) "later" else "earlier"} than weekdays", true)
        return TimeMap(days, inPeriod, asleep, wake, asleepShift, wakeShift, flags)
    }

    private fun isLate(n: Night): Boolean = axis(n.onsetMin) > axis(LATE_AFTER_MIN)

    /** Nights in a row up to and including last night (dated [today]) asleep after [LATE_AFTER_MIN]; 0 if last night wasn't. */
    fun currentLateStreak(nights: List<Night>, today: LocalDate): Int {
        val byDate = nights.associateBy { it.date }
        var d = today; var n = 0
        while (true) { val x = byDate[d] ?: break; if (!isLate(x)) break; n++; d = d.minusDays(1) }
        return n
    }

    /** The longest run of consecutive dates meeting [test], and whether it ends on [today]. */
    private fun longestRun(sorted: List<Night>, today: LocalDate, test: (Night) -> Boolean): Pair<Int, Boolean> {
        var best = 0; var bestEndsToday = false; var run = 0; var prev: LocalDate? = null
        for (n in sorted) {
            run = if (test(n)) { if (prev != null && run > 0 && n.date == prev.plusDays(1)) run + 1 else 1 } else 0
            prev = n.date
            if (run > 0 && run >= best) { best = run; bestEndsToday = n.date == today }
        }
        return best to bestEndsToday
    }

    private fun hm(min: Int) = "%02d:%02d".format(min / 60, min % 60)
}
