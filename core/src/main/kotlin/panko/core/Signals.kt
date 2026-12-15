package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Body signals: does last night look like your body is fighting something? The things this ring can measure are
 * each compared with your own recent nights: resting heart rate, the night's temperature, how you slept and, with
 * the rest windows of Panko firmware 1.209, heart-rate variability and breathing rate.
 * One mild oddity is normal life (a late meal, a warm room); several together, or one far outside your range, is
 * worth knowing about before you feel it.
 *
 * This is a pattern check against your own baseline, not a diagnosis: alcohol, a hard workout, heat and a short
 * night raise the same signals as a cold does.
 */
object BodySignals {
    /** Nights of resting heart rate needed before anything is said. */
    const val MIN_NIGHTS = 7
    const val MIN_TEMP_NIGHTS = 5

    enum class Level(val label: String) { CLEAR("As usual"), MINOR("Minor signs of strain"), MAJOR("Strong signs of strain") }
    enum class Kind(val label: String) {
        RESTING_HR("Resting heart rate"), TEMPERATURE("Night temperature"), SLEEP("Sleep"),
        /** From the ring's rest windows (Panko firmware 1.209+); absent on nights without them. */
        HRV("Heart-rate variability"), BREATHING("Breathing rate"),
    }
    /** Nights of heart-rate variability or breathing rate needed before either is compared. */
    const val MIN_VITALS_NIGHTS = 5

    /** [points] 0 = as usual, 1 = raised, 2 = well outside your range. */
    data class Signal(val kind: Kind, val points: Int, val detail: String)

    data class Result(val level: Level, val signals: List<Signal>, val baselineNights: Int) {
        val learning: Boolean get() = baselineNights < MIN_NIGHTS
        val raised: List<Signal> get() = signals.filter { it.points > 0 }
    }

    /**
     * [nights] = scored nights including the one ending on [today]; [tempTonight] / [tempBefore] = the night's median
     * temperature (°C) and the same for earlier worn nights. Null without a night ending on [today].
     */
    fun assess(today: LocalDate, nights: List<NightSummary>, tempTonight: Double?, tempBefore: List<Double>): Result? {
        val last = nights.firstOrNull { it.date == today } ?: return null
        val before = nights.filter { it.date < today && it.date >= today.minusDays(28) }
        val baseHr = before.mapNotNull { it.restingHr?.toDouble() }
        if (baseHr.size < MIN_NIGHTS) return Result(Level.CLEAR, emptyList(), baseHr.size)
        val signals = mutableListOf<Signal>()

        val rhr = last.restingHr
        val meanHr = Stats.mean(baseHr)!!
        if (rhr != null) {
            val sd = (Stats.sd(baseHr) ?: 2.0).coerceIn(2.0, 5.0)
            val above = rhr - meanHr
            val points = when {
                above >= 5 && above >= 2.5 * sd -> 2
                above >= 3 && above >= 1.5 * sd -> 1
                else -> 0
            }
            signals += Signal(Kind.RESTING_HR, points, when {
                above >= 1 -> "$rhr bpm, ${above.roundToInt()} above your usual ${meanHr.roundToInt()}"
                above <= -1 -> "$rhr bpm, ${(-above).roundToInt()} below your usual ${meanHr.roundToInt()}"
                else -> "$rhr bpm, your usual"
            })
        }

        if (tempTonight != null && tempBefore.size >= MIN_TEMP_NIGHTS) {
            val usual = Stats.median(tempBefore)!!
            val sd = (Stats.sd(tempBefore) ?: 0.15).coerceIn(0.15, 0.4)
            val delta = tempTonight - usual
            val points = when {
                delta >= maxOf(0.6, 2.5 * sd) -> 2
                delta >= maxOf(0.3, 1.5 * sd) -> 1
                else -> 0
            }
            signals += Signal(Kind.TEMPERATURE, points, when {
                delta >= 0.1 -> "${oneDecimal(delta)} °C warmer than your usual night"
                delta <= -0.1 -> "${oneDecimal(-delta)} °C cooler than your usual night"
                else -> "your usual"
            })
        }

        // variability falls and breathing quickens when the body is fighting something, often a night before you feel it
        val hrv = last.hrvMs
        val baseHrv = before.mapNotNull { it.hrvMs?.toDouble() }
        val usualHrv = Stats.median(baseHrv)
        if (hrv != null && baseHrv.size >= MIN_VITALS_NIGHTS && usualHrv != null && usualHrv > 0) {
            val usual: Double = usualHrv
            val spread = ((Stats.sd(baseHrv) ?: 0.0) / usual).coerceIn(0.08, 0.25)
            val drop = 1 - hrv / usual
            val points = when {
                drop >= maxOf(0.25, 2.5 * spread) -> 2
                drop >= maxOf(0.15, 1.5 * spread) -> 1
                else -> 0
            }
            val diff = hrv - usual.roundToInt()
            signals += Signal(Kind.HRV, points, when {
                diff <= -2 -> "$hrv ms, ${-diff} below your usual ${usual.roundToInt()}"
                diff >= 2 -> "$hrv ms, $diff above your usual ${usual.roundToInt()}"
                else -> "$hrv ms, your usual"
            })
        }
        val breaths = last.breaths
        val baseBreaths = before.mapNotNull { it.breaths }
        if (breaths != null && baseBreaths.size >= MIN_VITALS_NIGHTS) {
            val usual = Stats.median(baseBreaths)!!
            val sd = (Stats.sd(baseBreaths) ?: 0.4).coerceIn(0.4, 1.0)
            val delta = breaths - usual
            val points = when {
                delta >= maxOf(2.0, 2.5 * sd) -> 2
                delta >= maxOf(1.0, 1.5 * sd) -> 1
                else -> 0
            }
            signals += Signal(Kind.BREATHING, points, when {
                delta >= 0.5 -> "${oneDecimal(breaths)} a minute, ${oneDecimal(delta)} above your usual"
                delta <= -0.5 -> "${oneDecimal(breaths)} a minute, ${oneDecimal(-delta)} below your usual"
                else -> "${oneDecimal(breaths)} a minute, your usual"
            })
        }

        val usualScore = Stats.mean(before.map { it.score.toDouble() })
        if (usualScore != null) {
            val drop = usualScore - last.score
            signals += Signal(Kind.SLEEP, if (drop >= 20) 1 else 0,
                if (drop >= 10) "score ${last.score}, ${drop.roundToInt()} below your usual" else "score ${last.score}, about your usual")
        }

        val total = signals.sumOf { it.points }
        val distinct = signals.count { it.points > 0 }
        val level = when {
            total >= 4 || (total >= 3 && distinct >= 2) -> Level.MAJOR
            total >= 2 -> Level.MINOR
            else -> Level.CLEAR
        }
        return Result(level, signals, baseHr.size)
    }

