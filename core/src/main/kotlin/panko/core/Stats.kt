package panko.core

import kotlin.math.sqrt

/** Small statistics helpers. Everything Panko concludes about you is computed with these, on the phone. */
object Stats {
    fun mean(xs: Collection<Double>): Double? = if (xs.isEmpty()) null else xs.sum() / xs.size

    /** Sample standard deviation (n − 1). Null for fewer than two values. */
    fun sd(xs: Collection<Double>): Double? {
        if (xs.size < 2) return null
        val m = xs.sum() / xs.size
        return sqrt(xs.sumOf { (it - m) * (it - m) } / (xs.size - 1))
    }

    /** Linear-interpolated percentile, [p] in 0..1. Null for an empty list. */
    fun percentile(xs: Collection<Double>, p: Double): Double? {
        if (xs.isEmpty()) return null
        val s = xs.sorted()
        val pos = p.coerceIn(0.0, 1.0) * (s.size - 1)
        val lo = pos.toInt()
        val hi = minOf(lo + 1, s.size - 1)
        return s[lo] + (s[hi] - s[lo]) * (pos - lo)
    }

    fun median(xs: Collection<Double>): Double? = percentile(xs, 0.5)

    /**
     * Welch's t statistic for the difference of two means (a − b), robust to unequal variances.
     * Null when either group has fewer than two values or both have zero spread.
     */
    fun welchT(a: Collection<Double>, b: Collection<Double>): Double? {
        val sa = sd(a) ?: return null
        val sb = sd(b) ?: return null
        val se = sqrt(sa * sa / a.size + sb * sb / b.size)
        if (se == 0.0) return null
        return (a.sum() / a.size - b.sum() / b.size) / se
    }

    /** Least-squares slope of y over x. Null with fewer than two distinct x values. */
    fun slope(points: List<Pair<Double, Double>>): Double? {
        if (points.size < 2) return null
        val mx = points.sumOf { it.first } / points.size
        val my = points.sumOf { it.second } / points.size
        val sxx = points.sumOf { (it.first - mx) * (it.first - mx) }
        if (sxx == 0.0) return null
        return points.sumOf { (it.first - mx) * (it.second - my) } / sxx
    }

    /** Minute of day measured from noon (0..1439), so times around midnight stay continuous. */
    fun minuteFromNoon(minuteOfDay: Int): Int = Math.floorMod(minuteOfDay - 12 * 60, 24 * 60)

    fun minuteOfDayFromNoon(fromNoon: Int): Int = Math.floorMod(fromNoon + 12 * 60, 24 * 60)
}

/** The band your own values usually fall in: the middle 80 % (10th–90th percentile) and the median. */
data class UsualRange(val low: Double, val typical: Double, val high: Double, val samples: Int) {
    operator fun contains(v: Double): Boolean = v in low..high

    companion object {
        /** Needs at least [minSamples] values; fewer than that is not a pattern yet. */
        fun of(values: Collection<Double>, minSamples: Int = 7): UsualRange? {
            if (values.size < minSamples) return null
            return UsualRange(Stats.percentile(values, 0.1)!!, Stats.median(values)!!, Stats.percentile(values, 0.9)!!, values.size)
        }
    }
}
