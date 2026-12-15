package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * One rest window (Panko firmware 1.209+): two minutes of pulse the ring measured by itself while the hand was still.
 * The values are null where the window found no steady pulse; [oxygen] where no check followed it or it gave no value.
 */
data class RestWindow(val endUtc: Long, val steady: Boolean, val rmssd: Int? = null, val bpm: Int? = null,
                      val breaths: Double? = null, val irregularPct: Int? = null, val oxygen: Int? = null)

/**
 * What a night's rest windows say: heart-rate variability, breathing rate, blood oxygen and how regular the beat was.
 *
 * Each figure is the middle value of the night's windows, so a few windows spoilt by a turn in bed don't move it.
 * Oxygen from this ring's sensor is steadier within a night than it is right in absolute terms (the same finger read
 * 81 % and 94 % minutes apart on 26 Nov 2026), so the dips below the night's own middle say more than the level.
 */
object NightVitals {
    /** Steady windows a night needs before a figure is given (40 minutes of sleep at one window in ten minutes). */
    const val MIN_WINDOWS = 4
    const val MIN_OXYGEN = 3
    /** A reading this many points under the night's middle value counts as a dip. */
    const val DIP_POINTS = 4
    /** A window with this share of beat intervals fitting neither the rhythm nor a missed beat is "irregular". */
    const val IRREGULAR_PCT = 20
    /** Steady windows needed before the night's rhythm is judged, and the share of them that must be irregular. */
    const val MIN_RHYTHM_WINDOWS = 6
    const val IRREGULAR_SHARE = 1.0 / 3

    data class Night(
        val windows: Int,
        val steady: Int,
        /** RMSSD in ms. */
        val hrvMs: Int?,
        val breaths: Double?,
        val oxygen: Int?,
        val oxygenLow: Int?,
        val oxygenDips: Int,
        val oxygenReadings: Int,
        val irregularWindows: Int,
        /** A third or more of the night's steady windows were irregular. */
        val irregular: Boolean,
    )

    /** The windows that ended between [onsetUtc] and [wakeUtc]. Null with none. */
    fun of(windows: Collection<RestWindow>, onsetUtc: Long, wakeUtc: Long): Night? {
        val night = windows.filter { it.endUtc in onsetUtc..wakeUtc }
        if (night.isEmpty()) return null
        val steady = night.filter { it.steady }
        fun middle(v: List<Double>, min: Int) = if (v.size >= min) Stats.median(v) else null
        val ox = night.mapNotNull { it.oxygen?.takeIf { v -> v in 70..100 } }
        val oxMid = middle(ox.map { it.toDouble() }, MIN_OXYGEN)
        val odd = steady.count { (it.irregularPct ?: 0) >= IRREGULAR_PCT }
        return Night(
            windows = night.size,
            steady = steady.size,
            hrvMs = middle(steady.mapNotNull { it.rmssd?.toDouble() }, MIN_WINDOWS)?.roundToInt(),
            breaths = middle(steady.mapNotNull { it.breaths }, MIN_WINDOWS)?.let { (it * 10).roundToInt() / 10.0 },
            oxygen = oxMid?.roundToInt(),
            oxygenLow = if (oxMid != null) ox.min() else null,
            oxygenDips = if (oxMid != null) ox.count { it <= oxMid - DIP_POINTS } else 0,
            oxygenReadings = ox.size,
            irregularWindows = odd,
            irregular = steady.size >= MIN_RHYTHM_WINDOWS && odd >= steady.size * IRREGULAR_SHARE,
        )
    }
}

/**
 * Calm and tension from heart-rate variability: the same three states as [DayTension], from the rest windows of the
 * waking day instead of the heart rate. A still body with little variation between beats is under load (stress, a
 * coming cold, caffeine, a hard session still being paid for); a lot of variation is rest. Each steady window is
 * placed against your own waking windows of the last two weeks: the lowest fifth is "tense", the top 30 % "calm".
 */
object HrvTension {
    /** Steady waking windows needed over the baseline days. */
    const val MIN_BASELINE = 40

    data class Baseline(val tenseBelow: Double, val calmAbove: Double, val samples: Int)

    fun baseline(rmssd: Collection<Int>): Baseline? {
        if (rmssd.size < MIN_BASELINE) return null
        val v = rmssd.map { it.toDouble() }
        return Baseline(Stats.percentile(v, 0.20)!!, Stats.percentile(v, 0.70)!!, v.size)
    }

    /** [windows] = today's steady waking windows: end time (epoch seconds) → RMSSD. */
    fun day(windows: Map<Long, Int>, base: Baseline, zone: ZoneId): DayTension.Day {
        val counts = Array(24) { IntArray(3) }
        for ((t, rmssd) in windows) {
            val s = when {
                rmssd < base.tenseBelow -> DayTension.State.TENSE
                rmssd >= base.calmAbove -> DayTension.State.CALM
                else -> DayTension.State.STEADY
            }
            counts[Instant.ofEpochSecond(t).atZone(zone).hour][s.ordinal]++
        }
        val hourly = counts.map { c ->
            val n = c.sum()
            when {
                n < DayTension.MIN_PER_HOUR -> null
                c[DayTension.State.TENSE.ordinal] * 2 > n -> DayTension.State.TENSE
                c[DayTension.State.CALM.ordinal] * 2 > n -> DayTension.State.CALM
                else -> DayTension.State.STEADY
            }
        }
        return DayTension.Day(counts.sumOf { it[0] }, counts.sumOf { it[1] }, counts.sumOf { it[2] }, hourly, null, base)
    }
}

