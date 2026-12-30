package panko.app.data

import panko.core.BatterySample
import java.time.LocalDate

/** What a minute value measures. [code] is what the database stores. */
enum class MinuteKind(val code: Int, val csvName: String) {
    STEPS(1, "steps"),
    SLEEP_CODE(2, "sleep_code"),
    HEART_RATE(3, "heart_rate"),
    MOTION(4, "motion"),
    /** Chip temperature in hundredths of a degree (see RingEvent.ChipTemperature). */
    TEMPERATURE(5, "temperature_centi"),
    /**
     * Rest windows (Panko firmware 1.209+): two minutes of pulse the ring measures by itself while the hand is still,
     * every ten minutes or so. Each value sits at the minute its window ended. REST_WINDOW is there for every window
     * (bit 0 a steady pulse, bit 1 an oxygen value, bit 2 cut short by movement); the rest only for steady ones.
     */
    REST_WINDOW(6, "rest_window"),
    /** Heart-rate variability over the window: RMSSD in ms (255 = 255 or more). */
    REST_HRV(7, "rest_hrv_ms"),
    REST_HEART_RATE(8, "rest_heart_rate"),
    /** Breaths a minute times 4. */
    BREATHS_X4(9, "breaths_x4"),
    /** Beat intervals that fit neither the rhythm nor a missed beat, percent. */
    IRREGULAR_PCT(10, "irregular_pct"),
    /** Blood oxygen, percent, from the red and infrared check that follows a steady window. */
    OXYGEN(11, "oxygen_pct"),
    /**
     * What the ring said about a heart-rate minute (Panko firmware 1.210+, see panko.core.HeartFilter.quality): the
     * minute's movement count, plus 0x100 when the reading was taken on a moving hand. Only stored when the ring sent
     * one. The heart rate itself stays in HEART_RATE whatever this says: what to show is decided when a screen is drawn.
     */
    HEART_QUALITY(12, "heart_quality"),
    ;

    companion object {
        fun of(code: Int): MinuteKind? = values().firstOrNull { it.code == code }
    }
}

/** One-off measurements and values the ring reports (spot heart rate, SpO2, battery …). */
enum class ReadingKind(val key: String) {
    HEART_RATE_SPOT("hr_spot"),
    SPO2("spo2"),
    BATTERY("battery"),
    FATIGUE("fatigue"),
    STRESS("stress"),
    /** The smart alarm was dismissed: the night's confirmed wake (v1 = 1). */
    WAKE_CONFIRMED("wake_confirmed"),
    /** A caffeinated drink logged from the tag sheet: v1 = mg, note = the drink; its tag has the same time. */
    CAFFEINE("caffeine"),
    /** Phone screen minutes around a night, at its onset: v1 = in the hour before sleep, v2 = in the half hour after waking. */
    SCREEN_NIGHT("screen_night"),
    /** How you feel this morning, 1 (awful) to 5 (great), for tuning Ready ([panko.core.ReadinessTuning]). */
    FEEL("feel"),
    /** A heart rate the phone worked out of one of the ring's periodic readings while the hand moved (trial): v1 = beats a minute. */
    HEART_RATE_MOVING("hr_moving"),
}

data class Reading(val utc: Long, val kind: String, val v1: Int, val v2: Int?, val v3: Int?, val note: String?)

data class DailyTotals(val steps: Int, val metres: Int, val kcal: Int)

data class Tag(val id: Long, val day: LocalDate, val name: String, val utc: Long)

/**
 * Read access to everything recorded about you. The phone's database implements it; so does [SyntheticStore], which
 * lets the same analysis code drive the screenshot tests and the demo mode without a ring.
 * Times are UTC seconds; minute keys are the start of the minute.
 */
interface HealthStore {
    fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int>
    fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int = 500): List<Reading>
    fun latest(kind: ReadingKind): Reading?
    fun dailyTotals(day: LocalDate): DailyTotals?
    fun tags(from: LocalDate, toInclusive: LocalDate): List<Tag>
    fun battery(fromUtc: Long, toUtc: Long): List<BatterySample> =
        readings(ReadingKind.BATTERY, fromUtc, toUtc, 5000).map { BatterySample(it.utc, it.v1, it.v2 == 1) }

    /** Readings you typed in from other devices ([ManualReading]), oldest first. */
    /** Saved activities ([panko.core.Workout]) that overlap this stretch, oldest first. */
    fun workouts(fromUtc: Long, toUtc: Long): List<panko.core.Workout.Record> = emptyList()
    fun manual(fromUtc: Long, toUtc: Long): List<panko.core.ManualReading> = emptyList()

    /** Stretches you marked as "ring not worn" that touch [fromUtc, toUtc), oldest first ([WornStore] leaves their readings out). */
    fun notWorn(fromUtc: Long, toUtc: Long): List<NotWorn> = emptyList()

    /** Your corrections to the night ending on the morning of [date] ([panko.core.NightEdits]), in the order made. */
    fun nightEdits(date: LocalDate): List<panko.core.NightEdits.Edit> = emptyList()

    /** Step history is complete up to this instant (the ring sent the day and it finished). */
    val historyCompleteUtc: Long
}
