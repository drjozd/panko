package panko.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Your temperature from the ring's chip, learnt from the thermometer readings you enter ([ManualReading]).
 *
 * The ring has no skin sensor: the chip sits inside the band and reads somewhere between the finger and the air
 * (worn, anything from about 31 to 39 °C). Core temperature moves far less (about a degree over a day), so most of
 * the chip's swing is your finger warming and cooling, not you. A straight offset (the chip plus a fixed number) is
 * only right when the chip happens to read where it did when you calibrated.
 *
 * So the model is a line, body = a + b × chip, fitted to your pairs with the slope pulled towards [PRIOR_SLOPE]
 * until the pairs spread far enough along the chip's range to say otherwise ([PRIOR_WEIGHT]). Each pair's weight
 * drops when its context makes it a weaker reference (just exercised, cold hands, a hot room). The spread of your
 * pairs around the line, padded with a cautious prior while there are few, gives the ± on every estimate, and it
 * widens away from the chip readings you've calibrated at. Fevers are only called when the low end of that range is
 * warm too.
 */
object BodyTemperature {
    /** What a degree on the chip is worth in your body, before your readings say otherwise. */
    const val PRIOR_SLOPE = 0.25
    /** How hard the slope is held there, in "°C² of chip spread": about four pairs a degree either side of the mean. */
    const val PRIOR_WEIGHT = 4.0
    /** How far apart a home thermometer and you are when nothing else is known (one standard deviation, °C). */
    const val PRIOR_SD = 0.5
    /** Even a perfect fit can't beat the thermometer: ear thermometers repeat to about 0.2 °C. */
    const val MIN_SD = 0.15
    /** The ± shown covers about 8 in 10 readings (normal distribution, ±1.28 sd). */
    const val Z = 1.28
    /** Below this the chip isn't warmed by a finger. */
    const val WORN_MIN_C = 30.0
    const val FEVER_C = 37.8
    /** A pair needs a chip reading within this of the thermometer's (temperature lags, so a few minutes either side). */
    const val PAIR_WINDOW_S = 10 * 60L
    /** Fewer than this and the model is still learning: estimates are shown but marked so. */
    const val MIN_PAIRS = 3

    data class Pair(val utc: Long, val chip: Double, val body: Double, val weight: Double = 1.0)

    enum class Confidence(val label: String) { LEARNING("Learning"), ROUGH("Rough"), FAIR("Fair"), GOOD("Good") }

    data class Model(
        val intercept: Double,
        val slope: Double,
        /** Pairs used. */
        val n: Int,
        /** Weighted mean chip and body temperature of the pairs. */
        val meanChip: Double,
        val meanBody: Double,
        val chipRange: ClosedFloatingPointRange<Double>,
        val bodyRange: ClosedFloatingPointRange<Double>,
        /** Standard deviation of your thermometer around the line, prior included (°C). */
        val sd: Double,
        /** Leave-one-out: how far each pair's own estimate missed when it was left out (RMS, °C); null under 3 pairs. */
        val typicalMiss: Double?,
        /** How much of your readings' spread the chip accounts for (0–1); null under 5 pairs. */
        val ringShare: Double?,
        /** Where the pairs came from (the site most of them used). */
        val site: ManualReading.Site?,
        private val sxx: Double,
        private val weightSum: Double,
    ) {
        /** Your temperature for a chip reading, or null off the finger. */
        fun estimate(chip: Double): Estimate? {
            if (chip < WORN_MIN_C) return null
            val v = intercept + slope * chip
            val pm = Z * sd * sqrt(1 + 1 / weightSum + (chip - meanChip) * (chip - meanChip) / (sxx + PRIOR_WEIGHT))
            val level = when {
                n < MIN_PAIRS -> Confidence.LEARNING
                pm <= 0.3 -> Confidence.GOOD
                pm <= 0.6 -> Confidence.FAIR
                else -> Confidence.ROUGH
            }
            val outside = chip < chipRange.start - 1.0 || chip > chipRange.endInclusive + 1.0
            // a fever only when even the cool end of the range is warm, from at least two of your readings
            val fever = n >= 2 && v >= FEVER_C && v - pm >= FEVER_C - 0.3
            return Estimate(v, pm, level, outside, fever)
        }
    }

    /** [plusMinus]: about 8 in 10 thermometer readings would land within it. [outside]: a chip reading well outside the pairs'. */
    data class Estimate(val value: Double, val plusMinus: Double, val confidence: Confidence, val outside: Boolean, val fever: Boolean)

    /**
     * The chip temperature at [utc] from the stored minutes (hundredths of a degree): the median of worn readings within
     * [PAIR_WINDOW_S] either side. Null when the ring has nothing close, or was off the finger.
     */
    fun chipAt(minutes: Map<Long, Int>, utc: Long): Double? {
        val near = minutes.filterKeys { abs(it - utc) <= PAIR_WINDOW_S }.values.filter { it >= WORN_MIN_C * 100 }.sorted()
        if (near.isEmpty()) return null
        val mid = near.size / 2
        return (if (near.size % 2 == 1) near[mid].toDouble() else (near[mid - 1] + near[mid]) / 2.0) / 100.0
    }

