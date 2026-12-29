package panko.core

import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Heart rate from the ring's raw pulse and movement streams, learned from recordings where the true heart rate is
 * known instead of written as rules.
 *
 * Once a second the last [N] samples (8 s) of the pulse channel and of the accelerometer are each turned into a
 * rhythm chart, 30 to 220 beats a minute, scaled so that only its shape counts. A small network trained on public
 * recordings with a chest ECG (PPG-DaLiA, the IEEE Signal Processing Cup 2015 set) and tuned on the ring beside a
 * sports watch reads the two charts and gives a belief: how likely each heart rate from 40 to 210 is. The belief is
 * carried through time: each second the last one is spread a little (a heart rate drifts, it does not jump) and
 * multiplied by the new one. The answer is the belief's peak, and the share of belief around the peak is the
 * confidence. The approach follows Reiss et al. 2019 (Deep PPG) and Bieri et al. 2023 (BeliefPPG); the code is our own.
 *
 * Sunlight on the sensor swamps the pulse (29 Dec 2026: walking in the sun missed by 16, the same walk shaded by 5).
 * The ring's other light channel sits flat in shade and jumps about in the sun, so a window where it varies by
 * [SUN_SD] or more adds nothing to the belief and is never called confident.
 *
 * Not thread-safe: call from one thread.
 */
class BeliefHeart(private val model: Model = Model.bundled) {

    /** [bpm] is null until [MIN_S] seconds are in. [confidence] 0..1; [sun]: light is reaching the sensor. */
    data class Estimate(val bpm: Int?, val confidence: Float, val sun: Boolean) {
        val sure: Boolean get() = bpm != null && confidence >= SURE
    }

    class Model(val weights: List<Array<FloatArray>>, val biases: List<FloatArray>) {
        /** The belief over [OUT_LO]..[OUT_HI] for one feature row. */
        fun belief(x: FloatArray): DoubleArray {
            var h = x
            for (l in weights.indices) {
                val w = weights[l]; val b = biases[l]
                val out = FloatArray(b.size)
                for (j in out.indices) { var s = b[j]; val col = w[j]; for (i in h.indices) s += h[i] * col[i]; out[j] = if (l < weights.size - 1 && s < 0f) 0f else s }
                h = out
            }
            val top = h.max()
            val p = DoubleArray(h.size) { exp((h[it] - top).toDouble()) }
            val sum = p.sum()
            for (i in p.indices) p[i] /= sum
            return p
        }

        companion object {
            /** The network shipped with the app (see the class comment for what it was trained on). */
            val bundled: Model by lazy { read(checkNotNull(BeliefHeart::class.java.getResourceAsStream("/panko/core/belief-heart-v1.bin")) { "belief-heart-v1.bin is missing" }.use { it.readBytes() }) }

            /** "PKBH", layer count, then per layer: rows, columns, rows x columns weights (row-major), columns biases; little-endian. */
            fun read(bytes: ByteArray): Model {
                val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                require(b.get() == 'P'.code.toByte() && b.get() == 'K'.code.toByte() && b.get() == 'B'.code.toByte() && b.get() == 'H'.code.toByte()) { "not a belief model" }
                val layers = b.int
                val ws = ArrayList<Array<FloatArray>>(); val bs = ArrayList<FloatArray>()
                repeat(layers) {
                    val rows = b.int; val cols = b.int
                    // stored input-by-output; kept output-by-input so a layer is one pass per output
                    val w = Array(cols) { FloatArray(rows) }
                    for (i in 0 until rows) for (j in 0 until cols) w[j][i] = b.float
                    ws += w; bs += FloatArray(cols) { b.float }
                }
                return Model(ws, bs)
            }
        }
    }

