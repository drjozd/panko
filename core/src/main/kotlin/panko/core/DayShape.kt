package panko.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What shapes the ring on Today. The ring is a day in three equal parts, clockwise from the top: last night's sleep,
 * the heart through that night, and steps from 6 in the morning to midnight. Each part is [CELLS] thicknesses in the
 * order things happened: 1 is a full day's worth, 0 is nothing, [UNKNOWN] is not measured. A good day is a whole,
 * thick, even ring; a thin stretch or a notch is where something was missing.
 *
 * These are rules for a drawing, chosen to be easy to read. They aren't a score, and no study stands behind the numbers.
 */
object DayShape {
    const val CELLS = 40
    /** Nothing was measured: drawn as an opening in the ring, so it never looks like a bad day. */
    const val UNKNOWN = Float.NaN
    /** More than full is a little thicker, but only this much. */
    const val MOST = 1.12f

    /** [heartDelta]: the night's heart rate against your usual, in bpm; null until there are enough nights. */
    class Shape(val sleep: FloatArray, val heart: FloatArray, val steps: FloatArray, val heartDelta: Int?)

    val none: FloatArray get() = FloatArray(CELLS) { UNKNOWN }

    // ---- sleep

    /** What is left of the thickness where you were up. */
    private const val NOTCH = 0.45f
    /** Minutes either side of a wake-up that belong to its notch. */
    private const val NOTCH_PAD_MIN = 2

    /** Hours asleep against [needMin] set the thickness; each wake-up of [SleepScorer.LONG_WAKE_MIN] minutes or more cuts a notch where it happened. */
    fun sleep(asleepMin: Int, needMin: Int, stages: IntArray): FloatArray {
        if (stages.isEmpty()) return none
        val level = min(MOST, asleepMin / needMin.coerceAtLeast(1).toFloat())
        val up = BooleanArray(stages.size)
        for ((from, to) in SleepScorer.longWakes(stages)) for (m in max(0, from - NOTCH_PAD_MIN) until min(stages.size, to + NOTCH_PAD_MIN)) up[m] = true
        return FloatArray(CELLS) { i ->
            val a = i * stages.size / CELLS; val b = max(a + 1, (i + 1) * stages.size / CELLS)
            val awake = (a until b).count { up[it] } / (b - a).toFloat()
            level * (1 - (1 - NOTCH) * awake)
        }
    }

    // ---- heart

    /** One value of a night's [curve] every this many minutes. */
    const val CURVE_STEP_MIN = 10
    private const val CURVE_HALF_MIN = 30
    /** Nights needed at a point of the night before it has a usual. */
    const val MIN_NIGHTS = 5
    /** Each beat a minute above your usual takes this much off, down to [HEART_LEAST]. */
    const val PER_BEAT = 0.06f
    private const val HEART_LEAST = 0.22f
    private const val PER_BEAT_BELOW = 0.012f

    /** The heart rate every [CURVE_STEP_MIN] minutes from falling asleep: the median of the hour around it, null without two readings in it. */
    fun curve(onsetUtc: Long, wakeUtc: Long, heartRate: Map<Long, Int>): List<Double?> {
        val sorted = heartRate.entries.filter { it.key in onsetUtc..wakeUtc }.sortedBy { it.key }
        return (onsetUtc until wakeUtc step CURVE_STEP_MIN * 60L).map { t ->
            sorted.filter { kotlin.math.abs(it.key - t) <= CURVE_HALF_MIN * 60 }.map { it.value.toDouble() }.takeIf { it.size >= 2 }?.let { Stats.median(it) }
        }
    }

    /**
     * Last night's [night] curve against the median of the nights [before] at the same time after falling asleep: at
     * your usual or calmer is full. A night longer than most is held against the last usual there is.
     */
    fun heart(night: List<Double?>, before: List<List<Double?>>): Pair<FloatArray, Int?> {
        var last: Double? = null
        val delta = night.indices.map { k ->
            val v = before.mapNotNull { it.getOrNull(k) }
            if (v.size >= MIN_NIGHTS) last = Stats.median(v)
            last?.let { u -> night[k]?.minus(u) }
        }
        val known = delta.filterNotNull()
        if (known.isEmpty()) return none to null
        val cells = FloatArray(CELLS) { i ->
            val d = delta[i * delta.size / CELLS]?.toFloat()
            when {
                d == null -> UNKNOWN
                d > 0 -> max(HEART_LEAST, 1 - PER_BEAT * d)
                else -> min(MOST, 1 - PER_BEAT_BELOW * d)
            }
        }
        return cells to known.average().roundToInt()
    }

    // ---- steps

    const val STEPS_FROM_H = 6
    private const val STEPS_HOURS = 24 - STEPS_FROM_H
    /** Steps in an hour that count as moving through all of it. */
    const val HOUR_FULL = 500f

    /**
     * The share of today's goal sets the thickness; hours with [HOUR_FULL] steps get all of it, hours you sat get half.
     * [hour] is the time now (13.5 is half past one): later hours are 0, still to come. [goal] null, on a rest day,
     * asks for nothing: the hours gone by are full. [hourly] null, no minutes from the ring: an even band.
     */
    fun steps(steps: Int, goal: Int?, hourly: IntArray?, hour: Float): FloatArray {
        val level = if (goal == null) 1f else min(MOST, steps / goal.coerceAtLeast(1).toFloat())
        val lived = (STEPS_FROM_H until 24).count { it < hour }
        val busy = FloatArray(lived) { i ->
            val h = i + STEPS_FROM_H
            // the hour you're in counts by its pace so far
            val part = (hour - h).coerceIn(0.25f, 1f)
            min(1f, (hourly?.getOrNull(h) ?: 0) / (HOUR_FULL * part))
        }
        val even = FloatArray(lived) { i -> (busy[max(0, i - 1)] + 2 * busy[i] + busy[min(lived - 1, i + 1)]) / 4 }
        return FloatArray(CELLS) { i ->
            val x = i * STEPS_HOURS / CELLS.toFloat()
            when {
                x + STEPS_FROM_H >= hour -> 0f
                goal == null || hourly == null -> level
                else -> level * (0.5f + 0.5f * even[x.toInt()])
            }
        }
    }
}
