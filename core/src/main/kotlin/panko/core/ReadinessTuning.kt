package panko.core

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tuning Ready to how you feel. Each morning you can say how you feel, 1 (awful) to 5 (great). Once there are
 * [MIN_ANSWERS] answers on mornings with a Ready score, Panko looks for the weights that make Ready agree with you
 * most often: each part's weight may move by up to 30 % ([MIN_MULT]–[MAX_MULT]) and the whole score by up to
 * [MAX_BIAS] points. "Agree" = the same band: feeling 1–2 with Ready under [LOW_BELOW], 3 with Ready in between,
 * 4–5 with Ready at [HIGH_FROM] or more. A tuning is only used when it agrees at least [MIN_GAIN] more often than
 * plain Ready; otherwise Ready stays as it is. The search is small and bounded on purpose: a handful of answers can't
 * turn Ready into something else, and a part can never be switched off.
 */
object ReadinessTuning {
    const val MIN_ANSWERS = 14
    /** Only the latest answers count, so the tuning follows you as things change. */
    const val MAX_ANSWERS = 90
    const val MIN_MULT = 0.7
    const val MAX_MULT = 1.3
    const val MAX_BIAS = 10
    const val LOW_BELOW = 60
    const val HIGH_FROM = 80
    const val MIN_GAIN = 0.05
    /** ...and on at least this many more mornings: with 14–20 answers one morning is already 5 %, which is noise. */
    const val MIN_GAIN_ANSWERS = 2
    private val MULTS = listOf(0.7, 0.8, 0.9, 1.0, 1.1, 1.2, 1.3)
    private val BIASES = (-MAX_BIAS..MAX_BIAS step 2).toList()
    /** What each answer would mean as a score, for breaking ties between equally agreeing tunings. */
    private val FEEL_SCORE = intArrayOf(0, 40, 55, 70, 82, 92)

    data class Sample(val date: LocalDate, val parts: Map<Readiness.Part, Int>, val feel: Int)

    data class Tuning(
        val multipliers: Map<Readiness.Part, Double>,
        val bias: Int,
        val answers: Int,
        /** Share of answered mornings where Ready's band matched how you felt: plain, and tuned. */
        val agreementBefore: Double,
        val agreementAfter: Double,
    ) {
        /** False when plain Ready already agreed as well as any tuning would: nothing changes. */
        val changed: Boolean get() = bias != 0 || multipliers.values.any { it != 1.0 }

        fun weight(p: Readiness.Part): Double = p.weight * (multipliers[p] ?: 1.0)

        /** [r] with its score from the tuned weights; the parts themselves stay as they are. */
        fun apply(r: Readiness.Result): Readiness.Result =
            if (!changed) r else r.copy(score = score(r.contributors.associate { it.part to it.value }, multipliers, bias))

        fun encode(): String = listOf("1", multipliers.entries.sortedBy { it.key.ordinal }.joinToString(",") { "${it.key.name}=${it.value}" },
            "$bias", "$answers", "$agreementBefore", "$agreementAfter").joinToString(";")

        companion object {
            fun decode(s: String?): Tuning? {
                val p = s?.split(';') ?: return null
                if (p.size < 6 || p[0] != "1") return null
                val mult = p[1].split(',').filter { it.isNotEmpty() }.mapNotNull { e ->
                    val (k, v) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
                    val part = Readiness.Part.values().firstOrNull { it.name == k } ?: return@mapNotNull null
                    v.toDoubleOrNull()?.coerceIn(MIN_MULT, MAX_MULT)?.let { part to it }
                }.toMap()
                return Tuning(mult, (p[2].toIntOrNull() ?: 0).coerceIn(-MAX_BIAS, MAX_BIAS), p[3].toIntOrNull() ?: 0,
                    p[4].toDoubleOrNull() ?: 0.0, p[5].toDoubleOrNull() ?: 0.0)
            }
        }
    }

    /** Ready from [parts] with each weight times its multiplier, plus [bias], as [Readiness.compute] averages them. */
    fun score(parts: Map<Readiness.Part, Int>, mult: Map<Readiness.Part, Double>, bias: Int): Int {
        val w = parts.keys.sumOf { it.weight * (mult[it] ?: 1.0) }
        if (w <= 0) return 0
        return (parts.entries.sumOf { (p, v) -> v * p.weight * (mult[p] ?: 1.0) } / w + bias).roundToInt().coerceIn(0, 100)
    }

    fun band(score: Int): Int = when { score < LOW_BELOW -> 0; score < HIGH_FROM -> 1; else -> 2 }
    fun feelBand(feel: Int): Int = when { feel <= 2 -> 0; feel == 3 -> 1; else -> 2 }

    fun agreement(samples: List<Sample>, mult: Map<Readiness.Part, Double>, bias: Int): Double =
        if (samples.isEmpty()) 0.0 else samples.count { band(score(it.parts, mult, bias)) == feelBand(it.feel) }.toDouble() / samples.size

    private fun error(samples: List<Sample>, mult: Map<Readiness.Part, Double>, bias: Int): Double =
        samples.sumOf { val d = score(it.parts, mult, bias) - FEEL_SCORE[it.feel.coerceIn(1, 5)]; (d * d).toDouble() }

    /** Better agreement first, then closer scores, then the smaller change from plain Ready. */
    private fun better(samples: List<Sample>, a: Pair<Map<Readiness.Part, Double>, Int>, b: Pair<Map<Readiness.Part, Double>, Int>): Boolean {
        val ga = agreement(samples, a.first, a.second); val gb = agreement(samples, b.first, b.second)
        if (abs(ga - gb) > 1e-9) return ga > gb
        val ea = error(samples, a.first, a.second); val eb = error(samples, b.first, b.second)
        if (abs(ea - eb) > 1e-6) return ea < eb
        fun size(x: Pair<Map<Readiness.Part, Double>, Int>) = x.first.values.sumOf { abs(it - 1.0) } + abs(x.second) / 10.0
        return size(a) < size(b) - 1e-9
    }

    /**
     * The tuning for [samples] (any order; the latest [MAX_ANSWERS] are used); null with fewer than [MIN_ANSWERS].
     * A tuning that doesn't beat plain Ready by [MIN_GAIN] and [MIN_GAIN_ANSWERS] mornings comes back unchanged ([Tuning.changed] false).
     */
    fun fit(samples: List<Sample>): Tuning? {
        val s = samples.sortedBy { it.date }.takeLast(MAX_ANSWERS).filter { it.feel in 1..5 && it.parts.isNotEmpty() }
        if (s.size < MIN_ANSWERS) return null
        val parts = Readiness.Part.values().filter { p -> s.any { p in it.parts } }
        val before = agreement(s, emptyMap(), 0)
        var best: Pair<Map<Readiness.Part, Double>, Int> = parts.associateWith { 1.0 } to 0
        for (round in 0 until 4) {
            val start = best
            for (p in parts) for (m in MULTS) {
                val c = best.first + (p to m) to best.second
                if (better(s, c, best)) best = c
            }
            for (b in BIASES) { val c = best.first to b; if (better(s, c, best)) best = c }
            if (best == start) break
        }
        val after = agreement(s, best.first, best.second)
        val need = maxOf(MIN_GAIN, MIN_GAIN_ANSWERS.toDouble() / s.size)
        if (after - before < need - 1e-9) return Tuning(emptyMap(), 0, s.size, before, before)
        return Tuning(best.first.filterValues { it != 1.0 }, best.second, s.size, before, after)
    }
}