    private val pulse = DoubleArray(N); private val light = DoubleArray(N)
    private val acc = Array(3) { DoubleArray(N) }
    private val accelNow = DoubleArray(3)
    private var pos = 0; private var count = 0; private var sinceEstimate = 0
    private var clockMs = Double.NaN
    private var lastPulse = 0; private var lastLight = 0; private var haveLast = false
    private var beliefNow = DoubleArray(BINS) { 1.0 / BINS }
    private var latest = Estimate(null, 0f, false)

    fun reset() { pos = 0; count = 0; sinceEstimate = 0; clockMs = Double.NaN; haveLast = false; beliefNow = DoubleArray(BINS) { 1.0 / BINS }; latest = Estimate(null, 0f, false) }

    /** The accelerometer's latest reading, in g. */
    fun accel(x: Float, y: Float, z: Float) { accelNow[0] = x.toDouble(); accelNow[1] = y.toDouble(); accelNow[2] = z.toDouble() }

    /**
     * One raw frame: the pulse channel, the ring's other light channel, and when its packet arrived (milliseconds, any
     * steady clock). Samples lost on the way are filled in by arrival time, as [WorkoutHeart] does. Gives an estimate
     * when this frame completed a second.
     */
    fun frame(pulseSample: Int, lightSample: Int, arrivedMs: Long): Estimate? {
        val step = 1000.0 / FS
        var out: Estimate? = null
        if (clockMs.isNaN() || !haveLast || arrivedMs - clockMs < -GAP_MS || arrivedMs - clockMs > LOST_RESET_MS) {
            if (!clockMs.isNaN() && haveLast && arrivedMs - clockMs > LOST_RESET_MS) reset()
            clockMs = arrivedMs.toDouble()
        } else {
            val lag = arrivedMs - (clockMs + step)
            if (lag > GAP_MS) {
                val missing = (lag / step).toInt()
                val p0 = lastPulse; val l0 = lastLight
                for (i in 1..missing) feed(p0 + ((pulseSample.toLong() - p0) * i / (missing + 1)).toInt(), l0 + ((lightSample.toLong() - l0) * i / (missing + 1)).toInt())?.let { out = it }
                clockMs += missing * step
            }
            clockMs += step
        }
        feed(pulseSample, lightSample)?.let { out = it }
        return out
    }

    private fun feed(p: Int, l: Int): Estimate? {
        lastPulse = p; lastLight = l; haveLast = true
        pulse[pos] = p.toDouble(); light[pos] = l.toDouble()
        for (k in 0..2) acc[k][pos] = accelNow[k]
        pos = (pos + 1) % N
        if (count < N) count++
        if (++sinceEstimate < EVERY) return null
        sinceEstimate = 0
        if (count < N) return null
        latest = estimate()
        return latest
    }

    private fun ordered(ring: DoubleArray) = DoubleArray(N) { ring[(pos + it) % N] }

    private fun estimate(): Estimate {
        val lightNow = ordered(light)
        val mean = lightNow.average()
        val sun = sqrt(lightNow.sumOf { (it - mean) * (it - mean) } / N) >= SUN_SD
        val spread = DoubleArray(BINS)
        for (i in 0 until BINS) { val b = beliefNow[i]; if (b == 0.0) continue; val row = TRANSITION[i]; for (j in 0 until BINS) spread[j] += b * row[j] }
        if (!sun) {
            val seen = model.belief(features(ordered(pulse), Array(3) { ordered(acc[it]) }))
            for (j in 0 until BINS) spread[j] *= sqrt(seen[j])
        }
        val sum = spread.sum()
        for (j in 0 until BINS) spread[j] /= sum
        beliefNow = spread
        var k = 0
        for (j in 1 until BINS) if (spread[j] > spread[k]) k = j
        var mass = 0.0; var weighted = 0.0
        for (j in max(0, k - AROUND)..min(BINS - 1, k + AROUND)) { mass += spread[j]; weighted += spread[j] * (OUT_LO + j * OUT_STEP) }
        return Estimate(Math.round(weighted / mass).toInt(), if (sun) 0f else mass.toFloat(), sun)
    }

