package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** The few numbers about one scored night that the longer-term views need. */
data class NightSummary(
    val date: LocalDate,
    val onsetUtc: Long,
    val wakeUtc: Long,
    val asleepMin: Int,
    val deepMin: Int,
    val awakeMin: Int,
    val score: Int,
    /** Lowest sustained heart rate while asleep, see [restingHeartRate]. */
    val restingHr: Int?,
    val averageHr: Int?,
    /** Heart-rate variability (RMSSD, ms) and breaths a minute from the night's rest windows; null without them. */
    val hrvMs: Int? = null,
    val breaths: Double? = null,
    /** The night heart-rate dip, percent ([NightDip]); filled only where it's compared (discoveries). */
    val dipPct: Double? = null,
) {
    companion object {
        fun of(n: SleepScorer.Night, heartRate: Map<Long, Int>, vitals: NightVitals.Night? = null): NightSummary =
            NightSummary(n.date, n.onsetUtc, n.wakeUtc, n.asleepMin, n.deepMin, n.awakeMin, n.score,
                restingHeartRate(heartRate.filterKeys { it in n.onsetUtc until n.wakeUtc }), n.averageHr, vitals?.hrvMs, vitals?.breaths)

        /**
         * Resting heart rate = the lowest running median of three consecutive readings during sleep, so a single
         * bad reading (too low or too high) can't set it. With fewer than three readings, the lowest one. Null with none.
         */
        fun restingHeartRate(sleepHr: Map<Long, Int>): Int? {
            val v = sleepHr.entries.sortedBy { it.key }.map { it.value }.filter { it in 30..220 }
            if (v.isEmpty()) return null
            if (v.size < 3) return v.min()
            return (0..v.size - 3).minOf { listOf(v[it], v[it + 1], v[it + 2]).sorted()[1] }
        }
    }
}

/**
 * Patterns across nights: how regular your timing is, how much sleep you owe, and when to go to bed.
 * All of it is built from nights Panko scored; nights with no data are simply absent (never counted as zero sleep).
 */
object SleepHabits {
    const val DEFAULT_NEED_MIN = 8 * 60

    /**
     * Sleep debt over the last 7 nights before and including [today]: each night's shortfall against [needMin], weighted
     * so recent nights count more (1.0 for last night down to 0.4 a week ago). Surplus nights pay back half their surplus.
     * Never negative. Null with fewer than 3 nights in the week.
     */
    fun debtMin(nights: List<NightSummary>, today: LocalDate, needMin: Int = DEFAULT_NEED_MIN): Int? = debt(nights, today, needMin)?.minutes

    /** Sleep debt and how many of the week's 7 nights it is based on (missing nights count as nothing, not as zero sleep). */
    data class Debt(val minutes: Int, val nights: Int)

    fun debt(nights: List<NightSummary>, today: LocalDate, needMin: Int = DEFAULT_NEED_MIN): Debt? {
        val week = nights.filter { it.date in today.minusDays(6)..today }
        if (week.size < 3) return null
        var debt = 0.0
        for (n in week.sortedBy { it.date }) {
            val age = today.toEpochDay() - n.date.toEpochDay()
            val w = 1.0 - age * 0.1
            val diff = needMin - n.asleepMin
            debt = if (diff > 0) debt + diff * w else (debt + diff * w * 0.5).coerceAtLeast(0.0)
        }
        return Debt(debt.roundToInt(), week.size)
    }

    /** Spread of a set of clock times (minutes of day), robust across midnight. Circular SD in minutes. */
    fun spreadMin(minutesOfDay: List<Int>): Double? {
        if (minutesOfDay.size < 2) return null
        return Stats.sd(minutesOfDay.map { Stats.minuteFromNoon(it).toDouble() })
    }

    data class Regularity(val score: Int, val bedSpreadMin: Int, val wakeSpreadMin: Int, val nights: Int)

    /**
     * Regularity over the last 14 nights: 100 when you fall asleep and wake within the same few minutes every day,
     * 0 when either time wanders by 90+ minutes (standard deviation). Needs 5 nights.
     */
    fun regularity(nights: List<NightSummary>, today: LocalDate, zone: ZoneId): Regularity? {
        val recent = nights.filter { it.date in today.minusDays(13)..today }
        if (recent.size < 5) return null
        val bed = spreadMin(recent.map { minuteOfDay(it.onsetUtc, zone) }) ?: return null
        val wake = spreadMin(recent.map { minuteOfDay(it.wakeUtc, zone) }) ?: return null
        val worst = maxOf(bed, wake)
        val score = (100 - (worst - 15).coerceAtLeast(0.0) / 75 * 100).coerceIn(0.0, 100.0).roundToInt()
        return Regularity(score, bed.roundToInt(), wake.roundToInt(), recent.size)
    }

