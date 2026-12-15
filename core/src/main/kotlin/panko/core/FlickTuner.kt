package panko.core

import kotlin.math.roundToInt

/**
 * Fits the flick detector ([FlickDetector]) to your recorded takes ([MotionTake]), in the pattern of [GestureTuner]:
 * a grid search over the thresholds that matter most (how hard, how sharp, how clean a flick must be, and how hard a
 * snap), scoring each by how many takes come out right. A flick, snap or shake take is right when the detector's
 * first move is that move (and, for a flick, in the direction your flicks of that label usually go); a knock or pose
 * take is right when the detector finds no flick, snap or shake in it.
 *
 * Which ring axis a flick label goes along depends on how the ring sits on your finger, so the fit also learns it:
 * each flick label maps to the direction most of its takes went ([Fit.dirOf]), two labels never to the same one.
 *
 * The result reports accuracy per move with a confusion count (what each take came out as), which the recorder shows
 * and spells use as the gate: a spell can be switched on only once its moves are at least [READY_ACCURACY].
 */
object FlickTuner {
    const val READY_ACCURACY = 0.9
    /** Fewer takes than this of a move and its accuracy isn't trusted. */
    const val MIN_TAKES = 10
    /** What a take came out as when the detector found nothing (or only a knock's jolt). */
    const val NONE = "none"
    /** A flick in a direction no label owns. */
    const val OTHER_FLICK = "flick ?"

    data class LabelStats(val label: MotionLabel, val takes: Int, val correct: Int, val outcomes: Map<String, Int>) {
        val accuracy: Double get() = if (takes == 0) 0.0 else correct.toDouble() / takes
        val trusted: Boolean get() = takes >= MIN_TAKES
        /** "18/20 · 2 → none" */
        fun summary(): String {
            val wrong = outcomes.filterKeys { it != label.id }.entries.sortedByDescending { it.value }
            return "$correct/$takes" + wrong.joinToString("") { " · ${it.value} → ${titleOf(it.key)}" }
        }
    }

    data class Fit(val config: FlickDetector.Config, val dirOf: Map<MotionLabel, Int>, val stats: Map<MotionLabel, LabelStats>) {
        val correct: Int get() = stats.values.sumOf { it.correct }
        val takes: Int get() = stats.values.sumOf { it.takes }
        /** Ready for spells: enough takes and at least [READY_ACCURACY] right. */
        fun ready(label: MotionLabel): Boolean = stats[label]?.let { it.trusted && it.accuracy >= READY_ACCURACY } == true
        /** The flick label that owns detector direction [dir], if any. */
        fun flickLabel(dir: Int): MotionLabel? = dirOf.entries.firstOrNull { it.value == dir }?.key

        fun encode(): String = buildString {
            append(config.encode())
            append("|").append(dirOf.entries.joinToString(";") { "${it.key.id}=${it.value}" })
            append("|").append(stats.values.joinToString(";") { s ->
                "${s.label.id}=${s.takes}/${s.correct}/" + s.outcomes.entries.joinToString(",") { "${it.key}:${it.value}" } })
        }

        companion object {
            fun decode(s: String?): Fit? {
                val parts = s?.split("|") ?: return null
                if (parts.size < 3) return null
                val cfg = FlickDetector.Config.decode(parts[0]) ?: return null
                val dirOf = parts[1].split(";").mapNotNull { kv ->
                    val (k, v) = kv.split("=").takeIf { it.size == 2 } ?: return@mapNotNull null
                    (MotionLabel.of(k) ?: return@mapNotNull null) to (v.toIntOrNull() ?: return@mapNotNull null)
                }.toMap()
                val stats = parts[2].split(";").mapNotNull { kv ->
                    val (k, v) = kv.split("=", limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
                    val label = MotionLabel.of(k) ?: return@mapNotNull null
                    val f = v.split("/", limit = 3)
                    if (f.size < 3) return@mapNotNull null
                    val outcomes = f[2].split(",").filter { it.contains(":") }.associate { o ->
                        o.substringBeforeLast(":") to (o.substringAfterLast(":").toIntOrNull() ?: 0) }
                    label to LabelStats(label, f[0].toIntOrNull() ?: 0, f[1].toIntOrNull() ?: 0, outcomes)
                }.toMap()
                return Fit(cfg, dirOf, stats)
            }
        }
    }

