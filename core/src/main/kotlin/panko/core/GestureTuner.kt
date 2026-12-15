package panko.core

import kotlin.math.roundToInt

/**
 * Fits the app-side gesture settings to a practice session (Gestures › Tuning › Practice): how far into a pose a tilt
 * must go ([PoseEngine.enterFrac], shown as "Tilt needed"), how long it must hold ([PoseEngine.settleMs], "Hold time")
 * and how close two knocks must be to count as a double ([doubleKnockMs]). The ring's own knock detection lives in
 * firmware and isn't changed here.
 *
 * Every proposal keeps a margin: the tilt threshold sits below what your weakest tries reached but clear of how far your
 * hand drifts at rest; the hold time is well under how long you held; the double-knock window covers your slowest
 * double with room to spare. Too few tries of a kind leave that setting as it is.
 */
object GestureTuner {
    data class Settings(val enterPct: Int, val settleMs: Int, val doubleKnockMs: Int)

    /** One pose try: readings as (ms since the try began, reach towards the target, 0–1). */
    data class PoseTry(val target: PoseEngine.Pose, val samples: List<Pair<Long, Double>>, val hit: Boolean)

    data class Proposal(val settings: Settings, val notes: List<String>) {
        fun changes(from: Settings): Boolean = settings != from
    }

    const val MIN_POSE_TRIES = 4
    const val MIN_DOUBLES = 3
    private const val REACH_MARGIN = 0.07
    private const val REST_MARGIN = 0.08

    /**
     * How far [a] has gone from rest towards [target], the way [PoseEngine.classify] measures it: the angle from rest
     * over the angle from rest plus the angle to the target. 0 when [target] isn't the nearest pose (another pose would
     * win) or isn't calibrated.
     */
    fun reach(poses: Map<PoseEngine.Pose, Vec3>, a: Vec3, target: PoseEngine.Pose): Double {
        val neutral = poses[PoseEngine.Pose.NEUTRAL] ?: return 0.0
        val t = poses[target] ?: return 0.0
        val u = a.unit()
        val toTarget = u.angleDeg(t)
        val nearest = poses.filterKeys { it != PoseEngine.Pose.NEUTRAL }.minByOrNull { u.angleDeg(it.value) }?.key
        if (nearest != target) return 0.0
        val aN = u.angleDeg(neutral)
        return aN / (aN + toTarget + 1e-9)
    }

    /** The farthest any reading at rest went towards any pose: how much the threshold must clear. */
    fun restReach(poses: Map<PoseEngine.Pose, Vec3>, rest: List<Vec3>): List<Double> = rest.map { a ->
        PoseEngine.Pose.values().filter { it != PoseEngine.Pose.NEUTRAL }.maxOf { reach(poses, a, it) }
    }

    /** The longest unbroken stretch (ms) with reach at or above [threshold]. */
    fun heldMs(samples: List<Pair<Long, Double>>, threshold: Double): Long {
        var best = 0L; var start = -1L; var last = 0L
        for ((t, r) in samples) {
            if (r >= threshold) { if (start < 0) start = t; last = t; best = maxOf(best, last - start) }
            else start = -1
        }
        return best
    }

    fun propose(current: Settings, tries: List<PoseTry>, rest: List<Double>, doubleGaps: List<Long>): Proposal {
        val notes = mutableListOf<String>()
        var enter = current.enterPct
        var settle = current.settleMs
        var window = current.doubleKnockMs

        val peaks = tries.map { t -> t.samples.maxOfOrNull { it.second } ?: 0.0 }.filter { it > 0.0 }
        if (peaks.size >= MIN_POSE_TRIES) {
            val weak = quantile(peaks, 0.25)
            val floor = if (rest.isEmpty()) 0.25 else quantile(rest, 0.95) + REST_MARGIN
            var want = weak - REACH_MARGIN
            if (want < floor) {
                want = floor
                notes += "Your tilts and your hand at rest are close together; a firmer tilt, or recalibrating, would help."
            }
            enter = (want * 100).roundToInt().coerceIn(25, 80)
            // a pose that never got near isn't fixed by a threshold
            tries.groupBy { it.target }.forEach { (pose, ts) ->
                if (ts.none { it.hit } && ts.all { (it.samples.maxOfOrNull { s -> s.second } ?: 0.0) < enter / 100.0 })
                    notes += "${pose.name.lowercase().replaceFirstChar { it.uppercase() }} never reached the threshold; recalibrating that pose may help."
            }
            // hold: well under how long you held the tries that got there
            val holds = tries.map { heldMs(it.samples, enter / 100.0) }.filter { it > 0 }
            if (holds.size >= MIN_POSE_TRIES) {
                val q = quantile(holds.map { it.toDouble() }, 0.25)
                settle = (((q * 0.4) / 10).roundToInt() * 10).coerceIn(60, 400)
            }
        } else notes += "Not enough pose tries to change the tilt or hold settings."

        if (doubleGaps.size >= MIN_DOUBLES) {
            val slow = doubleGaps.max().toDouble()
            window = (((slow * 1.25 + 50) / 50).roundToInt() * 50).coerceIn(300, 900)
            if (slow > 900) notes += "Some doubles were slower than any window Panko allows (0.9 s); try two quicker knocks."
        } else notes += "Not enough double knocks to change the double-knock window."

        return Proposal(Settings(enter, settle, window), notes)
    }

    /** Linear-interpolated quantile, [q] in 0–1. */
    fun quantile(values: List<Double>, q: Double): Double {
        require(values.isNotEmpty())
        val s = values.sorted()
        val pos = q * (s.size - 1)
        val i = pos.toInt(); val f = pos - i
        return if (i + 1 < s.size) s[i] * (1 - f) + s[i + 1] * f else s[i]
    }
}
