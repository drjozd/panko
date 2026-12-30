package panko.app.ring

import kotlinx.coroutines.flow.MutableStateFlow
import panko.core.Vec3
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Developer › Ring position: where gravity points in the ring, live, to see whether "lying flat and still" can tell
 * a ring on a table from a ring on a finger. A test screen only: nothing here decides anything yet.
 */
object RingPosition {
    /** What the screen shows; null until the first sample. */
    data class Look(val x: Double, val y: Double, val z: Double, val still: Boolean, val spread: Double, val samples: Int) {
        val g: Double get() = sqrt(x * x + y * y + z * z)
        /** 0 = x, 1 = y, 2 = z: the axis gravity runs along most. */
        val mainAxis: Int get() = listOf(abs(x), abs(y), abs(z)).let { a -> a.indexOf(a.max()) }
        /** Degrees between [axis] and the vertical (0 = that axis points straight up or down). */
        fun tilt(axis: Int): Double = Math.toDegrees(acos((abs(listOf(x, y, z)[axis]) / g.coerceAtLeast(1e-6)).coerceIn(0.0, 1.0)))
    }

    val look = MutableStateFlow<Look?>(null)
    /** The axis through the ring's hole, learned by "This is flat" (0..2), or -1. */
    val flatAxis = MutableStateFlow(-1)

    const val FLAT_MAX_TILT = 12.0      // degrees off vertical that still counts as lying flat
    // g: the most any axis may wander over the last two seconds. The stream counts in steps of about 0.016 g and a ring
    // on a table read 0.016-0.023 (25 Dec), so the limit sits two steps above that noise.
    const val STILL_MAX_SPREAD = 0.04
    private const val WINDOW_MS = 2_000L

    private val recent = ArrayDeque<Pair<Long, Vec3>>()
    private var lastPublish = 0L

    @Synchronized fun onSample(a: Vec3, t: Long) {
        recent.addLast(t to a)
        while (recent.isNotEmpty() && t - recent.first().first > WINDOW_MS) recent.removeFirst()
        if (t - lastPublish < 150) return
        lastPublish = t
        val n = recent.size
        val mx = recent.sumOf { it.second.x } / n; val my = recent.sumOf { it.second.y } / n; val mz = recent.sumOf { it.second.z } / n
        val spread = maxOf(recent.maxOf { it.second.x } - recent.minOf { it.second.x }, recent.maxOf { it.second.y } - recent.minOf { it.second.y },
            recent.maxOf { it.second.z } - recent.minOf { it.second.z })
        look.value = Look(mx, my, mz, n >= 5 && spread <= STILL_MAX_SPREAD, spread, n)
    }

    @Synchronized fun clear() { recent.clear(); look.value = null }
}
