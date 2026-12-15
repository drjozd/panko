package panko.core

import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt

/**
 * Energy through the day: a predicted alertness curve, and a live level on top of it. Both are estimates.
 *
 * The curve is the classic two-process picture of alertness. Sleep pressure builds from the moment you wake (fast
 * at first, then slower), and a body-clock wave anchored on the middle of your usual sleep lifts and lowers you:
 * up through the morning, a dip early in the afternoon, a second lift in the early evening, then the slide toward
 * sleep. Sleep grogginess weighs on the first hour. Sleep debt lowers the whole curve.
 *
 * The live level ([gauge]) starts at the morning's Ready score and moves in 10-minute blocks: a little drain for
 * being awake, more for heart rate well above resting, steps and tense still minutes; a charge for calm still rest
 * and naps. The weights are a first guess, not fitted to anyone.
 */
object EnergyCurve {
    const val STEP_S = 15 * 60L
    /** How long the curve runs after waking. */
    const val SPAN_H = 18
    /** At this much sleep debt (minutes) the curve sits [DEBT_MAX_CUT] lower. */
    const val DEBT_FULL_MIN = 300
    const val DEBT_MAX_CUT = 0.3

    // the shape (hours); tuned so a 03:30 sleep midpoint and a 07:00 wake give a peak near 09:45, a dip near 14:00
    // and a second lift near 18:15
    private const val CIRC_AMP = 0.35
    private const val CIRC_PEAK_H = 12.0
    private const val HARM_AMP = 0.2
    private const val HARM_PEAK_H = 4.5
    private const val PRESSURE_TAU_H = 18.2
    private const val INERTIA = 0.35
    private const val INERTIA_TAU_H = 0.75

    data class Point(val utc: Long, val level: Int)

    data class Prediction(
        val points: List<Point>,
        /** Best focus: the morning high. */
        val peakUtc: Long,
        /** The early-afternoon low. */
        val dipUtc: Long,
        /** Time to start winding down: the evening slide has fallen clearly below the afternoon dip. */
        val windDownUtc: Long,
        val debtMin: Int,
    ) {
        fun levelAt(utc: Long): Int? = points.lastOrNull { it.utc <= utc }?.level
    }

    /** Raw alertness (unscaled) [hoursAwake] after waking, at [hoursFromMidpoint] after the usual sleep midpoint. */
    internal fun alertness(hoursAwake: Double, hoursFromMidpoint: Double): Double {
        val h = ((hoursFromMidpoint % 24) + 24) % 24
        val circ = CIRC_AMP * cos(2 * PI * (h - CIRC_PEAK_H) / 24) + HARM_AMP * cos(2 * PI * (h - HARM_PEAK_H) / 12)
        val pressure = 1 - 0.8 * exp(-hoursAwake / PRESSURE_TAU_H)
        val inertia = INERTIA * exp(-hoursAwake / INERTIA_TAU_H)
        return circ - pressure - inertia
    }

    /** Raw alertness to 0–100: the morning high of a usual day is about 90. */
    private fun toLevel(raw: Double): Double = (90 + (raw + 0.17) * 100).coerceIn(0.0, 100.0)

    /**
     * The curve for a day woken at [wakeUtc], with the usual sleep midpoint at [midpointMin] (minutes after midnight,
     * e.g. [SleepHabits.BodyClock.midpointMin]) and [debtMin] minutes of sleep debt.
     */
    fun predict(wakeUtc: Long, midpointMin: Int, zone: ZoneId, debtMin: Int = 0): Prediction {
        val wakeLocal = Instant.ofEpochSecond(wakeUtc).atZone(zone)
        val wakeClockH = wakeLocal.hour + wakeLocal.minute / 60.0
        val scale = 1 - DEBT_MAX_CUT * debtMin.coerceIn(0, DEBT_FULL_MIN) / DEBT_FULL_MIN.toDouble()
        val n = (SPAN_H * 3600 / STEP_S).toInt()
        val raw = (0..n).map { i ->
            val awakeH = i * STEP_S / 3600.0
            toLevel(alertness(awakeH, wakeClockH + awakeH - midpointMin / 60.0))
        }
        val times = (0..n).map { wakeUtc + it * STEP_S }
        fun idx(h: Double) = (h * 3600 / STEP_S).toInt().coerceIn(0, n)
        val dip = (idx(4.0)..idx(10.0)).minBy { raw[it] }
        val peak = (idx(1.0)..dip).maxBy { raw[it] }
        val evening = (dip..minOf(n, dip + idx(8.0))).maxBy { raw[it] }
        val wind = (evening..n).firstOrNull { raw[it] < raw[dip] - 8 } ?: n
        return Prediction(times.indices.map { Point(times[it], (raw[it] * scale).roundToInt()) },
            times[peak], times[dip], times[wind], debtMin)
    }

    // ---- the live level --------------------------------------------------------------------------------

