package panko.app.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import panko.core.DayShape
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The water in [DayRing]: one closed band of it all the way round, stepped as a damped wave. A finger lifts it, letting
 * go sends waves off both ways, and tilting the phone makes it slosh. Heights are in ring units (about a dp). The
 * waves only move the drawing: how thick the ring is at each place, [body], is always the measurement ([DayShape]).
 */
class RingWater {
    internal val h = FloatArray(N)
    private val v = FloatArray(N)
    /** How thick the ring is drawn now, on its way to [target] on a spring; 1 is a full day. */
    internal val body = FloatArray(N)
    private val speed = FloatArray(N)
    internal val target = FloatArray(N)
    /** The swell that never stops, worked out once a frame. */
    private val swell = FloatArray(N)

    /** Seconds the water has run; the swell comes from this alone. */
    private var time = 0f
    /** Counts the frames, so a drawing that reads it is drawn again when the water has moved. */
    internal var frame by mutableLongStateOf(0L)
        private set
    /** Where a finger is: which part, and how far along it (0..1). */
    internal var finger: Pair<LoopPart, Float>? = null
    /** How the phone is being tilted or shaken, in m/s²: x to the right, y down the screen. */
    internal var pushX = 0f
    internal var pushY = 0f

    /** Moves the water on by [dt] seconds; a late frame slows it down instead of making it jump. */
    internal fun advance(dt: Float) {
        val d = dt.coerceIn(0f, MAX_FRAME)
        time += d
        val steps = (d / STEP).toInt() + 1
        repeat(steps) { step(d / steps) }
        for (i in 0 until N) {
            val a = i * TURN / N
            swell[i] = 1.8f * sin(3 * a - 1.3f * time) + 1.6f * sin(7 * a + 2 * time + 1) + 1.1f * sin(12 * a - 2.9f * time) + 0.6f * sin(19 * a + 3.8f * time)
        }
        frame++
    }

    /** Takes its shape at once, for a phone without animations. */
    internal fun settle() { target.copyInto(body); speed.fill(0f); frame++ }

    private fun step(dt: Float) {
        val on = finger?.let { index(it.first, it.second) }
        val fade = exp(-DAMPING * dt)
        for (i in 0 until N) {
            var pull = STIFF * (h[(i + N - 1) % N] + h[(i + 1) % N] - 2 * h[i]) - RETURN * h[i]
            if (pushX != 0f || pushY != 0f) pull += SLOSH * (pushX * COS[i] + pushY * SIN[i])
            if (on != null) {
                var d = abs(i - on); d = min(d, N - d)
                if (d < 20f) { val near = exp(-d * d / 40f); pull += PRESS * near * (LIFT * near - h[i]) }
            }
            v[i] = (v[i] + pull * dt) * fade
        }
        // short, sharp waves die first, as they do in water; and none of it is made or lost
        val first = v[0]
        var before = v[N - 1]; var mean = 0f
        for (i in 0 until N) {
            val here = v[i]
            v[i] = here + THICK * (before + (if (i < N - 1) v[i + 1] else first) - 2 * here)
            before = here
            h[i] += v[i] * dt
            mean += h[i]
        }
        mean /= N
        for (i in 0 until N) {
            h[i] = (h[i] - mean).coerceIn(-LIMIT, LIMIT)
            speed[i] += ((target[i] - body[i]) * 30f - speed[i] * 7f) * dt
            val was = body[i]
            body[i] = max(0f, was + speed[i] * dt)
            // water running in makes waves of its own
            v[i] += (body[i] - was) * 30f
        }
    }

    /** Something falls into [part] at [x] (0..1); [strength] is about how high the first wave stands. */
    internal fun splash(part: LoopPart, x: Float, strength: Float) {
        val at = index(part, x)
        for (i in 0 until N) { var d = abs(i - at); d = min(d, N - d); v[i] += strength * 9f * exp(-d * d / 18f) }
    }

    /** How far the surface stands above its rest at cell [i], [lag] cells further on for the paler water behind. */
    internal fun at(i: Int, lag: Int = 0): Float { val q = (i + lag) % N; return h[q] + swell[q] }

    /** The highest wave right now, without the swell; for tests. */
    internal fun height(): Float = h.maxOf { abs(it) }

    internal companion object {
        /** Cells round the ring, clockwise from the top. */
        const val N = 3 * DayShape.CELLS
        const val TURN = (2 * PI).toFloat()
        /** Each part is a third of the ring; the first begins at the top. */
        const val SPAN = TURN / 3
        val START = LoopPart.entries.associateWith { -TURN / 4 + it.ordinal * SPAN }
        val COS = FloatArray(N) { cos(-TURN / 4 + (it + 0.5f) / N * TURN) }
        val SIN = FloatArray(N) { sin(-TURN / 4 + (it + 0.5f) / N * TURN) }
        fun index(part: LoopPart, x: Float): Float = (part.ordinal + x.coerceIn(0f, 1f)) * DayShape.CELLS
        const val STEP = 1f / 240
        const val MAX_FRAME = 1f / 25
        private const val STIFF = 1500f
        private const val DAMPING = 1.2f
        private const val RETURN = 6f
        private const val THICK = 0.05f
        private const val PRESS = 230f
        private const val LIFT = 15f
        private const val SLOSH = 24f
        private const val LIMIT = 15f
    }
}
