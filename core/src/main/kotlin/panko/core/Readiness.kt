package panko.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * "Ready": how recovered you look this morning, 0–100, from what this ring can actually measure.
 *
 * Contributors (each 0–100) and weights:
 *  - Resting heart rate vs your own baseline (30 %): at or below your usual → 100; every bpm above it costs points,
 *    scaled by how much your resting HR normally varies.
 *  - Last night's sleep score (30 %).
 *  - Sleep debt over the week (20 %): none → 100, 5 hours or more → 0.
 *  - Yesterday's load vs your usual (10 %): a much bigger day than usual lowers it; a quiet day doesn't.
 *  - Sleep regularity (10 %).
 *
 *  - Heart-rate variability vs your own baseline, on nights with rest windows (Panko firmware 1.209+): weight
 *    0.30 on top of the others, which keep their proportions (so about a quarter of the score). At or above your
 *    usual → 100; a drop costs points, scaled by how much your variability normally varies.
 *
 * Missing contributors are dropped and the rest re-weighted; with no night at all there is no score.
 */
object Readiness {
    /** Nights needed before the resting-HR baseline is trusted. */
    const val MIN_BASELINE_NIGHTS = 5

    enum class Part(val label: String, val weight: Double) {
        RESTING_HR("Resting heart rate", 0.30),
        /** Only on nights with rest windows (Panko firmware 1.209+). The other weights keep their proportions. */
        HRV("Heart-rate variability", 0.30),
        SLEEP("Last night's sleep", 0.30),
        DEBT("Sleep debt", 0.20),
        LOAD("Yesterday's activity", 0.10),
        REGULARITY("Sleep regularity", 0.10),
    }

    data class Contributor(val part: Part, val value: Int, val detail: String)

    data class Result(
        val score: Int,
        val contributors: List<Contributor>,
        /** Nights in the resting-HR baseline; below [MIN_BASELINE_NIGHTS] the app shows "calibrating". */
        val baselineNights: Int,
        val restingHr: Int?,
        val baselineHr: Double?,
    ) {
        val calibrating: Boolean get() = baselineNights < MIN_BASELINE_NIGHTS
    }

    /**
     * [nights] = scored nights, any order, including last night (dated [today]).
     * [activeMinByDay] = active minutes per day for the last few weeks.
     */
    fun compute(today: LocalDate, zone: ZoneId, nights: List<NightSummary>, activeMinByDay: Map<LocalDate, Int>,
                needMin: Int = SleepHabits.DEFAULT_NEED_MIN): Result? {
        val last = nights.firstOrNull { it.date == today } ?: return null
        val parts = mutableListOf<Contributor>()

        val baseline = nights.filter { it.date < today && it.date >= today.minusDays(30) }.mapNotNull { it.restingHr?.toDouble() }
        val base = Stats.mean(baseline)
        val spread = (Stats.sd(baseline) ?: 3.0).coerceIn(2.0, 6.0)
        val rhr = last.restingHr
        if (rhr != null && base != null && baseline.size >= 3) {
            val above = rhr - base
            val v = if (above <= 0) 100.0 else (100 - above / spread * 30).coerceIn(0.0, 100.0)
            val detail = when {
                above <= -1 -> "${-above.roundToInt()} bpm below your usual"
                above < 1 -> "at your usual"
                else -> "${above.roundToInt()} bpm above your usual"
            }
            parts += Contributor(Part.RESTING_HR, v.roundToInt(), detail)
        }

        val baseHrv = nights.filter { it.date < today && it.date >= today.minusDays(30) }.mapNotNull { it.hrvMs?.toDouble() }
        val hrv = last.hrvMs
        val usualHrv = Stats.median(baseHrv)
        if (hrv != null && baseHrv.size >= 3 && usualHrv != null && usualHrv > 0) {
            val usual: Double = usualHrv
            val spreadRel = ((Stats.sd(baseHrv) ?: 0.0) / usual).coerceIn(0.08, 0.25)
            val drop = 1 - hrv / usual
            val v = if (drop <= 0) 100.0 else (100 - drop / spreadRel * 30).coerceIn(0.0, 100.0)
            val pct = (kotlin.math.abs(drop) * 100).roundToInt()
            val detail = when {
                pct < 5 -> "$hrv ms, at your usual"
                drop > 0 -> "$hrv ms, $pct % below your usual"
                else -> "$hrv ms, $pct % above your usual"
            }
            parts += Contributor(Part.HRV, v.roundToInt(), detail)
        }

        parts += Contributor(Part.SLEEP, last.score, SleepScorer.formatDuration(last.asleepMin) + " asleep")

        SleepHabits.debtMin(nights, today, needMin)?.let { debt ->
            val v = (100 - debt / 300.0 * 100).coerceIn(0.0, 100.0)
            parts += Contributor(Part.DEBT, v.roundToInt(), if (debt < 20) "none" else SleepScorer.formatDuration(debt) + " owed this week")
        }

        val yesterday = activeMinByDay[today.minusDays(1)]
        val usual = Stats.mean((2L..15L).mapNotNull { activeMinByDay[today.minusDays(it)]?.toDouble() })
        if (yesterday != null && usual != null && usual > 0) {
            val ratio = yesterday / usual
            val v = if (ratio <= 1.5) 100.0 else (100 - (ratio - 1.5) * 80).coerceIn(30.0, 100.0)
            val detail = when {
                ratio > 1.5 -> "a much bigger day than usual"
                ratio < 0.5 -> "a quiet day"
                else -> "about your usual"
            }
            parts += Contributor(Part.LOAD, v.roundToInt(), detail)
        }

        SleepHabits.regularity(nights, today, zone)?.let { r ->
            parts += Contributor(Part.REGULARITY, r.score, "bedtime varies ±${r.bedSpreadMin} min")
        }

        val weight = parts.sumOf { it.part.weight }
        val score = (parts.sumOf { it.value * it.part.weight } / weight).roundToInt().coerceIn(0, 100)
        return Result(score, parts.sortedBy { it.part.ordinal }, baseline.size, rhr, base)
    }
}