    private fun oneDecimal(v: Double) = ((v * 10).roundToInt() / 10.0).toString()
}

/**
 * Calm and tension through the day, estimated from heart rate while you're still.
 *
 * A heart beating faster than your own sitting-still norm with no movement to explain it is the body's stress
 * response at work; one beating slower than that norm is rest. Each still minute is placed against the spread of
 * your own still minutes over the last two weeks: the lowest 30 % are "calm", the top 20 % "tense", the rest
 * "steady". Minutes with steps, and the [SETTLE_MIN] minutes after them, are left out.
 *
 * It's an estimate: without beat-to-beat timing the ring can't see heart-rate variability, and coffee, a meal, heat
 * or standing up raise a still heart rate too.
 */
object DayTension {
    /** Minutes after the last steps before heart rate counts as "still". */
    const val SETTLE_MIN = 5
    /** Still readings needed over the baseline days: a few days on any heart-rate profile. */
    const val MIN_BASELINE = 150
    /** Classified readings an hour needs before it gets a state (the sparsest heart-rate profile takes 2 an hour). */
    const val MIN_PER_HOUR = 2

    enum class State(val label: String) { CALM("Calm"), STEADY("Steady"), TENSE("Tense") }

    data class Baseline(val calmBelow: Double, val tenseAbove: Double, val samples: Int)

    data class Day(val calmMin: Int, val steadyMin: Int, val tenseMin: Int,
                   /** One entry per hour of the day, null where there weren't enough still minutes. */
                   val hourly: List<State?>,
                   /** The heart-rate baseline, or null when the day was read from heart-rate variability ([hrv]). */
                   val baseline: Baseline?, val hrv: HrvTension.Baseline? = null) {
        val total: Int get() = calmMin + steadyMin + tenseMin
        /** Share of the still readings in [s], 0–100. Shares, because how many readings there are depends on the heart-rate profile. */
        fun percent(s: State): Int = if (total == 0) 0 else (100.0 * listOf(calmMin, steadyMin, tenseMin)[s.ordinal] / total).roundToInt()
    }

