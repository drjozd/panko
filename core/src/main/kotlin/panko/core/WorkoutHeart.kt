package panko.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Heart rate on a moving hand, worked out on the phone from the ring's raw pulse (`A1` frames, about 24 samples a
 * second) and its accelerometer stream.
 *
 * A swinging hand shakes the sensor against the finger, and that shows in the pulse signal at the rhythm of the swing
 * and its multiples, often larger than the pulse itself. The ring's own beat counter then counts steps. Here, once a
 * second, the last [WINDOW_S] seconds of both signals are split into their rhythms (40-210 a minute):
 *  - rhythms the accelerometer also shows are turned down in the pulse signal, the strongest one and its multiples
 *    nearly to nothing;
 *  - of what is left, the strongest rhythm near the last heart rate wins. A heart rate moves a few beats a second at
 *    most, so a far-off peak has to be much stronger to be believed;
 *  - when nothing convincing is left (the heart beating in step with the feet, a loose ring) the last value is held,
 *    marked as held, for up to [HOLD_MAX_S] seconds, then dropped.
 *
 * Tested on made-up signals only (WorkoutHeartTest): no recording of a moving hand with a known heart rate exists yet.
 * Every limit below is a first guess to be fitted on real workouts.
 */
class WorkoutHeart(private val fs: Double = 24.2) {
    /**
     * @param bpm the heart rate, or null when there is none to give (no finger, or lost for too long)
     * @param quality 0..1: how much of what is left of the pulse signal sits at [bpm]
     * @param moving the hand is moving enough for the accelerometer to matter
     * @param held [bpm] is the last value carried on, not measured this second
     * @param rhythm the hand's strongest rhythm a minute while moving (steps, or arm swings: half the steps)
     */
    data class Estimate(val bpm: Int?, val quality: Float, val moving: Boolean, val held: Boolean, val rhythm: Int?)

    private val n = (WINDOW_S * fs).roundToInt()
    private val every = fs.roundToInt()
    private val ppg = DoubleArray(n)
    private val ax = Array(3) { DoubleArray(n) }
    private var count = 0          // samples since the last reset
    private var pos = 0
    private var sinceEstimate = 0
    private var last = 0
    private var haveLast = false
    private val accelNow = DoubleArray(3)
    private var track: Double? = null
    private var heldS = 0
    private var stillRivalS = 0
    private var lastSure: Int? = null
    private var unsureS = 0