    const val BLOCK_S = 10 * 60L
    /** Drain per 10 minutes just for being awake: about 50 points over a quiet 16-hour day. */
    const val AWAKE_DRAIN = 0.5
    /** Per bpm of the block's heart rate above resting + [HR_FREE_BPM]. */
    const val HR_DRAIN_PER_BPM = 0.04
    const val HR_FREE_BPM = 10
    /** Per 1,000 steps in the block. */
    const val STEP_DRAIN = 1.2
    const val TENSE_DRAIN = 0.8
    const val CALM_CHARGE = 1.0
    const val NAP_CHARGE = 1.6
    /** Events shorter than this aren't listed. */
    const val MIN_EVENT_S = 20 * 60L

    enum class Kind(val label: String, val charges: Boolean) {
        ACTIVITY("Active", false), TENSE("Tense stretch", false), CALM("Calm rest", true), NAP("Nap", true)
    }

    data class Event(val kind: Kind, val fromUtc: Long, val toUtc: Long, val delta: Int)

    data class Gauge(val level: Int, val series: List<Point>, val events: List<Event>, val charged: Int, val drained: Int, val start: Int)

    /**
     * The live level from [startUtc] (waking) to [nowUtc], starting at [start] (the morning's Ready score).
     * [heartRate] and [steps] are epoch-second minutes. [tension] places still minutes as calm, steady or tense
     * (null: no calm or tension, only heart rate and steps). [stepsKnownUntilUtc]: the ring stores nothing for still
     * minutes, so stillness can only be told where the step history is in. [naps] = sleep ranges in the day.
     */
    fun gauge(
        startUtc: Long, nowUtc: Long, start: Int, restingHr: Int?, heartRate: Map<Long, Int>, steps: Map<Long, Int>,
        tension: DayTension.Baseline?, stepsKnownUntilUtc: Long, naps: List<LongRange> = emptyList(),
    ): Gauge {
        var level = start.toDouble().coerceIn(0.0, 100.0)
        val series = mutableListOf(Point(startUtc, level.roundToInt()))
        val still = if (tension == null) emptyMap()
            else DayTension.still(steps, heartRate.filterKeys { it < stepsKnownUntilUtc }, naps)
        data class Block(val from: Long, val kind: Kind?, val delta: Double)
        val blocks = mutableListOf<Block>()
        var charged = 0.0; var drained = 0.0
        var t = startUtc
        while (t + BLOCK_S <= nowUtc) {
            val end = t + BLOCK_S
            val inNap = naps.any { (t + BLOCK_S / 2) in it }
            val hr = heartRate.filterKeys { it in t until end }.values.filter { it in 30..220 }
            val stepSum = steps.filterKeys { it in t until end }.values.sum()
            var drain = AWAKE_DRAIN
            var charge = 0.0
            var kind: Kind? = null
            if (inNap) {
                drain = 0.0; charge = NAP_CHARGE; kind = Kind.NAP
            } else {
                if (restingHr != null && hr.isNotEmpty()) {
                    val above = hr.average() - restingHr - HR_FREE_BPM
                    if (above > 0) drain += above * HR_DRAIN_PER_BPM
                }
                if (stepSum > 0) drain += stepSum / 1000.0 * STEP_DRAIN
                if (stepSum >= 500) kind = Kind.ACTIVITY
                val blockStill = still.filterKeys { it in t until end }
                if (tension != null && kind == null && blockStill.size >= 2) {
                    val med = Stats.median(blockStill.values.map { it.toDouble() })!!
                    when {
                        med > tension.tenseAbove -> { drain += TENSE_DRAIN; kind = Kind.TENSE }
                        med <= tension.calmBelow -> { charge = CALM_CHARGE; drain = 0.0; kind = Kind.CALM }
                    }
                }
            }
            val delta = charge - drain
            if (delta > 0) charged += delta else drained -= delta
            level = (level + delta).coerceIn(0.0, 100.0)
            blocks += Block(t, kind, delta)
            series += Point(end, level.roundToInt())
            t = end
        }
        // runs of the same kind (allowing one odd block inside) become the labelled events
        val events = mutableListOf<Event>()
        var i = 0
        while (i < blocks.size) {
            val k = blocks[i].kind
            if (k == null) { i++; continue }
            var j = i
            while (j + 1 < blocks.size && (blocks[j + 1].kind == k || (blocks[j + 1].kind == null && j + 2 < blocks.size && blocks[j + 2].kind == k))) j++
            val from = blocks[i].from
            val to = blocks[j].from + BLOCK_S
            if (to - from >= MIN_EVENT_S) events += Event(k, from, to, blocks.subList(i, j + 1).sumOf { it.delta }.roundToInt())
            i = j + 1
        }
        return Gauge(level.roundToInt(), series, events, charged.roundToInt(), drained.roundToInt(), start)
    }
}
