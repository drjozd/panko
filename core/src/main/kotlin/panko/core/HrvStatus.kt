package panko.core

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Heart-rate variability status: the last 7 nights' average against your own usual band, in place of one noisy
 * night. The band comes from the nights 1–8 weeks before the current week (the week itself is left out, so a bad
 * week can't drag its own yardstick along); it needs [MIN_BASELINE_NIGHTS] of them.
 *
 * - In range: the week's average sits inside the band.
 * - Below / above: it sits under or over it. Below often follows illness, hard training, alcohol or short sleep.
 * - Unbalanced: the average is in the band, but [SWING_NIGHTS] or more of the week's nights were far outside your
 *   usual nightly spread, on both sides: the average hides a week that swung.
 */
object HrvStatus {
    const val WEEK = 7
    const val MIN_WEEK_NIGHTS = 3
    const val MIN_BASELINE_NIGHTS = 14
    /** The baseline: nights from [BASE_FROM_DAYS] to [BASE_TO_DAYS] days before the day (after the current week). */
    const val BASE_FROM_DAYS = 56L
    const val BASE_TO_DAYS = 7L
    /** Half the band's width, in standard deviations of single nights. */
    const val BAND_SD = 0.75
    /** The band is at least this wide either side, as a share of the usual value (very steady baselines). */
    const val MIN_HALF_WIDTH = 0.05
    /** A night this many standard deviations from the usual is "far out". */
    const val NIGHT_SD = 1.5
    const val SWING_NIGHTS = 3

    enum class Status(val label: String) {
        IN_RANGE("In range"), BELOW("Below range"), ABOVE("Above range"), UNBALANCED("Unbalanced")
    }

    data class Band(val low: Double, val usual: Double, val high: Double, val nights: Int, val sd: Double)

    data class Day(val date: LocalDate, val nightly: Int?, val weekMean: Double?, val band: Band?)

    data class Result(
        /** Null while learning ([baselineNights] < [MIN_BASELINE_NIGHTS]) or with too few nights this week. */
        val status: Status?,
        val weekMean: Double?,
        val band: Band?,
        val baselineNights: Int,
        val weekNights: Int,
        /** One per day, oldest first, for the chart. */
        val days: List<Day>,
    ) {
        val learning: Boolean get() = band == null
    }

    private fun hrvOn(nights: Map<LocalDate, NightSummary>, d: LocalDate) = nights[d]?.hrvMs?.takeIf { it in 3..300 }

    fun band(date: LocalDate, nights: Map<LocalDate, NightSummary>): Band? {
        val v = (BASE_TO_DAYS until BASE_FROM_DAYS).mapNotNull { hrvOn(nights, date.minusDays(it))?.toDouble() }
        if (v.size < MIN_BASELINE_NIGHTS) return null
        val usual = Stats.mean(v)!!
        val sd = Stats.sd(v) ?: 0.0
        val half = maxOf(BAND_SD * sd, MIN_HALF_WIDTH * usual)
        return Band(usual - half, usual, usual + half, v.size, sd)
    }

    fun weekMean(date: LocalDate, nights: Map<LocalDate, NightSummary>): Pair<Double, Int>? {
        val v = (0 until WEEK.toLong()).mapNotNull { hrvOn(nights, date.minusDays(it))?.toDouble() }
        return if (v.size < MIN_WEEK_NIGHTS) null else v.average() to v.size
    }

    /** [nights] = scored nights, any order, covering at least [days] + 8 weeks before [today] for a full chart. */
    fun assess(today: LocalDate, nights: List<NightSummary>, days: Int = 28): Result {
        val byDate = nights.associateBy { it.date }
        val series = (days - 1 downTo 0).map { back ->
            val d = today.minusDays(back.toLong())
            Day(d, hrvOn(byDate, d), weekMean(d, byDate)?.first, band(d, byDate))
        }
        val band = band(today, byDate)
        val week = weekMean(today, byDate)
        val baselineNights = (BASE_TO_DAYS until BASE_FROM_DAYS).count { hrvOn(byDate, today.minusDays(it)) != null }
        val status = if (band == null || week == null) null else {
            val mean = week.first
            when {
                mean < band.low -> Status.BELOW
                mean > band.high -> Status.ABOVE
                else -> {
                    val far = (0 until WEEK.toLong()).mapNotNull { hrvOn(byDate, today.minusDays(it)) }
                        .map { it - band.usual }.filter { abs(it) > NIGHT_SD * maxOf(band.sd, MIN_HALF_WIDTH * band.usual) }
                    if (far.size >= SWING_NIGHTS && far.any { it > 0 } && far.any { it < 0 }) Status.UNBALANCED else Status.IN_RANGE
                }
            }
        }
        val weekNights = (0 until WEEK.toLong()).count { hrvOn(byDate, today.minusDays(it)) != null }
        return Result(status, week?.first, band, baselineNights, weekNights, series)
    }

    /** One plain line for the card. */
    fun summary(r: Result): String {
        val b = r.band
        val mean = r.weekMean
        return when {
            b == null -> "Learning your usual band: ${MIN_BASELINE_NIGHTS - r.baselineNights} more nights with variability readings."
            mean == null -> "Needs $MIN_WEEK_NIGHTS nights with variability readings in the last week."
            else -> "7-night average ${mean.roundToInt()} ms; your usual band is ${b.low.roundToInt()}–${b.high.roundToInt()} ms." + when (r.status) {
                Status.BELOW -> " Below it is common after illness, hard training, alcohol or short nights."
                Status.ABOVE -> " Above it usually means you're well rested; a sudden jump can also follow a hard block of training."
                Status.UNBALANCED -> " The average is in range, but nights have swung well above and below your usual."
                else -> ""
            }
        }
    }
}