/**
 * Cardio fitness: an estimate of VO2 max, the most oxygen your body can use, in ml per kg a minute.
 *
 * From the ratio of maximum to resting heart rate (Uth, Sørensen, Overgaard and Pedersen, 2004):
 * VO2 max ≈ 15.3 × HRmax / HRrest. Maximum heart rate is estimated from age ([HeartZones.maxHr]); resting heart rate
 * is the average while asleep over the last two weeks, which sits close to the awake, lying-down value the formula
 * was built on (the night's lowest would flatter the result). No walk or run is measured, so the number is rough:
 * what means something is how it moves over the weeks, because a fitter heart rests slower.
 */
object CardioFitness {
    const val MIN_NIGHTS = 5
    const val RECENT_DAYS = 14L
    const val WEEKS = 8

    data class Result(
        val vo2: Double,
        val restingHr: Int,
        val maxHr: Int,
        val nights: Int,
        /** Against the two weeks that ended four weeks ago; null without enough nights there. */
        val change: Double?,
        /** One value per week, oldest first, for the weeks with at least three nights. */
        val weekly: List<Pair<LocalDate, Double>>,
        /** No age is set: [maxHr] assumes [HeartZones.DEFAULT_AGE]. */
        val ageAssumed: Boolean = false,
    )

    fun vo2max(restingHr: Double, maxHr: Int): Double = 15.3 * maxHr / restingHr

    private fun rest(n: NightSummary): Double? = (n.averageHr ?: n.restingHr)?.takeIf { it in 30..120 }?.toDouble()

    private fun window(nights: List<NightSummary>, from: LocalDate, to: LocalDate, min: Int): Double? {
        val v = nights.filter { it.date > from && it.date <= to }.mapNotNull(::rest)
        return if (v.size >= min) Stats.median(v) else null
    }

    fun assess(today: LocalDate, nights: List<NightSummary>, age: Int?): Result? {
        val maxHr = HeartZones.maxHr(age)
        if (maxHr <= 0) return null
        val recent = nights.filter { it.date > today.minusDays(RECENT_DAYS) && it.date <= today }.mapNotNull(::rest)
        val now = window(nights, today.minusDays(RECENT_DAYS), today, MIN_NIGHTS) ?: return null
        val before = window(nights, today.minusDays(28 + RECENT_DAYS), today.minusDays(28), MIN_NIGHTS)
        val weekly = (WEEKS - 1 downTo 0).mapNotNull { w ->
            val end = today.minusDays(7L * w)
            window(nights, end.minusDays(7), end, 3)?.let { end to round1(vo2max(it, maxHr)) }
        }
        val vo2 = vo2max(now, maxHr)
        return Result(round1(vo2), now.roundToInt(), maxHr, recent.size, before?.let { round1(vo2 - vo2max(it, maxHr)) }, weekly, age == null)
    }

    private fun round1(v: Double) = (v * 10).roundToInt() / 10.0
}

/**
 * A step goal that follows you: a little above what you usually walk, lower on a morning your body asks for rest,
 * higher on a morning it's ready for more.
 *
 * Usual = the middle of your worn days among the last 14. The goal is 10 % above it, times 0.8 when Ready is under
 * 55, times 1.15 when it's 85 or more, rounded to 250 steps and kept between 3,000 and 20,000. With fewer than seven
 * worn days it stays at the goal you set.
 */
object StepGoal {
    const val MIN = 3_000
    const val MAX = 20_000
    const val MIN_DAYS = 7
    /** A day with fewer steps than this wasn't worn (or was spent ill in bed): it says nothing about your usual. */
    const val WORN_DAY_STEPS = 1_000
    const val STRETCH = 1.10
    const val EASY = 0.8
    const val PUSH = 1.15

    enum class Why(val label: String) {
        FIXED("Your goal"), LEARNING("Your goal, until a week of days is in"), USUAL("A little above your usual"),
        EASY("Lowered: your body is asking for an easier day"), PUSH("Raised: you're ready for more"),
    }

    data class Goal(val steps: Int, val usual: Int?, val why: Why)

    /** [pastDays] = steps of the complete days before today, any order (at most 14 are worth passing). */
    fun adaptive(pastDays: Collection<Int>, ready: Int?, fixed: Int): Goal {
        val worn = pastDays.filter { it >= WORN_DAY_STEPS }
        if (worn.size < MIN_DAYS) return Goal(fixed, null, Why.LEARNING)
        val usual = Stats.median(worn.map { it.toDouble() })!!
        val (factor, why) = when {
            ready != null && ready < 55 -> EASY to Why.EASY
            ready != null && ready >= 85 -> PUSH to Why.PUSH
            else -> 1.0 to Why.USUAL
        }
        val steps = ((usual * STRETCH * factor / 250).roundToInt() * 250).coerceIn(MIN, MAX)
        return Goal(steps, usual.roundToInt(), why)
    }
}