    /** A suggested bedtime window: [startMin, endMin] as minutes of day (end may be past midnight, i.e. wraps). */
    data class BedtimeWindow(val startMin: Int, val endMin: Int, val typicalWakeMin: Int, val nights: Int,
                             /** Allowed to fall asleep, and extra toward sleep debt: shown so the sum can be checked. */
                             val settleMin: Int = 15, val paybackMin: Int = 0,
                             /** Extra earlier for banking sleep ahead of a short night ([SleepBank.plan]). */
                             val bankMin: Int = 0)

    /**
     * Bedtime from the time you usually wake: median wake time of the last 14 nights minus your sleep need, minus
     * [settleMin] to fall asleep, minus a little extra (up to 45 min) when you owe sleep. A 30-minute window around it.
     */
    fun bedtimeWindow(nights: List<NightSummary>, today: LocalDate, zone: ZoneId, needMin: Int = DEFAULT_NEED_MIN,
                      settleMin: Int = 15): BedtimeWindow? {
        val recent = nights.filter { it.date in today.minusDays(13)..today }
        if (recent.size < 3) return null
        val wakeFromNoon = Stats.median(recent.map { Stats.minuteFromNoon(minuteOfDay(it.wakeUtc, zone)).toDouble() })!!
        // whole five minutes: the estimate isn't more precise than that, and 22:03 reads like false precision
        val wake = roundTo5(Stats.minuteOfDayFromNoon(wakeFromNoon.roundToInt()))
        val extra = ((debtMin(nights, today, needMin) ?: 0) / 4).coerceAtMost(45)
        val target = roundTo5(Math.floorMod(wake - needMin - settleMin - extra, 24 * 60))
        return BedtimeWindow(Math.floorMod(target - 15, 1440), Math.floorMod(target + 15, 1440), wake, recent.size, settleMin, extra)
    }

    enum class Lean(val label: String) { EARLY("Leans early"), MIDDLE("In between"), LATE("Leans late") }

    /**
     * Your body clock from the middle of your sleep. [freeDays] true = taken from weekend mornings only, which show
     * the clock best because no alarm sets them.
     */
    data class BodyClock(val lean: Lean, val midpointMin: Int, val nights: Int, val freeDays: Boolean)

    const val BODY_CLOCK_MIN_NIGHTS = 14
    /** Sleep midpoints before 03:15 lean early, after 04:45 late. */
    const val EARLY_BEFORE_MIN = 3 * 60 + 15
    const val LATE_AFTER_MIN = 4 * 60 + 45

    /**
     * Median sleep midpoint over the last 60 nights: weekend mornings when there are at least 4 of them, otherwise
     * every night. Needs [BODY_CLOCK_MIN_NIGHTS] nights.
     */
    fun bodyClock(nights: List<NightSummary>, today: LocalDate, zone: ZoneId): BodyClock? {
        val recent = nights.filter { it.date in today.minusDays(59)..today }
        if (recent.size < BODY_CLOCK_MIN_NIGHTS) return null
        val free = recent.filter { it.date.dayOfWeek == java.time.DayOfWeek.SATURDAY || it.date.dayOfWeek == java.time.DayOfWeek.SUNDAY }
        val use = if (free.size >= 4) free else recent
        val mid = Stats.median(use.map { Stats.minuteFromNoon(minuteOfDay((it.onsetUtc + it.wakeUtc) / 2, zone)).toDouble() })!!
        val midpoint = roundTo5(Stats.minuteOfDayFromNoon(mid.roundToInt()))
        // compare on the noon-based scale so 23:50 counts as earlier than 00:10
        val fromNoon = Stats.minuteFromNoon(midpoint)
        val lean = when {
            fromNoon < Stats.minuteFromNoon(EARLY_BEFORE_MIN) -> Lean.EARLY
            fromNoon > Stats.minuteFromNoon(LATE_AFTER_MIN) -> Lean.LATE
            else -> Lean.MIDDLE
        }
        return BodyClock(lean, midpoint, use.size, use === free)
    }

    private fun roundTo5(m: Int) = Math.floorMod(((m + 2) / 5) * 5, 1440)

    fun minuteOfDay(utc: Long, zone: ZoneId): Int {
        val t = Instant.ofEpochSecond(utc).atZone(zone).toLocalTime()
        return t.hour * 60 + t.minute
    }

    /** Distance between two clock times in minutes, the short way round (0..720). */
    fun clockDistance(a: Int, b: Int): Int { val d = abs(a - b) % 1440; return minOf(d, 1440 - d) }
}