    fun titleOf(outcome: String): String = MotionLabel.of(outcome)?.title?.lowercase() ?: outcome

    /** The grid searched. Kept small enough to run on the phone in a few seconds for a few hundred takes. */
    val A_MIN = listOf(0.6, 0.8, 1.0, 1.2, 1.5)
    val J_MIN = listOf(0.25, 0.5, 0.75)
    val DOM = listOf(1.3, 1.6, 2.0)
    val SNAP_G = listOf(1.5, 2.0, 2.5, 3.0)

    /** What the detector made of one take: its first flick, snap or shake (a knock's jolt counts as nothing). */
    fun firstMove(take: MotionTake, cfg: FlickDetector.Config): FlickDetector.Event? =
        FlickDetector.run(take.samples, cfg, take.hz.coerceAtLeast(1)).firstOrNull { it.prim != FlickDetector.Prim.KNOCK }

    /** Scores [cfg] on [takes]: learns the flick directions, then counts per label. */
    fun evaluate(takes: List<MotionTake>, cfg: FlickDetector.Config): Fit {
        val moves = takes.map { it to firstMove(it, cfg) }
        // each flick label's usual direction, strongest vote first, one label per direction
        val votes = moves.filter { it.first.label.kind == MotionLabel.Kind.FLICK && it.second?.prim == FlickDetector.Prim.FLICK }
            .groupBy { it.first.label }.mapValues { (_, v) -> v.groupingBy { it.second!!.dir }.eachCount() }
        val dirOf = mutableMapOf<MotionLabel, Int>()
        val candidates = votes.flatMap { (label, m) -> m.map { Triple(label, it.key, it.value) } }.sortedByDescending { it.third }
        for ((label, dir, _) in candidates) if (label !in dirOf && dir !in dirOf.values) dirOf[label] = dir
        fun outcome(e: FlickDetector.Event?): String = when (e?.prim) {
            null, FlickDetector.Prim.KNOCK -> NONE
            FlickDetector.Prim.SNAP -> MotionLabel.SNAP.id
            FlickDetector.Prim.SHAKE -> MotionLabel.SHAKE.id
            FlickDetector.Prim.FLICK -> dirOf.entries.firstOrNull { it.value == e.dir }?.key?.id ?: OTHER_FLICK
        }
        val stats = moves.groupBy { it.first.label }.mapValues { (label, list) ->
            val outs = list.map { outcome(it.second) }
            val want = if (label.dynamic) label.id else NONE
            LabelStats(label, list.size, outs.count { it == want }, outs.groupingBy { it }.eachCount())
        }
        return Fit(cfg, dirOf, stats)
    }

    /**
     * The best grid point for [takes]: the most takes right, then the fewest false moves on knocks and poses, then
     * the point nearest the plan's defaults. Null without any flick, snap or shake takes.
     */
    fun fit(takes: List<MotionTake>, base: FlickDetector.Config = FlickDetector.Config()): Fit? {
        if (takes.none { it.label.dynamic }) return null
        val def = FlickDetector.Config()
        var best: Fit? = null
        var bestKey = Triple(-1, Int.MIN_VALUE, Double.MAX_VALUE)
        for (a in A_MIN) for (j in J_MIN) for (d in DOM) for (s in SNAP_G) {
            if (s < a) continue
            val cfg = base.copy(aMin = a, jMin = j, dom = d, snapG = s)
            val f = evaluate(takes, cfg)
            val falses = f.stats.values.filter { !it.label.dynamic }.sumOf { it.takes - it.correct }
            val dist = abs(a - def.aMin) + abs(j - def.jMin) + abs(d - def.dom) + abs(s - def.snapG)
            val key = Triple(f.correct, -falses, dist)
            if (key.first > bestKey.first || (key.first == bestKey.first && (key.second > bestKey.second ||
                    (key.second == bestKey.second && key.third < bestKey.third)))) { best = f; bestKey = key }
        }
        return best
    }

    private fun abs(v: Double) = kotlin.math.abs(v)

    /** "92 %" */
    fun pct(v: Double) = "${(v * 100).roundToInt()} %"
}
