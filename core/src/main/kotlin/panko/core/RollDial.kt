package panko.core

import kotlin.math.abs
import kotlin.math.atan2

/**
 * Grab and dial: a knock with the hand level "grabs" a knob, and turning the forearm (roll) turns it. Pure logic on
 * the accelerometer stream; the app decides what one step does (volume, remote volume, a short scroll).
 *
 * The roll angle is read from the gravity vector: the axis is the one that turns the hand from level towards the
 * calibrated "tilt right" pose, so a roll to the right counts up whatever way the ring sits on the finger.
 *
 * - Every [stepDeg] from the grab angle is one zone; moving into a zone further out sends one step at once.
 * - Held in a zone, the step repeats every [repeatMs] divided by the zone (two zones out repeats twice as fast).
 * - Zone edges have [hysteresisDeg] so a hand on the edge doesn't flicker.
 * - Back in zone 0 (within a zone of the grab angle) for [releaseMs] (after at least one step) releases.
 * - No step within [decideMs] of the grab releases as [Release.UNUSED]: the knock was just a knock. Keep it within
 *   about 100 ms of the double-knock window, so the knock's own action isn't late. The app calls [tick] from a timer
 *   too, so this happens even when samples stall or are all movement.
 * - No step for [idleMs] after the last one releases as [Release.IDLE] (stalled stream, a hand that keeps moving).
 * - Readings outside 0.7–1.35 g are movement, not a pose, and are skipped.
 */
class RollDial(
    val stepDeg: Double = 15.0,
    val hysteresisDeg: Double = 3.0,
    val repeatMs: Long = 400,
    val releaseMs: Long = 600,
    val decideMs: Long = 700,
    val idleMs: Long = 3_000,
    val maxHoldMs: Long = 60_000,
) {
    enum class Release { NEUTRAL, UNUSED, KNOCK, TIMEOUT, IDLE }

    /** What one sample did: [steps] to send (positive = up), and why it let go if it did. */
    data class Out(val steps: Int = 0, val released: Release? = null)

    var held = false; private set
    /** Steps sent since the grab. */
    var stepsSent = 0; private set
    /** The current zone (0 = at the grab angle), and the last angle seen, for a live readout. */
    var zone = 0; private set
    var angleDeg = 0.0; private set

    private var ref = Vec3(0.0, 0.0, 1.0)
    private var axis = Vec3(1.0, 0.0, 0.0)
    private var grabAt = 0L
    private var lastStepAt = 0L
    private var neutralSince = -1L

    /**
     * Grabs at [gravity] (the hand now). [right] is the calibrated tilt-right pose (from the same session), used to
     * find the roll axis; without it the ring's own x axis stands in.
     */
    fun grab(gravity: Vec3, right: Vec3?, t: Long) {
        axis = rollAxis(gravity, right)
        ref = gravity.unit()
        held = true; stepsSent = 0; zone = 0; angleDeg = 0.0
        grabAt = t; lastStepAt = t; neutralSince = -1L
    }

    /** Lets go (a second knock, gesture control off, the link dropped). */
    fun release(): Out { val was = held; held = false; zone = 0; return Out(released = if (was) Release.KNOCK else null) }

    fun onSample(a: Vec3, t: Long): Out {
        if (!held) return Out()
        val due = tick(t)
        if (due.released != null) return due
        val g = a.norm()
        if (g !in 0.7..1.35) return Out()
        val angle = rollDeg(ref, axis, a)
        angleDeg = angle
        val before = zone
        zone = nextZone(zone, angle)
        var steps = 0
        if (zone != before && abs(zone) > 0 && (abs(zone) > abs(before) || zone * before < 0)) {
            steps = if (zone > 0) 1 else -1; lastStepAt = t
        } else if (zone != 0 && t - lastStepAt >= repeatMs / abs(zone)) {
            steps = if (zone > 0) 1 else -1; lastStepAt = t
        }
        if (zone != before && zone == 0) lastStepAt = t
        stepsSent += abs(steps)
        if (stepsSent > 0 && zone == 0) {
            if (neutralSince < 0) neutralSince = t
            if (t - neutralSince >= releaseMs) { held = false; return Out(steps, Release.NEUTRAL) }
        } else neutralSince = -1L
        return Out(steps)
    }

    /**
     * The time-based releases, without a sample: held too long, no step within [decideMs] of the grab ([Release.UNUSED]),
     * or no step for [idleMs] since the last. [onSample] checks these first; the app also calls it from a timer.
     */
    fun tick(t: Long): Out {
        if (!held) return Out()
        val why = when {
            t - grabAt > maxHoldMs -> Release.TIMEOUT
            stepsSent == 0 && t - grabAt >= decideMs -> Release.UNUSED
            stepsSent > 0 && t - lastStepAt >= idleMs -> Release.IDLE
            else -> null
        } ?: return Out()
        held = false; zone = 0
        return Out(released = why)
    }

    /** Zones with a little give at each edge: z > 0 spans [z·step, (z+1)·step), zone 0 spans (−step, step). */
    internal fun nextZone(z: Int, angle: Double): Int {
        var zz = z
        val h = hysteresisDeg
        var guard = 0
        while (guard++ < 50) {
            val up = if (zz >= 0) (zz + 1) * stepDeg else zz * stepDeg
            val down = when { zz > 0 -> zz * stepDeg; zz == 0 -> -stepDeg; else -> (zz - 1) * stepDeg }
            when {
                angle >= up + h -> zz++
                angle <= down - h -> zz--
                else -> return zz
            }
        }
        return zz
    }

    companion object {
        /** The roll axis: perpendicular to gravity at rest and to the way it moves towards [right]. */
        fun rollAxis(rest: Vec3, right: Vec3?): Vec3 {
            val n = rest.unit()
            val r = right?.unit()
            if (r != null) {
                val k = n.cross(r)
                if (k.norm() > 0.1) return k.unit()   // the tilt-right pose is at least ~6° from rest
            }
            // no usable pose: the ring's x axis, made perpendicular to gravity
            val x = Vec3(1.0, 0.0, 0.0)
            val p = x - n * x.dot(n)
            return if (p.norm() > 0.1) p.unit() else Vec3(0.0, 1.0, 0.0).let { (it - n * it.dot(n)).unit() }
        }

        /** Signed angle (degrees) of [g] about [axis] from [ref], both projected onto the plane across the axis. */
        fun rollDeg(ref: Vec3, axis: Vec3, g: Vec3): Double {
            val k = axis.unit()
            val r = (ref - k * ref.dot(k)).unit()
            val p = g - k * g.dot(k)
            if (p.norm() < 1e-6) return 0.0
            return Math.toDegrees(atan2(k.dot(r.cross(p)), r.dot(p)))
        }
    }
}