    companion object {
        const val FS = 24.2
        /** Samples in a window: 8 s. */
        const val N = 194
        private const val EVERY = 24
        const val MIN_S = 8
        const val GRID_LO = 30.0; const val GRID_STEP = 2.0; const val GRID_BINS = 96
        const val OUT_LO = 40.0; const val OUT_STEP = 2.0; const val BINS = 86
        /** Bins either side of the peak that count as "around it" (6 bpm). */
        private const val AROUND = 3
        /** From here up a value is shown as measured. On 29 Dec 2026, held-out: 55 % of an hour, 3.7 bpm from the watch. */
        const val SURE = 0.9f
        /** The other light channel's spread over a window, raw units: about 100-350 in shade, 2,000-3,000 in the sun. */
        const val SUN_SD = 800.0
        private const val GAP_MS = 250.0
        private const val LOST_RESET_MS = 3000.0
        private const val STILL_G = 0.02

        private val HANN = DoubleArray(N) { 0.5 - 0.5 * cos(2 * PI * it / (N - 1)) }
        private val COS = Array(GRID_BINS) { b -> DoubleArray(N) { cos(2 * PI * (GRID_LO + b * GRID_STEP) / 60.0 * it / FS) * HANN[it] } }
        private val SIN = Array(GRID_BINS) { b -> DoubleArray(N) { sin(2 * PI * (GRID_LO + b * GRID_STEP) / 60.0 * it / FS) * HANN[it] } }
        /** How belief moves in a second: mostly a beat or two either way, with a trace of "anywhere" so a wrong lock can end. */
        private val TRANSITION = Array(BINS) { i ->
            val row = DoubleArray(BINS) { j -> exp(-abs(i - j) * OUT_STEP / 1.0) }
            val s = row.sum()
            DoubleArray(BINS) { (1 - 1e-4) * row[it] / s + 1e-4 / BINS }
        }

        /** Power on the grid of a window with its mean and its slope taken out. */
        private fun spectrum(x: DoubleArray): DoubleArray {
            val mean = x.average()
            val mid = (N - 1) / 2.0
            var num = 0.0; var den = 0.0
            for (i in 0 until N) { num += (x[i] - mean) * (i - mid); den += (i - mid) * (i - mid) }
            val slope = num / den
            val w = DoubleArray(N) { x[it] - mean - slope * (it - mid) }
            return DoubleArray(GRID_BINS) { b ->
                var re = 0.0; var im = 0.0
                val c = COS[b]; val s = SIN[b]
                for (i in 0 until N) { re += w[i] * c[i]; im += w[i] * s[i] }
                re * re + im * im
            }
        }

        /** What the network reads: the pulse's rhythm chart, the movement's, and two numbers for how much the hand moves. */
        fun features(pulse: DoubleArray, acc: Array<DoubleArray>): FloatArray {
            val p = spectrum(pulse)
            val a = DoubleArray(GRID_BINS)
            var moved = 0.0
            for (k in 0..2) {
                val s = spectrum(acc[k]); for (b in 0 until GRID_BINS) a[b] += s[b]
                val m = acc[k].average(); moved += acc[k].sumOf { (it - m) * (it - m) } / N
            }
            val astd = sqrt(moved)
            val ps = p.sum() + 1e-12; val asum = a.sum() + 1e-12
            val fade = min(1.0, astd / STILL_G)
            val out = FloatArray(2 * GRID_BINS + 2)
            for (b in 0 until GRID_BINS) { out[b] = sqrt(p[b] / ps).toFloat(); out[GRID_BINS + b] = (sqrt(a[b] / asum) * fade).toFloat() }
            out[2 * GRID_BINS] = (log10(astd + 1e-4) + 2).toFloat()
            out[2 * GRID_BINS + 1] = min(astd / 0.1, 3.0).toFloat()
            return out
        }
    }
}