/**
 * How long you took to fall asleep: from the last steps before the night to the moment your heart settled at its
 * sleeping rate (two readings in a row within 8 bpm, or 12 %, of the night's lower quarter: the test [SleepScorer]
 * uses to tell the sofa from sleep). Lying still is not sleep, so the moment movement stops can't be used.
 *
 * It counts reading or scrolling in bed as trying to sleep, and it is only as fine as the heart-rate readings: ten
 * minutes with the rest windows of firmware 1.209. Null when it can't be told: no steps in the three hours before
 * sleep, fewer than two readings in the half hour after the last steps, or a heart that never settled in two hours.
 */
object SleepLatency {
    const val LOOK_BACK_S = 3 * 3600L
    const val SETTLE_WITHIN_S = 2 * 3600L
    const val DENSE_WITHIN_S = 30 * 60L

    /** [heartRate] must cover from [LOOK_BACK_S] before [onsetUtc] to [wakeUtc]. */
    fun minutes(onsetUtc: Long, wakeUtc: Long, steps: Map<Long, Int>, heartRate: Map<Long, Int>): Int? {
        val last = steps.filter { it.value > 0 && it.key >= onsetUtc - LOOK_BACK_S && it.key < onsetUtc }.keys.maxOrNull() ?: return null
        val still = last + 60
        val asleep = heartRate.filter { it.key in onsetUtc until wakeUtc && it.value in 30..220 }.values.map { it.toDouble() }
        val level = Stats.percentile(asleep, 0.25) ?: return null
        val threshold = level + maxOf(8.0, level * 0.12)
        val after = heartRate.filter { it.key >= still && it.key < still + SETTLE_WITHIN_S && it.value in 30..220 }.entries.sortedBy { it.key }
        if (after.count { it.key < still + DENSE_WITHIN_S } < 2) return null
        val i = (0 until after.size - 1).firstOrNull { after[it].value <= threshold && after[it + 1].value <= threshold } ?: return null
        return ((after[i].key - still) / 60).toInt().coerceAtLeast(0)
    }
}

/**
 * The morning note: one notification on a morning when last night's signals are strong, in either direction, and
 * none otherwise. "Strain" when the body signals read [BodySignals.Level.MAJOR]. "Primed" when nothing is raised,
 * Ready is 85 or more with its baseline learned, and resting heart rate or heart-rate variability is on the good
 * side of your usual.
 */
object MorningNote {
    data class Note(val primed: Boolean, val title: String, val text: String)

    fun of(signals: BodySignals.Result?, ready: Readiness.Result?): Note? {
        if (signals != null && signals.level == BodySignals.Level.MAJOR) {
            val raised = signals.raised.joinToString("; ") { "${it.kind.label.lowercase()} ${it.detail}" }
            return Note(false, "Strong signs of strain overnight", "$raised. Worth an easier day.")
        }
        if (ready == null || ready.calibrating || ready.score < 85) return null
        if (signals == null || signals.learning || signals.raised.isNotEmpty()) return null
        val good = ready.contributors.filter { (it.part == Readiness.Part.RESTING_HR || it.part == Readiness.Part.HRV) && it.value >= 95 }
        if (good.isEmpty()) return null
        val parts = ready.contributors.filter { it.part in setOf(Readiness.Part.RESTING_HR, Readiness.Part.HRV, Readiness.Part.SLEEP) }
            .joinToString("; ") { "${it.part.label.lowercase()} ${it.detail}" }
        return Note(true, "Ready ${ready.score}: a good day to go for it", "$parts.")
    }
}

/**
 * Rest mode: when your body shows strain you can put the goals away for a while. While it's on Panko sets no step
 * goal, sends no move reminders and shows recovery instead of activity. It is suggested, never switched on for you:
 * on a morning with strong signs of strain, or on the second morning running with minor ones. Once the signals have
 * read as usual again on a morning, Panko suggests ending it.
 */
object RestMode {
    enum class Advice { NONE, SUGGEST_START, SUGGEST_END }

    /** [today] / [yesterday] = body signals for the night ending that morning (null without a night). */
    fun advice(on: Boolean, today: BodySignals.Result?, yesterday: BodySignals.Result?): Advice {
        val level = today?.takeUnless { it.learning }?.level
        val before = yesterday?.takeUnless { it.learning }?.level
        return when {
            on -> if (level == BodySignals.Level.CLEAR) Advice.SUGGEST_END else Advice.NONE
            level == BodySignals.Level.MAJOR -> Advice.SUGGEST_START
            level == BodySignals.Level.MINOR && before != null && before != BodySignals.Level.CLEAR -> Advice.SUGGEST_START
            else -> Advice.NONE
        }
    }
}