    /** How much a reading counts as a reference, from what you said was going on. */
    fun weight(r: ManualReading): Double {
        var w = 1.0
        if (ManualReading.Context.EXERCISED in r.context) w *= 0.5      // body still warm, finger flushed
        if (ManualReading.Context.COLD_HANDS in r.context) w *= 0.5     // the chip reads the cold, not you
        if (ManualReading.Context.HOT_ROOM in r.context) w *= 0.5
        if (r.site == ManualReading.Site.MOUTH && ManualReading.Context.ATE_DRANK in r.context) w *= 0.3
        if (r.posture == ManualReading.Posture.MOVING) w *= 0.7
        return w
    }

    /**
     * Pairs from your temperature readings: those with a chip reading taken on the finger, from the site most of them
     * used (sites differ by a few tenths, and mixing them would blur the line).
     */
    fun pairs(readings: List<ManualReading>): kotlin.Pair<List<Pair>, ManualReading.Site?> {
        val temps = readings.filter { it.kind == ManualReading.Kind.TEMPERATURE && (it.ringChip ?: 0.0) >= WORN_MIN_C }
        if (temps.isEmpty()) return emptyList<Pair>() to null
        // readings without a site (the first calibration screen didn't ask) count as the main site
        val site = temps.mapNotNull { it.site }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val used = temps.filter { it.site == null || it.site == site }
        return used.map { Pair(it.utc, it.ringChip!!, it.value, weight(it)) } to site
    }

    fun fit(readings: List<ManualReading>): Model? = pairs(readings).let { (p, site) -> fitPairs(p, site) }

    fun fitPairs(pairs: List<Pair>, site: ManualReading.Site? = null): Model? {
        if (pairs.isEmpty()) return null
        val line = line(pairs)
        val residual = pairs.sumOf { it.weight * sq(it.body - (line.a + line.b * it.chip)) }
        val n = pairs.size
        // the prior counts as one more pair at PRIOR_SD, so two lucky readings can't claim a tight fit
        val dof = (n - 1).coerceAtLeast(0)
        val wMean = line.w / n
        val variance = (residual / wMean + sq(PRIOR_SD)) / (dof + 1)
        val sd = maxOf(sqrt(variance), MIN_SD)
        val loo = if (n < MIN_PAIRS) null else sqrt(pairs.indices.sumOf { i ->
            val l = line(pairs.filterIndexed { j, _ -> j != i }); sq(pairs[i].body - (l.a + l.b * pairs[i].chip))
        } / n)
        val total = pairs.sumOf { it.weight * sq(it.body - line.my) }
        val share = if (n < 5 || total <= 1e-9) null else (1 - residual / total).coerceIn(0.0, 1.0)
        return Model(line.a, line.b, n, line.mx, line.my, pairs.minOf { it.chip }..pairs.maxOf { it.chip },
            pairs.minOf { it.body }..pairs.maxOf { it.body }, sd, loo, share, site, line.sxx, line.w)
    }

    private data class Line(val a: Double, val b: Double, val mx: Double, val my: Double, val sxx: Double, val w: Double)

    private fun line(p: List<Pair>): Line {
        val w = p.sumOf { it.weight }
        val mx = p.sumOf { it.weight * it.chip } / w
        val my = p.sumOf { it.weight * it.body } / w
        val sxx = p.sumOf { it.weight * sq(it.chip - mx) }
        val sxy = p.sumOf { it.weight * (it.chip - mx) * (it.body - my) }
        // ridge towards the prior slope; never negative (a warmer finger doesn't mean a cooler you), never steeper than 1
        val b = ((sxy + PRIOR_WEIGHT * PRIOR_SLOPE) / (sxx + PRIOR_WEIGHT)).coerceIn(0.0, 1.0)
        return Line(my - b * mx, b, mx, my, sxx, w)
    }

    private fun sq(x: Double) = x * x
}

/**
 * How the ring's own heart rate or blood oxygen compares with the readings you enter from another device at the same
 * time: the mean difference (ring minus yours) and its spread. Nothing is corrected with it yet; it says how far to
 * trust the ring.
 */
object RingAgreement {
    data class Result(val n: Int, val meanDiff: Double, val sd: Double?)

    /** Pairs of (ring, yours). */
    fun of(pairs: List<kotlin.Pair<Double, Double>>): Result? {
        if (pairs.isEmpty()) return null
        val d = pairs.map { it.first - it.second }
        val m = d.average()
        val sd = if (d.size < 3) null else sqrt(d.sumOf { (it - m) * (it - m) } / (d.size - 1))
        return Result(d.size, m, sd)
    }

    /** The ring's value nearest [utc] within [windowS], from minute values or spot readings (utc → value). */
    fun nearest(values: Map<Long, Int>, utc: Long, windowS: Long): Int? =
        values.entries.filter { abs(it.key - utc) <= windowS }.minByOrNull { abs(it.key - utc) }?.value
}
