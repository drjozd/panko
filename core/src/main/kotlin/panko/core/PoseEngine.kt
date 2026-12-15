package panko.core

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun norm() = sqrt(dot(this))
    fun unit(): Vec3 { val n = norm(); return if (n < 1e-9) this else this * (1.0 / n) }
    fun angleDeg(o: Vec3): Double = Math.toDegrees(acos((unit().dot(o.unit())).coerceIn(-1.0, 1.0)))

    /** Rodrigues rotation about unit axis k by angle a (radians). */
    fun rotate(k: Vec3, a: Double): Vec3 = this * cos(a) + k.cross(this) * sin(a) + k * (k.dot(this) * (1 - cos(a)))

    companion object {
        /** Minimal rotation taking unit vector a onto unit vector b, applied to v. */
        fun alignRotate(v: Vec3, a: Vec3, b: Vec3): Vec3 {
            val au = a.unit(); val bu = b.unit()
            val axis = au.cross(bu)
            val s = axis.norm()
            if (s < 1e-9) return v
            val angle = acos(au.dot(bu).coerceIn(-1.0, 1.0))
            return v.rotate(axis * (1.0 / s), angle)
        }
    }
}

/**
 * Static-pose navigation, ported from ring-menu.html (30 Sep: "pretty good for a $25 ring").
 *
 * Six calibrated gravity directions: neutral, left, right, up (select), down (back), start (palm-up
 * "power orb"). With [startHoldToggles], holding START for [startHoldMs] toggles input on/off; Panko
 * turns that off and starts and stops with a knock at rest ([startFromRest], [setInput]). While on, each
 * pose fires once per visit and re-arms only after returning to neutral. A clench fires CLICK.
 *
 * Classifier: nearest pose by angle with a Schmitt trigger: enter a pose at [enterFrac] of the way
 * from neutral to it, leave below [stayFrac]; [settleMs] of steadiness; samples with |a| outside
 * 0.7–1.35 g are motion and ignored; tilts are blacked out for [clenchBlackoutMs] after a clench.
 *
 * Start = calibrate: the hand at start (palm up when held, at rest when knocked) is compared with the
 * stored pose, and the minimal rotation between them is applied to every pose for the session
 * (refused above [maxAlignDeg]).
 */
class PoseEngine(initial: Map<PoseEngine.Pose, Vec3> = emptyMap()) {
    enum class Pose { NEUTRAL, LEFT, RIGHT, UP, DOWN, START }
    enum class Command { LEFT, RIGHT, SELECT, BACK, CLICK, INPUT_ON, INPUT_OFF, DOUBLE_KNOCK }

    var enterFrac = 0.45
    var stayFrac = 0.35
    var settleMs = 150L
    var startHoldMs = 1000L
    var clenchBlackoutMs = 800L
    var maxAlignDeg = 45.0
    var autoAlign = true
    /** Holding the start pose toggles input. Panko turns this off and starts and stops with a knock at rest instead. */
    var startHoldToggles = true
    /** When true, input is always on and START only fires INPUT_OFF/ON on hold (default: starts off). */
    var inputOn = false; private set

    var current: Pose? = null; private set
    /** Calibrated pose directions (unit gravity vectors). Setting it resets the session alignment. */
    var calibration: Map<Pose, Vec3> = initial
        set(v) { field = v; session = v }
    /** Session poses after wake alignment. */
    var session: Map<Pose, Vec3> = initial; private set
    var lastAlignDeg: Double? = null; private set
    var lastAlignRefused = false; private set

    private var candidate: Pose? = null
    private var candidateSince = 0L
    private var latched: Pose? = null
    private var startSince = -1L
    private var startSum = Vec3(0.0, 0.0, 0.0)
    private var startN = 0
    private var startFired = false
    private var blackoutUntil = 0L

    val calibrated: Boolean get() = Pose.values().all { calibration.containsKey(it) }

    fun reset() {
        inputOn = false; current = null; candidate = null; latched = null; startSince = -1; startFired = false
        session = calibration
    }

    fun setInput(on: Boolean) { inputOn = on; latched = null }

    /** Forgets the settled pose (it's stale after the stream was off). */
    fun forgetPose() { current = null; candidate = null; latched = null }

