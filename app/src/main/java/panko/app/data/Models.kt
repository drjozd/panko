package panko.app.data

import panko.core.ActivityAnalysis
import panko.core.BodySignals
import panko.core.CardioFitness
import panko.core.DayTension
import panko.core.Discoveries
import panko.core.HeartZones
import panko.core.HeartRateProfile
import panko.core.Naps
import panko.core.NightVitals
import panko.core.Readiness
import panko.core.RestMode
import panko.core.SleepHabits
import panko.core.SleepScorer
import panko.core.StepGoal
import panko.core.UsualRange
import java.time.LocalDate

/*
 * Plain state for each screen, computed by [Insights] off the main thread. Screens only draw these; they never
 * query the database or do arithmetic of their own, which keeps them easy to preview and to test with screenshots.
 */

/** A 0–100 score with a one-word verdict. */
data class Score(val value: Int, val verdict: String) {
    companion object {
        fun ready(v: Int) = Score(v, when { v >= 85 -> "Recovered"; v >= 70 -> "Good"; v >= 55 -> "Fair"; else -> "Take it easy" })
        fun sleep(v: Int) = Score(v, when { v >= 85 -> "Great"; v >= 70 -> "Good"; v >= 55 -> "Fair"; else -> "Poor" })
        fun activity(v: Int) = Score(v, when { v >= 85 -> "On track"; v >= 60 -> "Getting there"; v >= 30 -> "Light so far"; else -> "Just started" })
    }
}

data class TodayState(
    val date: LocalDate,
    val ready: ReadyCard,
    val sleep: SleepCard,
    val activity: ActivityCard,
    val heart: HeartCard,
    /** One plain sentence: the most useful thing to know this morning. */
    val insight: String?,
    val bedtime: SleepHabits.BedtimeWindow?,
    val tagsToday: List<Tag>,
    val tagSuggestions: List<String>,
    val naps: List<Naps.Nap>,
    /** Rest mode: on, or suggested this morning. Null when there is nothing to say about it. */
    val rest: RestCard? = null,
    /** One thing to do today ([panko.core.DailyAdvice]); also fills [insight] when nothing else does. */
    val advice: panko.core.DailyAdvice.Advice? = null,
    /** Ready tuned to how you feel, once learnt (shown in the Ready sheet with a reset); null before. */
    val tuning: panko.core.ReadinessTuning.Tuning? = null,
    /** What the day has made of the ring ([panko.core.DayShape]). */
    val shape: panko.core.DayShape.Shape,
)

/**
 * "How do you feel?": this morning's answer (1–5, null before one), the answers that count since the last reset,
 * and the tuning they gave ([panko.core.ReadinessTuning]); null tuning until there are enough.
 */
data class FeelState(val today: Int?, val answers: Int, val tuning: panko.core.ReadinessTuning.Tuning?)

/** [on] = rest mode is running; otherwise [advice] is a suggestion to start it. [reasons] = the raised body signals. */
data class RestCard(val on: Boolean, val advice: RestMode.Advice, val reasons: String?)

sealed class ReadyCard {
    data class Ready(val score: Score, val result: Readiness.Result) : ReadyCard()
    /** Not enough nights yet; [nightsToGo] more are needed. */
    data class Calibrating(val score: Score?, val nightsToGo: Int) : ReadyCard()
    data class Unavailable(val reason: String) : ReadyCard()
}

sealed class SleepCard {
    data class Night(val score: Score, val asleepMin: Int, val onsetUtc: Long, val wakeUtc: Long, val stages: IntArray,
                     val needMin: Int = 480) : SleepCard()
    data class None(val reason: String) : SleepCard()
}

data class ActivityCard(
    val score: Score,
    val steps: Int,
    val goal: Int,
    val km: Double,
    val kcal: Int,
    val activeMin: Int,
    /** Steps per hour, or null when the ring sent no per-minute history for today. */
    val hourly: IntArray?,
    val currentHour: Int,
    /** Where [goal] comes from; null on screens built before goals could adapt. */
    val goalWhy: StepGoal.Why? = null,
    /** Rest mode: the goal is shown for reference only. */
    val resting: Boolean = false,
)

