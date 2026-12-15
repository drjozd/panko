package panko.core

import java.time.LocalDate
import java.time.YearMonth
import kotlin.math.abs

/**
 * Long-range trends: one value per day for each measure, folded into a line over 30, 90 or 365 days with the period
 * before it behind it, and a month-in-short card naming the biggest changes against the month before.
 *
 * The app reads each day once ([Day]) and keeps it; everything here is arithmetic over those days.
 */
object Trends {
    enum class Metric(val label: String, val unit: String, val higherIsBetter: Boolean?,
                      /** A change smaller than this isn't worth naming, whatever the spread says. */
                      val minChange: Double) {
        SLEEP_SCORE("Sleep score", "", true, 3.0),
        SLEEP_MIN("Time asleep", "min", true, 15.0),
        RESTING_HR("Resting heart rate", "bpm", false, 1.5),
        HRV("Heart-rate variability", "ms", true, 3.0),
        STEPS("Steps", "", true, 800.0),
        TEMPERATURE("Night temperature", "°C", null, 0.15),
        ;

        fun of(d: Day): Double? = when (this) {
            SLEEP_SCORE -> d.sleepScore?.toDouble()
            SLEEP_MIN -> d.asleepMin?.toDouble()
            RESTING_HR -> d.restingHr?.toDouble()
            HRV -> d.hrvMs?.toDouble()
            STEPS -> d.steps?.takeIf { it > 0 }?.toDouble()
            TEMPERATURE -> d.nightTempC
        }
    }

    /** What one day contributes: the night ending that morning and that day's steps. Null = not measured. */
    data class Day(val date: LocalDate, val sleepScore: Int? = null, val asleepMin: Int? = null, val restingHr: Int? = null,
                   val hrvMs: Int? = null, val steps: Int? = null, val nightTempC: Double? = null,
                   /** The night's sleep and wake (UTC seconds), for the sleep-timing map ([SleepTiming]). */
                   val onsetUtc: Long? = null, val wakeUtc: Long? = null)

    /** Points per line: daily for a month, every 3 days for 90, weekly for a year. */
    fun bucketDays(period: Int): Int = when { period <= 31 -> 1; period <= 92 -> 3; else -> 7 }

    /**
     * One measure over [period] days ending on [end]: [points] oldest first (bucket means, null where nothing was
     * measured), [previous] the same for the period just before, aligned point for point, and both means.
     */
    data class Series(val metric: Metric, val period: Int, val points: List<Double?>, val previous: List<Double?>,
                      val mean: Double?, val previousMean: Double?, val days: Int, val previousDays: Int) {
        val change: Double? get() = if (mean != null && previousMean != null) mean - previousMean else null
    }

    fun series(byDate: Map<LocalDate, Day>, end: LocalDate, period: Int, metric: Metric): Series {
        val bucket = bucketDays(period)
        fun line(last: LocalDate): Pair<List<Double?>, List<Double>> {
            val first = last.minusDays(period - 1L)
            val values = (0 until period).map { i -> byDate[first.plusDays(i.toLong())]?.let(metric::of) }
            // buckets end on the last day, so the newest point is always a whole bucket
            val pts = values.reversed().chunked(bucket).map { ch -> ch.filterNotNull().takeIf { it.isNotEmpty() }?.average() }.reversed()
            return pts to values.filterNotNull()
        }
        val (now, nowVals) = line(end)
        val (prev, prevVals) = line(end.minusDays(period.toLong()))
        return Series(metric, period, now, prev, nowVals.takeIf { it.isNotEmpty() }?.average(), prevVals.takeIf { it.isNotEmpty() }?.average(),
            nowVals.size, prevVals.size)
    }

    /** A change worth naming: how far the mean moved, against how much the measure usually swings day to day. */
    data class Change(val metric: Metric, val mean: Double, val previousMean: Double, val size: Double) {
        val delta: Double get() = mean - previousMean
        /** Null where neither direction is better (temperature). */
        val better: Boolean? get() = metric.higherIsBetter?.let { (delta > 0) == it }
    }

    /** Each needs this many days on both sides to be compared. */
    const val MIN_DAYS = 5

    /**
     * The [n] biggest changes between [current] and [previous] (lists of days), largest first. Size = the change in
     * means over the spread of the daily values (pooled SD); changes under [Metric.minChange] are left out.
     */
    fun biggestChanges(current: List<Day>, previous: List<Day>, n: Int = 3): List<Change> =
        Metric.values().mapNotNull { m ->
            val a = current.mapNotNull(m::of); val b = previous.mapNotNull(m::of)
            if (a.size < MIN_DAYS || b.size < MIN_DAYS) return@mapNotNull null
            val delta = a.average() - b.average()
            if (abs(delta) < m.minChange) return@mapNotNull null
            val sd = Stats.sd(a + b.map { it + delta })?.takeIf { it > 1e-9 } ?: return@mapNotNull null
            Change(m, a.average(), b.average(), abs(delta) / sd)
        }.sortedByDescending { it.size }.take(n)

    /** A month in short: its biggest changes against the month before, and tags that went with different nights. */
    data class MonthSummary(val month: YearMonth, val days: Int, val changes: List<Change>, val tags: List<Discoveries.Finding>)

    /**
     * The summary of [month] from [byDate] (needs [MIN_DAYS] measured days in it). [findings] are Discoveries over
     * that month's tags and nights; the strongest per tag is kept, at most three.
     */
    fun monthSummary(byDate: Map<LocalDate, Day>, month: YearMonth, findings: List<Discoveries.Finding>): MonthSummary? {
        fun daysOf(m: YearMonth) = (1..m.lengthOfMonth()).mapNotNull { byDate[m.atDay(it)] }
        val cur = daysOf(month)
        val measured = cur.count { d -> Metric.values().any { it.of(d) != null } }
        if (measured < MIN_DAYS) return null
        val tags = findings.groupBy { it.tag }.values.map { fs -> fs.maxBy { abs(it.t) } }.sortedByDescending { abs(it.t) }.take(3)
        return MonthSummary(month, measured, biggestChanges(cur, daysOf(month.minusMonths(1))), tags)
    }

    /** "Time asleep up 25 min", "Resting heart rate down 2 bpm". */
    fun describe(c: Change): String {
        val d = abs(c.delta)
        val amount = when (c.metric) {
            Metric.SLEEP_MIN -> "${d.toInt()} min"
            Metric.STEPS -> "%,d a day".format(d.toInt())
            Metric.TEMPERATURE -> "%.1f °C".format(d)
            Metric.SLEEP_SCORE -> "${Math.round(d)} points"
            else -> "${Math.round(d)} ${c.metric.unit}"
        }
        return "${c.metric.label} ${if (c.delta > 0) "up" else "down"} $amount"
    }
}