    /** Feed one accelerometer sample (g). Returns the commands it produced (usually none). */
    fun onSample(a: Vec3, now: Long): List<Command> {
        if (!calibrated) return emptyList()
        val mag = a.norm()
        if (mag < 0.7 || mag > 1.35) { candidate = null; return emptyList() }
        val pose = classify(a)
        val out = ArrayList<Command>(1)

        // START hold toggles input, whether input is on or off.
        if (pose == Pose.START && startHoldToggles) {
            if (startSince < 0) { startSince = now; startSum = Vec3(0.0, 0.0, 0.0); startN = 0; startFired = false }
            startSum += a.unit(); startN++
            if (!startFired && now - startSince >= startHoldMs) {
                startFired = true
                if (inputOn) { inputOn = false; out.add(Command.INPUT_OFF) }
                else {
                    if (autoAlign) align(startSum * (1.0 / startN))
                    inputOn = true; latched = Pose.START; out.add(Command.INPUT_ON)
                }
            }
        } else startSince = -1

        // settle
        if (pose != candidate) { candidate = pose; candidateSince = now }
        if (now - candidateSince < settleMs) return out
        current = pose

        if (!inputOn) return out
        if (pose == Pose.NEUTRAL) { latched = null; return out }
        if (latched != null || now < blackoutUntil) return out
        val cmd = when (pose) {
            Pose.LEFT -> Command.LEFT
            Pose.RIGHT -> Command.RIGHT
            Pose.UP -> Command.SELECT
            Pose.DOWN -> Command.BACK
            else -> null
        }
        if (cmd != null) { latched = pose; out.add(cmd) }
        return out
    }

    /** Clench (ring notify 06 02). */
    fun onClench(now: Long): List<Command> {
        blackoutUntil = now + clenchBlackoutMs
        return if (inputOn) listOf(Command.CLICK) else emptyList()
    }

    /** Nearest pose with hysteresis. Returns NEUTRAL when not far enough from neutral. */
    fun classify(a: Vec3): Pose {
        val p = session
        val neutral = p[Pose.NEUTRAL] ?: return Pose.NEUTRAL
        val u = a.unit()
        var best: Pose = Pose.NEUTRAL
        var bestAng = Double.MAX_VALUE
        for ((pose, v) in p) {
            if (pose == Pose.NEUTRAL) continue
            val ang = u.angleDeg(v)
            if (ang < bestAng) { bestAng = ang; best = pose }
        }
        val aN = u.angleDeg(neutral)
        val frac = aN / (aN + bestAng + 1e-9)
        val threshold = if (current == best) stayFrac else enterFrac
        return if (frac >= threshold && bestAng < aN) best else Pose.NEUTRAL
    }

    /**
     * Starts listening from rest (a knock with the hand relaxed): with [autoAlign], the stored rest pose is rotated
     * onto [restNow] first, so a ring that has turned on the finger still reads the same tilts.
     */
    fun startFromRest(restNow: Vec3?) {
        if (autoAlign && restNow != null) align(restNow, Pose.NEUTRAL)
        else { lastAlignDeg = null; lastAlignRefused = false }
        inputOn = true; latched = null
    }

    /** Rotate every calibrated pose by the rotation that maps the stored [reference] pose onto [now]. */
    fun align(startNow: Vec3, reference: Pose = Pose.START): Boolean {
        val stored = calibration[reference] ?: return false
        val ang = stored.angleDeg(startNow)
        lastAlignDeg = ang
        if (ang > maxAlignDeg) { lastAlignRefused = true; session = calibration; return false }
        lastAlignRefused = false
        session = calibration.mapValues { (_, v) -> Vec3.alignRotate(v.unit(), stored, startNow).unit() }
        return true
    }

    companion object {
        /** Calibration check: every pair of poses should be at least this far apart. */
        const val MIN_SEPARATION_DEG = 25.0

        fun separationProblems(cal: Map<Pose, Vec3>): List<String> {
            val out = mutableListOf<String>()
            val list = cal.entries.toList()
            for (i in list.indices) for (j in i + 1 until list.size) {
                val ang = list[i].value.angleDeg(list[j].value)
                if (ang < MIN_SEPARATION_DEG) out.add("${list[i].key} and ${list[j].key} are only ${ang.toInt()}° apart")
            }
            return out
        }

        fun encode(cal: Map<Pose, Vec3>): String =
            cal.entries.joinToString(";") { (k, v) -> "${k.name}:${v.x},${v.y},${v.z}" }

        fun decode(s: String?): Map<Pose, Vec3> {
            if (s.isNullOrBlank()) return emptyMap()
            return s.split(";").mapNotNull { part ->
                val kv = part.split(":"); if (kv.size != 2) return@mapNotNull null
                val pose = Pose.values().firstOrNull { it.name == kv[0] } ?: return@mapNotNull null
                val n = kv[1].split(",").mapNotNull { it.toDoubleOrNull() }
                if (n.size != 3) null else pose to Vec3(n[0], n[1], n[2])
            }.toMap()
        }
    }
}