    private val hann = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / (n - 1)) }
    private val grid = HI - LO + 1
    // cos/sin of every rhythm at every sample: 171 x 194 doubles, worked out once
    private val cosT = Array(grid) { f -> DoubleArray(n) { cos(2 * PI * (LO + f) / 60.0 * it / fs) } }
    private val sinT = Array(grid) { f -> DoubleArray(n) { sin(2 * PI * (LO + f) / 60.0 * it / fs) } }

    fun reset() { lastSure = null; unsureS = 0; count = 0; pos = 0; sinceEstimate = 0; haveLast = false; track = null; heldS = 0; clockMs = Double.NaN; filled = 0; stillRivalS = 0 }

    /** The accelerometer's latest reading, in g. */
    fun accel(x: Float, y: Float, z: Float) { accelNow[0] = x.toDouble(); accelNow[1] = y.toDouble(); accelNow[2] = z.toDouble() }

    private var clockMs = Double.NaN   // when the last sample taken in was measured, on the arrival clock
    /** Samples made up to fill gaps since the last reset. */
    var filled = 0; private set

    /**
     * One sample of the pulse channel with the time its packet arrived (milliseconds, any steady clock). The ring sends
     * no count with its samples, and on a moving hand a third or more of them never arrive (27 Dec 2026, a treadmill
     * run: 13-18 of 24 a second). Taken one after the other, what is left plays too fast and every rhythm reads wrong.
     * So the samples' own clock (one every 1/fs s) is held against the arrival clock: when arrivals run more than
     * [GAP_MS] ahead, that much was lost, and the gap is filled with a straight line so the rest stays in time.
     * Gives the last estimate made, if this sample (or its filling) completed a second.
     */
    fun pulse(sample: Int, arrivedMs: Long): Estimate? {
        val step = 1000.0 / fs
        var out: Estimate? = null
        if (clockMs.isNaN() || !haveLast || arrivedMs - clockMs < -GAP_MS || arrivedMs - clockMs > LOST_RESET_MS) {
            // the first sample, a clock that jumped, or too long a silence to bridge: start afresh in time
            if (!clockMs.isNaN() && haveLast && arrivedMs - clockMs > LOST_RESET_MS) reset()
            clockMs = arrivedMs.toDouble()
        } else {
            val lag = arrivedMs - (clockMs + step)
            if (lag > GAP_MS) {
                val missing = (lag / step).toInt()
                val from = last
                for (i in 1..missing) { filled++; feed(from + ((sample.toLong() - from) * i / (missing + 1)).toInt())?.let { out = it } }
                clockMs += missing * step
            }
            clockMs += step
        }
        feed(sample)?.let { out = it }
        return out
    }

    /** One sample of the pulse channel, for a source that loses none. Gives an estimate once a second, once [MIN_S] seconds are in. */
    fun pulse(sample: Int): Estimate? = feed(sample)

    private fun feed(sample: Int): Estimate? {
        // a step this large is the sensor restarting, not blood: what came before no longer lines up, and the value
        // followed until now is not carried over (27 Dec: a wrong 59 outlived a restart and kept a clean 163 out)
        if (haveLast && abs(sample.toLong() - last) > PulseLine.GLITCH) { val c = clockMs; reset(); clockMs = c }
        last = sample; haveLast = true
        ppg[pos] = sample.toDouble()
        for (k in 0..2) ax[k][pos] = accelNow[k]
        pos = (pos + 1) % n
        if (count < n) count++
        if (++sinceEstimate < every) return null
        sinceEstimate = 0
        if (count < (MIN_S * fs).toInt()) return null
        return estimate()
    }

    /** The last [count] samples of a ring buffer, oldest first, less their mean, under the window. */
    private fun unroll(buf: DoubleArray, detrend: Boolean): DoubleArray {
        val m = count
        val v = DoubleArray(m) { buf[(pos - m + it + n) % n] }
        if (detrend) {
            // less the one-second moving mean: the level the pulse rides on drifts far more than the pulse swings
            val half = every / 2
            val pre = DoubleArray(m + 1); for (i in 0 until m) pre[i + 1] = pre[i] + v[i]
            return DoubleArray(m) { i -> val lo = maxOf(0, i - half); val hi = minOf(m - 1, i + half); v[i] - (pre[hi + 1] - pre[lo]) / (hi - lo + 1) }
        }
        val mean = v.average()
        return DoubleArray(m) { v[it] - mean }
    }

    private fun spectrum(v: DoubleArray): DoubleArray {
        val m = v.size; val off = n - m   // a part-filled window uses the end of the tables (phase does not matter)
        return DoubleArray(grid) { f ->
            var re = 0.0; var im = 0.0
            val c = cosT[f]; val s = sinT[f]
            for (i in 0 until m) { val x = v[i] * hann[i + off]; re += x * c[i]; im += x * s[i] }
            re * re + im * im
        }
    }

    /**
     * What is shown: only a value the signal is sure of counts as measured. Measured against a chest strap on public
     * recordings (PPG-DaLiA, 15 people, 36 hours, wrist): values with quality 0.7 or more on a moving hand lay 5 beats
     * off on average and 6 % were over 20 off; with less, 15 off and 25 % over 20. On a still hand 0.5 is enough.
     * An unsure second gives the last sure value, marked held, for up to [SURE_KEEP_S] seconds, then nothing: no
     * number is better than a guess. The search itself carries on underneath.
     */
    private fun estimate(): Estimate {
        val e = follow()
        val sure = e.bpm != null && !e.held && e.quality >= (if (e.moving) SURE_MOVING else SURE_STILL)
        if (sure) { lastSure = e.bpm; unsureS = 0; return e }
        val keep = lastSure
        if (keep == null || ++unsureS > SURE_KEEP_S) { lastSure = null; return Estimate(null, e.quality, e.moving, false, e.rhythm) }
        return Estimate(keep, e.quality, e.moving, true, e.rhythm)
    }

    private fun follow(): Estimate {
        val p = unroll(ppg, detrend = true)
        val rms = sqrt(p.sumOf { it * it } / p.size)
        val a = Array(3) { unroll(ax[it], detrend = false) }
        val motion = sqrt(a.sumOf { axis -> axis.sumOf { it * it } / axis.size })
        val moving = motion >= MOVING_G
        // too small to be blood (the firmware's heartbeat proof, here as the signal's spread): no finger
        if (rms < MIN_RMS && !moving) { track = null; heldS = 0; return Estimate(null, 0f, false, false, null) }

        val spec = spectrum(p)
        var rhythm: Int? = null
        if (moving) {
            val acc = DoubleArray(grid)
            for (axis in a) { val s = spectrum(axis); for (f in 0 until grid) acc[f] += s[f] }
            val top = acc.max()
            if (top > 0) {
                val peak = acc.indices.maxByOrNull { acc[it] }!!
                rhythm = LO + peak
                for (f in 0 until grid) {
                    // the widest of the neighbours: the two sensors' clocks are not quite in step
                    var m = 0.0
                    for (k in maxOf(0, f - 3)..minOf(grid - 1, f + 3)) m = maxOf(m, acc[k] / top)
                    val cut = minOf(1.0, m.pow(0.25) * 1.1)
                    spec[f] *= (1 - cut) * (1 - cut)
                }
                // the strongest rhythm's multiples reach the pulse signal even where the accelerometer barely shows them
                for (k in 2..4) {
                    val c = (LO + peak) * k - LO
                    for (f in maxOf(0, c - NOTCH)..minOf(grid - 1, c + NOTCH)) spec[f] *= 0.1
                }
            }
        }

        val total = spec.sum()
        if (total <= 0) return hold(moving, rhythm)
        val t = track
        val best = if (t == null) spec.indices.maxByOrNull { spec[it] }!! else {
            val sigma = minOf(40.0, 10.0 + 2.0 * heldS)
            spec.indices.maxByOrNull { f -> val d = LO + f - t; spec[f] * exp(-d * d / (2 * sigma * sigma)) }!!
        }
        // A still hand has nothing to hide the pulse: when the strongest rhythm of all is clean and far from the value
        // followed, the value followed was wrong (27 Dec: it held 59 while a still hand showed 163). Take the clean one.
        if (t != null && !moving && rms >= MIN_RMS) {
            val top = spec.indices.maxByOrNull { spec[it] }!!
            var around = 0.0
            for (f in maxOf(0, top - 8)..minOf(grid - 1, top + 8)) around += spec[f]
            if (abs(LO + top - t) > STILL_FAR && top != 0 && top != grid - 1 && around / total >= STILL_CLEAN) {
                if (++stillRivalS >= STILL_RIVAL_S) { track = LO + top.toDouble(); heldS = 0; stillRivalS = 0
                    return Estimate(LO + top, (around / total).toFloat(), false, false, null) }
            } else stillRivalS = 0
        } else stillRivalS = 0
        var near = 0.0
        for (f in maxOf(0, best - 8)..minOf(grid - 1, best + 8)) near += spec[f]
        val quality = (near / total).toFloat()
        // a peak at the edge of the range is the slope of something outside it
        val edge = best == 0 || best == grid - 1
        // what is left at that rhythm must itself be as big as blood: a swing with no finger in the ring leaves only noise
        val big = spec[best] >= PEAK_SHARE * MIN_RMS * MIN_RMS * p.size * p.size / 8.0
        val ok = !edge && big && if (t == null) quality >= (if (moving) ACQUIRE_MOVING else ACQUIRE_STILL) && (rms >= MIN_RMS)
                 else spec[best] >= FOLLOW_MIN * spec.max()
        if (!ok) return hold(moving, rhythm)
        val bpm = LO + best.toDouble()
        val next = if (t == null) bpm else t + (bpm - t).coerceIn(-MAX_STEP, MAX_STEP)
        track = next; heldS = 0
        return Estimate(next.roundToInt(), quality, moving, false, rhythm)
    }

    private fun hold(moving: Boolean, rhythm: Int?): Estimate {
        val t = track ?: return Estimate(null, 0f, moving, false, rhythm)
        if (++heldS > HOLD_MAX_S) { track = null; heldS = 0; return Estimate(null, 0f, moving, false, rhythm) }
        return Estimate(t.roundToInt(), 0f, moving, true, rhythm)
    }

    companion object {
        const val WINDOW_S = 8
        const val MIN_S = 6
        const val LO = 40
        const val HI = 210
        /** The pulse signal's spread (raw counts, less its drift) under which there is no finger: a warm still finger gives about 350, a desk under 100. */
        const val MIN_RMS = 110.0
        /** The accelerometer's spread (g, the three axes together) from which the hand counts as moving. */
        const val MOVING_G = 0.08
        const val NOTCH = 4
        const val ACQUIRE_STILL = 0.25f
        const val ACQUIRE_MOVING = 0.35f
        const val FOLLOW_MIN = 0.4
        /** The share of a just-big-enough pulse's strength (a steady wave of [MIN_RMS]) that the chosen rhythm must keep after the cuts. */
        const val PEAK_SHARE = 0.4
        /** Beats a minute the value may move in a second. */
        const val MAX_STEP = 5.0
        const val HOLD_MAX_S = 20
        const val SURE_STILL = 0.5f
        const val SURE_MOVING = 0.7f
        const val SURE_KEEP_S = 60
        /** Arrivals this far (ms) ahead of the samples' own clock mean samples were lost; a silence over [LOST_RESET_MS] starts afresh. */
        const val GAP_MS = 250.0
        const val LOST_RESET_MS = 3000.0
        /** On a still hand: a rhythm this far from the value followed, holding this share of the signal, for this many seconds, replaces it. */
        const val STILL_FAR = 15
        const val STILL_CLEAN = 0.5
        const val STILL_RIVAL_S = 3
    }
}