data class HeartCard(
    val latestBpm: Int?,
    val latestUtc: Long?,
    val restingHr: Int?,
    val restingRange: UsualRange?,
    /** The day's lowest and highest, the same as on Body: readings a moving hand made up don't count. */
    val lowest: Int?,
    val highest: Int?,
    val spo2: Int?,
    val spo2Utc: Long?,
)

data class SleepState(
    val date: LocalDate,
    val night: NightDetail?,
    /** Why there is no night, when [night] is null. */
    val reason: SleepScorer.NoNight?,
    val week: List<NightBar>,
    val needMin: Int,
    val debt: SleepHabits.Debt?,
    val regularity: SleepHabits.Regularity?,
    val bedtime: SleepHabits.BedtimeWindow?,
    val discoveries: List<Discoveries.Finding>,
    val bodyClock: SleepHabits.BodyClock? = null,
    /** Tonight's caffeine plan; only for today, and only once you've logged a caffeinated drink. */
    val caffeine: CaffeineState? = null,
    /** Phone screen minutes around the last 7 nights; null until screen time has recorded one. */
    val screen: ScreenWeek? = null,
    /** Fix this night: your changes and the sleeps next to it; null while the night isn't synced. */
    val fix: NightFix? = null,
    /** Sleep as a signed balance over two weeks, and a bank-ahead plan while one is set. */
    val bank: panko.core.SleepBank.Balance? = null,
    val bankPlan: panko.core.SleepBank.Plan? = null,
    /** Paying back sleep owed: the next nights' plan and tonight's bedtime; null when little is owed. */
    val payback: panko.core.PaybackPlan.Plan? = null,
)

/** [edits] in the order made (the last one is what Undo removes); [neighbours] are (start, end) UTC seconds. */
/** A stretch [fromUtc, toUtc) you marked as "I wasn't wearing the ring": its readings are left out until you remove the mark. */
data class NotWorn(val fromUtc: Long, val toUtc: Long, val id: Long = 0)

data class NightFix(val edits: List<panko.core.NightEdits.Edit>, val neighbours: List<Pair<Long, Long>>)

/** One entry per night, oldest first; null where nothing was recorded. */
data class ScreenWeek(val dates: List<LocalDate>, val nights: List<panko.core.ScreenTime.Night?>) {
    val last: panko.core.ScreenTime.Night? get() = nights.lastOrNull()
}

/** [bedtimeFromWindow] false: no bedtime window yet, so the night start from Settings stands in for bedtime. */
data class CaffeineState(val plan: panko.core.Caffeine.Plan, val drinksToday: Int, val halfLifeH: Int, val bedtimeFromWindow: Boolean)

data class NightBar(val date: LocalDate, val asleepMin: Int?, val score: Int?)

data class NightDetail(
    val score: Score,
    val night: SleepScorer.Night,
    /** Heart-rate readings during the night as (minutes since onset, bpm). */
    val heartRate: List<Pair<Int, Int>>,
    val restingHr: Int?,
    /** From the night's rest windows (Panko firmware 1.209+); null on nights without them. */
    val vitals: NightVitals.Night? = null,
    /** Your usual variability and breathing over the four weeks before, when there are five nights of them. */
    val usualHrv: Int? = null,
    val usualBreaths: Double? = null,
    /** Minutes from the last steps to sleep ([panko.core.SleepLatency]); null when that can't be told. */
    val latencyMin: Int? = null,
    /** Times you were up in the night ([panko.core.NightWake]) as (start, end) minutes from onset. */
    val up: List<Pair<Int, Int>> = emptyList(),
)

