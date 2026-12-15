package panko.core

import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Whether the ring sits on its charger.
 *
 * The ring's charge flag (`0b` reply byte 2, pushed by the ring whenever it changes) comes from the charger chip's
 * charge-status pin (P0_7, read every second at 0x07fc0b44). The pin is on only while current flows: from the moment
 * the ring goes in the case until about half an hour after 100%, plus short top-ups later. A full ring in its case
 * therefore reports exactly what a ring taken off the charger reports. So a flag that drops at [FULL]% or more means
 * "charged, still in the case" ([State.DOCKED]) until something shows the ring was picked up: steps, a knock, the
 * battery running down, or the accelerometer moving away from how it lay in the case.
 */
class ChargeTracker(state: State = State.OFF, ref: Vec3? = null) {
    enum class State { OFF, CHARGING, DOCKED }

    var state: State = state; private set
    /** Gravity as the ring lay in the case (first still probe after docking). */
    var ref: Vec3? = ref; private set

    /** When this charge reached [FULL]% (ms, any monotonic clock); null if unknown. */
    private var fullAtMs: Long? = null
    /** This charge is the case topping up a ring that was already docked. */
    private var topUp = false

    /**
     * A battery report at [nowMs]. Returns true if the state changed. The charger runs on for at least ~17 minutes
     * after 100% (19 Oct–20 Nov logs), so a flag that drops sooner means the ring was taken out.
     */
    fun onBattery(percent: Int, flag: Boolean, nowMs: Long = 0L): Boolean {
        val before = state
        if (flag && before != State.CHARGING) { topUp = before == State.DOCKED; fullAtMs = null }
        if (flag && percent >= FULL && fullAtMs == null) fullAtMs = nowMs
        val chargerFinished = topUp || fullAtMs?.let { nowMs - it >= FINISH_MIN_MS } == true
        state = when {
            flag -> State.CHARGING
            state == State.CHARGING && percent >= FULL && chargerFinished -> State.DOCKED
            state == State.DOCKED && percent > FULL - DRAIN -> State.DOCKED
            else -> State.OFF
        }
        if (state != State.DOCKED) ref = null
        return state != before
    }

    /** Steps, a knock, a heart rate: someone has the ring. Returns true if that ended [State.DOCKED]. */
    fun pickedUp(): Boolean {
        if (state != State.DOCKED) return false
        state = State.OFF; ref = null
        return true
    }

    /**
     * A few accelerometer samples (in g) taken while docked. The first still set becomes the case's resting
     * position; afterwards a jiggle or a turn of more than [TURN_DEG] means the ring left the case.
     * Returns true if that ended [State.DOCKED].
     */
    fun onProbe(samples: List<Vec3>): Boolean {
        if (state != State.DOCKED || samples.size < MIN_SAMPLES) return false
        val n = samples.size.toDouble()
        val mean = Vec3(samples.sumOf { it.x } / n, samples.sumOf { it.y } / n, samples.sumOf { it.z } / n)
        val jiggle = samples.maxOf { dist(it, mean) }
        if (jiggle > JIGGLE_G) return pickedUp()
        val r = ref ?: run { ref = mean; return false }
        return if (angleDeg(r, mean) > TURN_DEG) pickedUp() else false
    }

    /** `D:x,y,z`, `D`, `C` or empty. */
    fun encode(): String = when (state) {
        State.OFF -> ""
        State.CHARGING -> "C"
        State.DOCKED -> "D" + (ref?.let { ":${it.x},${it.y},${it.z}" } ?: "")
    }

    companion object {
        /** The flag dropping at this or more is the charger finishing, not the ring leaving it. */
        const val FULL = 99
        /** A flag drop sooner than this after reaching [FULL]% is the ring being taken out. */
        const val FINISH_MIN_MS = 10 * 60_000L
        /** A docked ring is topped up again before it drains this far; further down it's been off the charger a while. */
        const val DRAIN = 3
        const val JIGGLE_G = 0.06
        const val TURN_DEG = 12.0
        const val MIN_SAMPLES = 3

        fun decode(s: String?): ChargeTracker = when {
            s == null || s.isEmpty() -> ChargeTracker()
            s == "C" -> ChargeTracker(State.CHARGING)
            s.startsWith("D") -> ChargeTracker(State.DOCKED, s.substringAfter(':', "").split(',').mapNotNull { it.toDoubleOrNull() }
                .takeIf { it.size == 3 }?.let { Vec3(it[0], it[1], it[2]) })
            else -> ChargeTracker()
        }

        private fun dist(a: Vec3, b: Vec3) = sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y) + (a.z - b.z) * (a.z - b.z))
        private fun angleDeg(a: Vec3, b: Vec3): Double {
            val na = sqrt(a.x * a.x + a.y * a.y + a.z * a.z); val nb = sqrt(b.x * b.x + b.y * b.y + b.z * b.z)
            if (na == 0.0 || nb == 0.0) return 0.0
            return Math.toDegrees(acos(((a.x * b.x + a.y * b.y + a.z * b.z) / (na * nb)).coerceIn(-1.0, 1.0)))
        }
    }
}
