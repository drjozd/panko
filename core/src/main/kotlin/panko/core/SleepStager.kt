package panko.core

import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Splits the sleeping minutes of a night into light, deep and REM. An estimate, and a rough one.
 *
 * Fitted on 38 nights of one tester's own Fitbit sleep stages with Fitbit's heart rate (Oct 2023 – Jan 2025, read from a
 * Health Connect export; the data stays out of this repository). Fitbit's stages are themselves an estimate, not a
 * sleep lab's, so everything below is measured against Fitbit, not against the truth.
 *
 * How it works: a multinomial logistic regression on six features of each minute (how far through the night it is, the
 * hours since sleep began, and the heart rate's local level, its swing and its level against the hour around it), its
 * probabilities averaged over 9 minutes, then the night's deep and REM minutes chosen as the minutes most likely to
 * be each, in the shares Fitbit gave on those nights ([DEEP_SHARE], [REM_SHARE]).
 *
 * Why fixed shares: per night, "your usual share × time asleep" was the best guess of REM and deep minutes we found
 * (median error 13 min REM and 12 min deep against Fitbit), better than any model's own totals (14–42 min). So the
 * totals carry no news from one night to the next; only *when* in the night the stages fall comes from the data.
 *
 * Measured, leave-one-night-out against Fitbit, on sleeping minutes:
 *  - heart rate once every 10 minutes (what the Panko firmware's rest windows give on a still hand): agreement 59 %,
 *    Cohen's kappa 0.31; REM found 47 % of the time it was there. Time of night alone gives kappa 0.29, so at this
 *    density the heart rate adds little: the estimate mostly follows the usual shape of a night (deep early, REM late).
 *  - heart rate every minute: agreement 61 %, kappa 0.35.
 *  - the rule it replaces (deep = lowest fifth of the night's heart rate): kappa −0.12. Heart rate falls through the
 *    night while deep sleep sits early, so the lowest readings come in the late, REM-rich hours.
 *
 * HRV from the rest windows isn't used yet: no labelled nights have it.
 */
object SleepStager {
    const val LIGHT = SleepScorer.LIGHT
    const val DEEP = SleepScorer.DEEP
    const val REM = SleepScorer.REM

    /** Shares of sleeping minutes on the Fitbit nights. */
    const val DEEP_SHARE = 0.2052
    const val REM_SHARE = 0.2584

    /** A heart-rate reading stands for the minutes up to the next one; fewer than this and only time of night is used. */
    const val MIN_READINGS = 4

    private const val SMOOTH = 9

    // classes: light, deep, REM. Features: tf, tf², min(hours, 1.5), s15 − s61, sd31, s61.
    private val COEF = arrayOf(
        doubleArrayOf(0.7083745038215427, -0.509084281228218, -0.277192988034045, -0.8826112546750906, 1.066286322611985, -0.46144506921378325),
        doubleArrayOf(-0.1233038639131224, -1.5762071023009392, -1.304490998155916, -0.1132773779100565, -4.01652477827751, 1.1570200297932896),
        doubleArrayOf(-0.585070639908378, 2.0852913835290705, 1.5816839861900778, 0.9958886325851376, 2.950238455665441, -0.6955749605794083),
    )
    private val BIAS = doubleArrayOf(1.1286283423429158, 1.7802836603766115, -2.908912002719527)

    /**
     * [asleep] says which minutes of the period (onset first) are asleep; [heartRate] maps a minute index in the period
     * to a reading. Returns one stage per minute: awake minutes stay [SleepScorer.AWAKE], the rest become LIGHT, DEEP
     * or REM.
     */
    fun stage(asleep: BooleanArray, heartRate: Map<Int, Int>): IntArray {
        val n = asleep.size
        val out = IntArray(n) { if (asleep[it]) LIGHT else SleepScorer.AWAKE }
        val sleeping = (0 until n).filter { asleep[it] }
        if (sleeping.isEmpty()) return out
        val smooth = probabilities(asleep, heartRate)
        val m = sleeping.size
        val label = IntArray(m) { LIGHT }
        val deepN = (DEEP_SHARE * m).roundToInt()
        val remN = (REM_SHARE * m).roundToInt()
        (0 until m).sortedByDescending { smooth[it][1] }.take(deepN).forEach { label[it] = DEEP }
        (0 until m).filter { label[it] == LIGHT }.sortedByDescending { smooth[it][2] }.take(remN).forEach { label[it] = REM }
        sleeping.forEachIndexed { j, i -> out[i] = label[j] }
        return out
    }


    /** Each sleeping minute's light, deep and REM probabilities, averaged over [SMOOTH] sleeping minutes. */
    internal fun probabilities(asleep: BooleanArray, heartRate: Map<Int, Int>): List<DoubleArray> {
        val n = asleep.size
        val sleeping = (0 until n).filter { asleep[it] }
        val g = normalisedHeartRate(n, asleep, heartRate)
        val s15 = g?.let { centredMean(it, 15) }
        val s61 = g?.let { centredMean(it, 61) }
        val sd = g?.let { centredStd(it, 31) }

        val probs = sleeping.map { i ->
            val tf = i.toDouble() / n
            val x = doubleArrayOf(tf, tf * tf, min(i / 60.0, 1.5),
                if (g != null) s15!![i] - s61!![i] else 0.0,
                sd?.get(i) ?: 0.0,
                s61?.get(i) ?: 0.0)
            softmax(DoubleArray(3) { k -> BIAS[k] + (0 until 6).sumOf { COEF[k][it] * x[it] } })
        }
        val half = SMOOTH / 2
        val smooth = probs.indices.map { j ->
            val a = maxOf(0, j - half); val b = minOf(probs.size - 1, j + half)
            DoubleArray(3) { k -> (a..b).sumOf { probs[it][k] } / (b - a + 1) }
        }
        return smooth
    }

    /**
     * Heart rate per minute, each minute linearly between the readings around it (held flat before the first and after
     * the last), scaled so the asleep minutes' 10th percentile is 0 and their 90th is 1 (at least 3 bpm apart).
     */
    internal fun normalisedHeartRate(n: Int, asleep: BooleanArray, heartRate: Map<Int, Int>): DoubleArray? {
        val pts = heartRate.filterKeys { it in 0 until n }.toSortedMap()
        if (pts.size < MIN_READINGS) return null
        val xs = pts.keys.toIntArray(); val ys = pts.values.map { it.toDouble() }.toDoubleArray()
        val f = DoubleArray(n)
        var k = 0
        for (i in 0 until n) {
            while (k < xs.size - 1 && xs[k + 1] <= i) k++
            f[i] = when {
                i <= xs[0] -> ys[0]
                i >= xs.last() -> ys.last()
                else -> ys[k] + (ys[k + 1] - ys[k]) * (i - xs[k]) / (xs[k + 1] - xs[k]).toDouble()
            }
        }
        val asleepValues = (0 until n).filter { asleep[it] }.map { f[it] }.sorted()
        val lo = percentile(asleepValues, 0.10)
        val spread = maxOf(percentile(asleepValues, 0.90) - lo, 3.0)
        return DoubleArray(n) { (f[it] - lo) / spread }
    }

    /** numpy's default (linear) percentile of a sorted list. */
    internal fun percentile(sorted: List<Double>, q: Double): Double {
        val pos = (sorted.size - 1) * q
        val i = pos.toInt()
        return if (i + 1 >= sorted.size) sorted[i] else sorted[i] + (sorted[i + 1] - sorted[i]) * (pos - i)
    }

    private fun centredMean(x: DoubleArray, w: Int): DoubleArray {
        val h = w / 2
        val pre = DoubleArray(x.size + 1)
        for (i in x.indices) pre[i + 1] = pre[i] + x[i]
        return DoubleArray(x.size) { i -> val a = maxOf(0, i - h); val b = minOf(x.size, i + h + 1); (pre[b] - pre[a]) / (b - a) }
    }

    private fun centredStd(x: DoubleArray, w: Int): DoubleArray {
        val h = w / 2
        return DoubleArray(x.size) { i ->
            val a = maxOf(0, i - h); val b = minOf(x.size, i + h + 1)
            val mean = (a until b).sumOf { x[it] } / (b - a)
            sqrt((a until b).sumOf { (x[it] - mean) * (x[it] - mean) } / (b - a))
        }
    }

    private fun softmax(z: DoubleArray): DoubleArray {
        val mx = z.max()
        val e = z.map { exp(it - mx) }
        val s = e.sum()
        return e.map { it / s }.toDoubleArray()
    }
}