data class HeartState(
    val date: LocalDate,
    val dayStartUtc: Long,
    val minutes: List<Pair<Long, Int>>,
    val spots: List<Pair<Long, Int>>,
    val lowest: Int?,
    val average: Int?,
    val highest: Int?,
    val restingHr: Int?,
    /** Resting heart rate night by night (date of the morning, bpm or null), last 30 nights. */
    val restingTrend: List<Pair<LocalDate, Int?>>,
    val restingRange: UsualRange?,
    val spo2: List<Pair<Long, Int>>,
    val profile: HeartRateProfile,
    val battery: BatteryOutlook,
    val temperature: TemperatureDay? = null,
    /** Last night against your baseline; null without a night ending on this date. */
    val signals: BodySignals.Result? = null,
    /** Calm and tension through the waking day; null with no still minutes or while [tensionLearning]. */
    val tension: DayTension.Day? = null,
    /** Not enough still heart-rate minutes over the last two weeks for a baseline yet. */
    val tensionLearning: Boolean = false,
    val cardio: CardioFitness.Result? = null,
    /** Today only: the predicted energy curve and the live level ([panko.core.EnergyCurve]). */
    val energy: EnergyState? = null,
    /** Variability: the 7-night average against your usual band; null on rings without rest windows. */
    val hrvStatus: panko.core.HrvStatus.Result? = null,
    /** The night heart-rate dip over the last 30 nights. */
    val nightDip: panko.core.NightDip.Trend? = null,
    /** Your readings from other devices and what Panko learnt from them; empty before the first one. */
    val yours: YourReadings = YourReadings(),
    /** Today only: the "How do you feel?" check-in. */
    val feel: FeelState? = null,
    /** The stretches of this day you marked as not worn. */
    val notWorn: List<NotWorn> = emptyList(),
    /**
     * Readings taken while the hand was moving that nothing stands by ([panko.core.HeartFilter.Cleaned.moving]): drawn
     * on the day's chart marked as such, and in none of the figures above.
     */
    val moving: List<Pair<Long, Int>> = emptyList(),
    /** Activities you started that touch this day, oldest first: drawn on the chart, in none of the figures above. */
    val activities: List<HeartActivity> = emptyList(),
    /** Lone readings far from the ones around them, left off the chart ([panko.core.HeartFilter.Reason.SPIKE]). */
    val spikes: Int = 0,
    /**
     * Heart rates the phone worked out of the ring's periodic readings while the hand moved
     * ([ReadingKind.HEART_RATE_MOVING], on trial): drawn on the chart, in none of the figures above.
     */
    val phoneMoving: List<Pair<Long, Int>> = emptyList(),
)

/**
 * An activity on the day's heart chart: its heart rate was worked out on the phone from the ring's streamed signal
 * ([panko.core.WorkoutHeart]), one value a minute here ([panko.core.Workout.perMinute]). [stream] is a recording with
 * no start and stop of your own (the all-day test recording, continuous reading): drawn as a line without a band.
 */
data class HeartActivity(val label: String, val startUtc: Long, val endUtc: Long, val line: List<Pair<Long, Int>>,
                         val average: Int?, val highest: Int?, val stream: Boolean = false)

/**
 * The readings you typed in ([panko.core.ManualReading]) and what Panko learnt from them: the chip-to-body
 * temperature model and how the ring's heart rate and blood oxygen compare with your devices.
 */
data class YourReadings(
    /** The last 30 days, newest first. */
    val recent: List<panko.core.ManualReading> = emptyList(),
    val temperature: panko.core.BodyTemperature.Model? = null,
    /** Temperature readings that couldn't be paired (no ring reading nearby, or off the finger). */
    val unpairedTemperatures: Int = 0,
    val heartRate: panko.core.RingAgreement.Result? = null,
    val oxygen: panko.core.RingAgreement.Result? = null,
)

/** [startAssumed]: no Ready score this morning, so the live level started at a middling value. */
data class EnergyState(val prediction: panko.core.EnergyCurve.Prediction, val gauge: panko.core.EnergyCurve.Gauge, val startAssumed: Boolean)

/**
 * The ring chip's temperature for a day. The chip reads warmer than skin and lags it, so what means something is the
 * night against your usual night: [night] is the median over the night ending this morning, [usual] the median of
 * up to 14 nights before it (null until there are 3).
 */
data class TemperatureDay(
    /** Readings in hundredths of a degree, for the sparkline. */
    val readings: List<Pair<Long, Int>>,
    val latest: Double?,
    val night: Double?,
    val usual: Double?,
    val nightsKnown: Int,
) {
    val deviation: Double? get() = if (night != null && usual != null) night - usual else null
}

data class BatteryOutlook(val percent: Int?, val charging: Boolean, val hoursLeft: Double?, val fullChargeHours: Double?)

data class ActivityState(
    val date: LocalDate,
    val card: ActivityCard,
    val day: ActivityAnalysis.Day?,
    val score: ActivityAnalysis.Score,
    val week: List<Pair<LocalDate, Int>>,
    val naps: List<Naps.Nap>,
    val zones: HeartZones.Day? = null,
)