    /**
     * Heart-rate minutes (epoch seconds → bpm) with no steps in that minute or the [SETTLE_MIN] before it. The ring
     * stores nothing for a quarter hour without a step, so a missing step record means still; the caller passes only
     * heart rate from times whose step history is known, and leaves out sleep ([asleep] = start..end ranges).
     */
    fun still(steps: Map<Long, Int>, heartRate: Map<Long, Int>, asleep: List<LongRange> = emptyList()): Map<Long, Int> =
        heartRate.filter { (t, bpm) ->
            bpm in 35..200 && (0..SETTLE_MIN).none { (steps[t - it * 60L] ?: 0) > 0 } && asleep.none { t in it }
        }

    fun baseline(stillBpm: Collection<Int>): Baseline? {
        if (stillBpm.size < MIN_BASELINE) return null
        val v = stillBpm.map { it.toDouble() }
        return Baseline(Stats.percentile(v, 0.30)!!, Stats.percentile(v, 0.80)!!, v.size)
    }

    /** [still] = today's still minutes (see [still]). A lone high or low reading is smoothed over its neighbours. */
    fun day(still: Map<Long, Int>, base: Baseline, zone: ZoneId): Day {
        val counts = Array(24) { IntArray(3) }
        for ((t, _) in still) {
            // median of the readings within two minutes either side, so one odd reading doesn't make a tense minute
            val near = (-2..2).mapNotNull { still[t + it * 60L] }.sorted()
            val bpm = near[near.size / 2].toDouble()
            val s = when { bpm <= base.calmBelow -> State.CALM; bpm > base.tenseAbove -> State.TENSE; else -> State.STEADY }
            counts[Instant.ofEpochSecond(t).atZone(zone).hour][s.ordinal]++
        }
        val hourly = counts.map { c ->
            val n = c.sum()
            when {
                n < MIN_PER_HOUR -> null
                c[State.TENSE.ordinal] * 2 > n -> State.TENSE
                c[State.CALM.ordinal] * 2 > n -> State.CALM
                else -> State.STEADY
            }
        }
        return Day(counts.sumOf { it[0] }, counts.sumOf { it[1] }, counts.sumOf { it[2] }, hourly, base)
    }
}

/**
 * Minutes of the day in each heart-rate zone, as a share of maximum heart rate. Maximum is estimated from age
 * (208 − 0.7 × age), which can be 10 bpm out for any one person, so the zones are a guide.
 */
object HeartZones {
    enum class Zone(val label: String, val from: Double) {
        WARM_UP("Warm-up", 0.50), EASY("Easy", 0.60), STEADY("Steady", 0.70), HARD("Hard", 0.80), PEAK("Peak", 0.90)
    }

    const val DEFAULT_AGE = 35

    fun maxHr(age: Int?): Int = (208 - 0.7 * (age ?: DEFAULT_AGE).coerceIn(10, 100)).roundToInt()

    data class Day(val maxHr: Int, /** Minutes per [Zone], in order. */ val minutes: List<Int>) {
        val total: Int get() = minutes.sum()
        /** Minutes at "Steady" or above: the ones that train the heart. */
        val trainingMin: Int get() = minutes.drop(Zone.STEADY.ordinal).sum()
    }

    fun zoneOf(bpm: Int, maxHr: Int): Zone? = Zone.entries.lastOrNull { bpm >= it.from * maxHr }

    /** Lowest bpm of [zone] for [maxHr]. */
    fun floor(zone: Zone, maxHr: Int): Int = kotlin.math.ceil(zone.from * maxHr).toInt()

    /**
     * [heartRate] = epoch seconds → bpm. Each reading counts for the time until the next one, so the totals mean the
     * same on every heart-rate profile, but for no more than twice the day's usual spacing (and at most half an hour):
     * one high reading before a gap in the data isn't ten minutes at that rate.
     */
    fun day(heartRate: Map<Long, Int>, maxHr: Int): Day {
        val seconds = LongArray(Zone.entries.size)
        val sorted = heartRate.entries.sortedBy { it.key }
        val gaps = sorted.zipWithNext { a, b -> (b.key - a.key).toDouble() }
        val cap = ((Stats.median(gaps) ?: 60.0) * 2).toLong().coerceIn(60L, 30 * 60L)
        sorted.forEachIndexed { i, (t, bpm) ->
            if (bpm !in 35..230) return@forEachIndexed
            val gap = (sorted.getOrNull(i + 1)?.key?.minus(t) ?: 60L).coerceIn(60L, cap)
            zoneOf(bpm, maxHr)?.let { seconds[it.ordinal] += gap }
        }
        return Day(maxHr, seconds.map { (it / 60.0).roundToInt() })
    }
}
