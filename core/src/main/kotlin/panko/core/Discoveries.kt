package panko.core

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Tags you add during the day ("coffee after 2pm", "alcohol", "late workout") compared against the following night.
 *
 * For each tag and each night metric: nights after a tagged day vs nights after untagged days. A difference is
 * reported only when both groups have at least [MIN_NIGHTS] nights, Welch's t is at least [MIN_T] (roughly "unlikely
 * to be chance"), and the difference is big enough to matter ([Metric.minEffect]). Everything else stays quiet;
 * a list of maybes would teach you nothing.
 */
object Discoveries {
    const val MIN_NIGHTS = 4
    const val MIN_T = 2.0

    enum class Metric(val label: String, val unit: String, val higherIsBetter: Boolean, val minEffect: Double) {
        ASLEEP("time asleep", "min", true, 15.0),
        SCORE("sleep score", "", true, 4.0),
        RESTING_HR("resting heart rate", "bpm", false, 2.0),
        DEEP("deep sleep", "min", true, 10.0),
        NIGHT_DIP("night heart-rate dip", "%", true, 3.0),
        ;

        fun of(n: NightSummary): Double? = when (this) {
            ASLEEP -> n.asleepMin.toDouble()
            SCORE -> n.score.toDouble()
            RESTING_HR -> n.restingHr?.toDouble()
            DEEP -> n.deepMin.toDouble()
            NIGHT_DIP -> n.dipPct
        }
    }

    data class Finding(val tag: String, val metric: Metric, val withTag: Double, val without: Double,
                       val taggedNights: Int, val otherNights: Int, val t: Double) {
        val difference: Double get() = withTag - without
        val better: Boolean get() = (difference > 0) == metric.higherIsBetter
        /** "about 60 minutes less sleep", "a resting heart rate about 3 bpm higher". */
        val summary: String get() {
            val d = abs(difference).roundToInt()
            val up = difference > 0
            return when (metric) {
                Metric.ASLEEP -> "about $d minutes ${if (up) "more" else "less"} sleep"
                Metric.SCORE -> "a sleep score about $d points ${if (up) "higher" else "lower"}"
                Metric.RESTING_HR -> "a resting heart rate about $d bpm ${if (up) "higher" else "lower"}"
                Metric.DEEP -> "about $d minutes ${if (up) "more" else "less"} deep sleep"
                Metric.NIGHT_DIP -> "a night heart-rate dip about $d points ${if (up) "bigger" else "smaller"}"
            }
        }
        /** How strongly the numbers point that way; never stronger than "fairly clear". */
        val confidence: String get() = if (abs(t) >= 3) "Fairly clear pattern" else "Possible pattern"
        /** e.g. "+28 min time asleep" or "−3 bpm resting heart rate". */
        val headline: String get() {
            val d = difference.roundToInt()
            val sign = if (d >= 0) "+" else "−"
            val unit = if (metric.unit.isEmpty()) "" else " ${metric.unit}"
            return "$sign${abs(d)}$unit ${metric.label}"
        }
    }

    /**
     * [tagsByDay] = tags on each day; the night that follows day D is the night dated D + 1.
     * Only days with a scored following night take part.
     */
    fun find(tagsByDay: Map<LocalDate, Set<String>>, nights: List<NightSummary>): List<Finding> {
        val nightAfter = nights.associateBy { it.date.minusDays(1) }
        val days = nightAfter.keys
        val allTags = tagsByDay.values.flatten().toSet()
        val out = mutableListOf<Finding>()
        for (tag in allTags) {
            val tagged = days.filter { tag in (tagsByDay[it] ?: emptySet()) }
            val other = days.filter { tag !in (tagsByDay[it] ?: emptySet()) }
            for (m in Metric.values()) {
                val a = tagged.mapNotNull { m.of(nightAfter.getValue(it)) }
                val b = other.mapNotNull { m.of(nightAfter.getValue(it)) }
                if (a.size < MIN_NIGHTS || b.size < MIN_NIGHTS) continue
                val t = Stats.welchT(a, b) ?: continue
                val diff = a.average() - b.average()
                if (abs(t) >= MIN_T && abs(diff) >= m.minEffect) out.add(Finding(tag, m, a.average(), b.average(), a.size, b.size, t))
            }
        }
        return out.sortedByDescending { abs(it.t) }
    }

    /** How many more tagged nights a tag needs before it can be compared at all. */
    fun nightsStillNeeded(tag: String, tagsByDay: Map<LocalDate, Set<String>>, nights: List<NightSummary>): Int {
        val days = nights.map { it.date.minusDays(1) }.toSet()
        val tagged = days.count { tag in (tagsByDay[it] ?: emptySet()) }
        val other = days.size - tagged
        return maxOf(0, MIN_NIGHTS - tagged) + maxOf(0, MIN_NIGHTS - other)
    }
}
