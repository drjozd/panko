package panko.core

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * "Why did this change?": a score's parts this morning against yesterday's and against the days before, and how many
 * points each moved the score. A part's effect on the score is its change times its share of the weight, so the
 * effects add up to the score's change (give or take rounding, and parts that came or went).
 */
object ScoreExplain {
    /** How many earlier days make "usual" for a part. */
    const val MIN_USUAL_DAYS = 3

    data class Part(val label: String, val value: Int, val weight: Double)

    data class Day(val score: Int, val parts: List<Part>)

    data class Row(
        val label: String,
        val value: Int,
        /** Change in the part's own 0–100 against yesterday; null when it wasn't there yesterday. */
        val vsYesterday: Int?,
        /** Against the mean of the earlier days; null with fewer than [MIN_USUAL_DAYS] of them. */
        val vsUsual: Int?,
        /** Points of the score this part's change moved since yesterday (signed). */
        val pointsVsYesterday: Double?,
        val weightPct: Int,
    )

    data class Explained(
        val score: Int,
        val vsYesterday: Int?,
        val vsUsual: Int?,
        val usualDays: Int,
        /** Biggest effect since yesterday first; parts without a yesterday last. */
        val rows: List<Row>,
    ) {
        /** The part that moved the score most since yesterday, if any moved it a point or more. */
        val main: Row? get() = rows.firstOrNull { (it.pointsVsYesterday?.let(::abs) ?: 0.0) >= 1.0 }
    }

    /** [before] = earlier days (not yesterday), any order; days missing are simply absent. */
    fun explain(today: Day, yesterday: Day?, before: List<Day>): Explained {
        val total = today.parts.sumOf { it.weight }.takeIf { it > 0 } ?: 1.0
        val usualDays = (listOfNotNull(yesterday) + before)
        val rows = today.parts.map { p ->
            val y = yesterday?.parts?.firstOrNull { it.label == p.label }?.value
            val history = usualDays.mapNotNull { d -> d.parts.firstOrNull { it.label == p.label }?.value?.toDouble() }
            val usual = if (history.size >= MIN_USUAL_DAYS) history.average() else null
            Row(p.label, p.value, y?.let { p.value - it }, usual?.let { (p.value - it).roundToInt() },
                y?.let { (p.value - it) * p.weight / total }, (p.weight / total * 100).roundToInt())
        }.sortedWith(compareBy<Row> { it.pointsVsYesterday == null }.thenByDescending { abs(it.pointsVsYesterday ?: 0.0) })
        val usualScore = usualDays.map { it.score.toDouble() }.takeIf { it.size >= MIN_USUAL_DAYS }?.average()
        return Explained(today.score, yesterday?.let { today.score - it.score }, usualScore?.let { (today.score - it).roundToInt() },
            usualDays.size, rows)
    }

    /** One plain sentence: "Ready is 8 lower than yesterday, mostly from resting heart rate (−6)." */
    fun sentence(name: String, e: Explained): String {
        val d = e.vsYesterday ?: return "$name has no score yesterday to compare with."
        if (abs(d) < 2) return "$name is about the same as yesterday."
        val head = "$name is ${abs(d)} ${if (d > 0) "higher" else "lower"} than yesterday"
        val m = e.main?.takeIf { (it.pointsVsYesterday ?: 0.0) * d > 0 } ?: return "$head."
        return "$head, mostly from ${m.label.lowercase()} (${signed(m.pointsVsYesterday!!.roundToInt())})."
    }

    fun signed(v: Int): String = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0"
}
