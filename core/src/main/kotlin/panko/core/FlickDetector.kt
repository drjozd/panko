package panko.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Finds flicks, wrist snaps and shakes in the accelerometer stream. Written as the twin of the planned firmware
 * detector (`pk_flick.c`, ring spells plan): the same steps, the same thresholds, readings rounded to the ring's
 * 1/256 g, so data and settings fitted here carry over. Runs app-side on the 50 Hz stream (`a0 02`) for firmware before
 * 1.214; from 1.214 the ring runs its twin (firmware/core/pk_flick.c, integer, 100 readings a second) and sends 06 03.
 *
 * Per reading:
 *  - gravity: a slow average of the readings (time constant [Config.gravityTauMs]), frozen while the reading is more
 *    than [Config.freezeG] away from 1 g (the hand is moving); the hand's own acceleration is `l = a − gravity`;
 *  - lobes: a run of readings where one axis of `l` keeps the same sign above half of [Config.aMin]. A lobe counts
 *    ("strong") when its peak reaches [Config.aMin] and its sharpest change between readings (jerk, in g per 10 ms)
 *    reaches [Config.jMin];
 *  - strong lobes close together form a group; once no new one has come for [Config.settleMs] the group is decided:
 *    [Config.shakeLobes] or more alternating lobes on one axis within [Config.shakeWindowMs] = shake; two opposite
 *    lobes both above [Config.snapG], the second at least [Config.snapRatio] of the first, within
 *    [Config.snapWindowMs] = snap; otherwise a flick if the first lobe lasted [Config.minLobeMs]–[Config.maxLobeMs]
 *    and its axis is at least [Config.dom] times the others; a group of lobes of [SHORT_MS] or less is a knock's jolt
 *    (and such lobes never count towards a snap or a shake: a knock's ringing alternates fast and hard).
 *    A flick's direction is the axis and sign of its first lobe (0..5 = +x −x +y −y +z −z);
 *  - after an event, nothing for [Config.cooldownMs], and then only after [Config.quietMs] of calm (|l| < [Config.quietG]).
 *
 * Times inside count readings ([hz]), not arrival times: Bluetooth delivers readings in bursts. [feed] takes the
 * arrival time only to stamp events and lobes for lining them up with knocks.
 */
class FlickDetector(var cfg: Config = Config(), val hz: Int = 50) {
    data class Config(
        val aMin: Double = 1.2,
        /** g per 10 ms: 0.5 at 100 Hz is a 0.5 g change between readings, 1 g between two readings at 50 Hz. */
        val jMin: Double = 0.5,
        val minLobeMs: Int = 30,
        val maxLobeMs: Int = 150,
        val dom: Double = 1.6,
        val cooldownMs: Int = 250,
        val quietMs: Int = 60,
        val quietG: Double = 0.3,
        val snapG: Double = 1.5,
        val snapRatio: Double = 0.6,
        val snapWindowMs: Int = 250,
        val shakeLobes: Int = 3,
        val shakeWindowMs: Int = 600,
        val settleMs: Int = 100,
        val gravityTauMs: Int = 400,
        val freezeG: Double = 0.3,
    ) {
        /** For storing a fit: the thresholds the tuner changes. */
        fun encode(): String = listOf(aMin, jMin, dom, snapG, snapRatio).joinToString(",")

        companion object {
            fun decode(s: String?): Config? {
                val n = s?.split(",")?.mapNotNull { it.toDoubleOrNull() } ?: return null
                if (n.size < 5) return null
                return Config(aMin = n[0], jMin = n[1], dom = n[2], snapG = n[3], snapRatio = n[4])
            }
        }
    }

    enum class Prim { FLICK, SNAP, SHAKE, KNOCK }

    /**
     * One move. [dir] 0..5 = +x −x +y −y +z −z (for a flick, its first lobe; for a snap or shake, its axis and first
     * sign). [strength] is the first lobe's peak (g), [durMs] its length. [gravity] is the hand's gravity just before
     * the move began (for its pose), [atMs] the arrival time of the reading that decided it, [index] that reading's
     * number since the detector started.
     */
    data class Event(val prim: Prim, val dir: Int, val strength: Double, val durMs: Int, val lobes: Int,
                     val gravity: Vec3, val atMs: Long, val index: Long)

    private data class Lobe(val axis: Int, val sign: Int, val startIdx: Long, var endIdx: Long, var peak: Double,
                            var other: Double, var jerk: Double, val startMs: Long, var endMs: Long) {
        val samples: Int get() = (endIdx - startIdx + 1).toInt()
    }

    private val dtMs = 1000.0 / hz
    private var idx = -1L
    private var g: Vec3? = null
    private var lPrev = Vec3(0.0, 0.0, 0.0)
    /** Gravity of the last few readings, for the pose just before a move (150 ms). */
    private val gHist = ArrayDeque<Vec3>()
    private val gBack = (150 / dtMs).roundToInt().coerceAtLeast(1)
    private var open: Lobe? = null
    private val group = mutableListOf<Lobe>()
    private var groupGravity = Vec3(0.0, 0.0, 1.0)
    private var cooldownUntil = -1L
    private var quietSince = 0L
    private var needQuiet = false
    /** Lobes of two readings or more seen lately (arrival times), for telling a knock that is really part of a move. */
    private val recentLobes = ArrayDeque<Pair<Long, Long>>()

    /** Events decided so far; and readings thrown away as not a move ([rejects]), for the tuner and the live log. */
    var events = 0; private set
    var rejects = 0; private set

    /** A lobe is open or a group is waiting to be decided: a move may be under way. */
    val busy: Boolean get() = open != null || group.isNotEmpty()

    /** The gravity estimate now (null before the first reading). */
    val gravity: Vec3? get() = g

    fun reset() {
        idx = -1; g = null; lPrev = Vec3(0.0, 0.0, 0.0); gHist.clear(); open = null; group.clear()
        cooldownUntil = -1; needQuiet = false; recentLobes.clear()
    }

    /**
     * True when a move (a lobe of two readings or more, or one under way) touched [fromMs]..[toMs]: a ring knock then
     * is the move's jolt, not a knock of its own.
     */
    fun motionNear(fromMs: Long, toMs: Long): Boolean =
        open != null || recentLobes.any { (s, e) -> e >= fromMs && s <= toMs }

    private fun ms(samples: Long) = (samples * dtMs).roundToInt()

    /** Feeds one reading (g). Returns the event it decided, if any. */
    fun feed(raw: Vec3, atMs: Long = 0L): Event? {
        idx++
        // the ring's resolution: 1/256 g
        val a = Vec3(q(raw.x), q(raw.y), q(raw.z))
        val gNow = g ?: a.also { g = it }
        val off = abs(a.norm() - 1.0)
        val alpha = dtMs / (cfg.gravityTauMs + dtMs)
        val gNew = if (off <= cfg.freezeG) gNow + (a - gNow) * alpha else gNow
        g = gNew
        gHist.addLast(gNew); while (gHist.size > gBack + 1) gHist.removeFirst()
        val l = a - gNew
        val comps = doubleArrayOf(l.x, l.y, l.z)
        val prev = doubleArrayOf(lPrev.x, lPrev.y, lPrev.z)
        lPrev = l
        val jScale = 10.0 / dtMs
        while (recentLobes.isNotEmpty() && atMs - recentLobes.first().second > 2_000) recentLobes.removeFirst()

        // calm after an event re-arms the detector
        val maxAbs = maxOf(abs(l.x), abs(l.y), abs(l.z))
        if (needQuiet) {
            if (maxAbs < cfg.quietG) { if (quietSince < 0) quietSince = idx } else quietSince = -1
            if (idx > cooldownUntil && quietSince >= 0 && ms(idx - quietSince + 1) >= cfg.quietMs) needQuiet = false
        }
        val armed = !needQuiet && idx > cooldownUntil

        // lobes
        val half = cfg.aMin / 2
        var out: Event? = null
        open?.let { lobe ->
            val v = comps[lobe.axis]
            if (v * lobe.sign >= half) {
                lobe.endIdx = idx; lobe.endMs = atMs
                lobe.peak = maxOf(lobe.peak, abs(v))
                lobe.other = maxOf(lobe.other, otherMax(comps, lobe.axis))
                lobe.jerk = maxOf(lobe.jerk, abs(v - prev[lobe.axis]) * jScale)
            } else {
                close(lobe, armed)
                open = null
            }
        }
        if (open == null) {
            var axis = 0
            for (k in 1..2) if (abs(comps[k]) > abs(comps[axis])) axis = k
            val v = comps[axis]
            if (abs(v) >= half) {
                open = Lobe(axis, if (v > 0) 1 else -1, idx, idx, abs(v), otherMax(comps, axis), abs(v - prev[axis]) * jScale, atMs, atMs)
                if (group.isEmpty()) groupGravity = gHist.first()
            }
        }
        // decide a group once it has settled (or has gone on too long)
        if (group.isNotEmpty() && open == null) {
            val sinceLast = ms(idx - group.last().endIdx)
            val length = ms(idx - group.first().startIdx)
            if (sinceLast >= cfg.settleMs || length >= cfg.shakeWindowMs + cfg.settleMs) {
                out = decide(atMs)
                group.clear()
            }
        }
        return out
    }

    /** A lobe of [SHORT_MS] or less is a knock's jolt (or its ringing), never part of a move. */
    private fun short(l: Lobe) = ms(l.samples.toLong()) <= SHORT_MS

    private fun close(lobe: Lobe, armed: Boolean) {
        if (!short(lobe)) recentLobes.addLast(lobe.startMs to lobe.endMs)
        val strong = lobe.peak >= cfg.aMin && lobe.jerk >= cfg.jMin
        if (!strong || ms(lobe.samples.toLong()) > cfg.maxLobeMs) return
        if (group.isEmpty() && !armed) return
        group += lobe
    }

    private fun decide(atMs: Long): Event? {
        val lobes = group.toList()
        val first = lobes.first()
        fun dirOf(l: Lobe) = l.axis * 2 + (if (l.sign < 0) 1 else 0)
        fun event(p: Prim, l: Lobe, n: Int) = Event(p, dirOf(l), l.peak, ms(l.samples.toLong()), n, groupGravity, atMs, idx)
            .also { events++; cooldownUntil = idx + (cfg.cooldownMs / dtMs).roundToInt(); needQuiet = true; quietSince = -1 }

        // shake: the longest chain of alternating lobes on one axis within the window
        var best = 1; var bestStart = 0
        for (s in lobes.indices) {
            if (short(lobes[s])) continue
            var n = 1
            for (k in s + 1 until lobes.size) {
                val a = lobes[k - 1]; val b = lobes[k]
                if (b.axis != a.axis || b.sign == a.sign || short(b) || ms(b.endIdx - lobes[s].startIdx) > cfg.shakeWindowMs) break
                n++
            }
            if (n > best) { best = n; bestStart = s }
        }
        if (best >= cfg.shakeLobes) return event(Prim.SHAKE, lobes[bestStart], best)
        // snap: out and back, both hard
        if (lobes.size >= 2) {
            val b = lobes[1]
            if (b.axis == first.axis && b.sign != first.sign && first.peak >= cfg.snapG && b.peak >= cfg.snapG && !short(first) && !short(b) &&
                b.peak >= cfg.snapRatio * first.peak && ms(b.startIdx - first.endIdx) <= cfg.snapWindowMs)
                return event(Prim.SNAP, first, 2)
        }
        val dur = ms(first.samples.toLong())
        if (dur in cfg.minLobeMs..cfg.maxLobeMs && first.peak >= cfg.dom * first.other) return event(Prim.FLICK, first, lobes.size)
        if (lobes.all { short(it) }) return event(Prim.KNOCK, first, lobes.size)
        rejects++
        return null
    }

    private fun otherMax(c: DoubleArray, axis: Int): Double {
        var m = 0.0
        for (k in 0..2) if (k != axis) m = maxOf(m, abs(c[k]))
        return m
    }

    private fun q(v: Double) = (v * 256).roundToInt() / 256.0

    companion object {
        /** Lobes this short (one reading at 50 Hz, two at 100) are a knock's jolt: no snap, shake or "move near". */
        const val SHORT_MS = 20

        val DIR_NAMES = listOf("+x", "−x", "+y", "−y", "+z", "−z")

        /** Runs a fresh detector over [samples] and returns every event it decided (one take, or a test signal). */
        fun run(samples: List<Vec3>, cfg: Config = Config(), hz: Int = 50): List<Event> {
            val d = FlickDetector(cfg, hz)
            val dt = 1000L / hz
            val out = samples.mapIndexedNotNull { i, a -> d.feed(a, i * dt) }.toMutableList()
            // let a move at the very end settle
            val g = d.gravity ?: return out
            repeat((cfg.settleMs / dt + 2).toInt()) { k -> d.feed(g, (samples.size + k) * dt)?.let { out += it } }
            return out
        }
    }
}
