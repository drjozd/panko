package panko.app.data

import panko.core.HeartRateProfile
import panko.core.SyntheticLife
import java.time.Instant
import java.time.LocalDate
import kotlin.random.Random

/**
 * A [HealthStore] filled from [SyntheticLife] instead of a ring: weeks of believable steps, heart rate, spot checks,
 * battery and tags, ending at [nowUtc]. Drives the screenshot tests, so every screen is checked with realistic data.
 */
class SyntheticStore(
    private val life: SyntheticLife,
    private val nowUtc: Long,
    private val profile: HeartRateProfile = HeartRateProfile.DETAILED,
    /** Days (by date) whose step history is missing, like the V116 firmware bug. */
    private val noStepHistory: Set<LocalDate> = emptySet(),
    /** The ring's rest windows (Panko firmware 1.209+): night vitals and calm and tension from variability. */
    private val restWindows: Boolean = true,
    /** Readings typed in from other devices ([panko.core.ManualReading]); none unless a test gives some. */
    private val typedIn: List<panko.core.ManualReading> = emptyList(),
    /** Saved activities; none unless a test gives some. */
    private val saved: List<panko.core.Workout.Record> = emptyList(),
) : HealthStore {
    override fun workouts(fromUtc: Long, toUtc: Long) = saved.filter { it.startUtc < toUtc && it.endUtc > fromUtc }.sortedBy { it.startUtc }

    override fun manual(fromUtc: Long, toUtc: Long) = typedIn.filter { it.utc in fromUtc until toUtc }.sortedBy { it.utc }

    private val zone = life.zone

    override val historyCompleteUtc: Long get() = nowUtc

    private fun clip(to: Long) = minOf(to, nowUtc - Math.floorMod(nowUtc, 60L))

    override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> = when (kind) {
        MinuteKind.STEPS -> life.stepMinutes(fromUtc, clip(toUtc)).filterKeys { dateOf(it) !in noStepHistory }
        MinuteKind.HEART_RATE -> life.heartRateReadings(fromUtc, clip(toUtc)) { t -> if (isNight(t)) profile.nightMin else profile.dayMin }
        // the ring chip every 5 minutes: warmer and steadier in bed, each night a little different
        MinuteKind.TEMPERATURE -> buildMap {
            var t = fromUtc - Math.floorMod(fromUtc, 300L) + 300
            while (t < clip(toUtc)) {
                val night = Random(dateOf(t - 43_200).toEpochDay()).nextDouble(-0.35, 0.35)
                val c = if (isNight(t)) 33.6 + night + Random(t).nextDouble(-0.05, 0.05)
                    else 31.6 + 0.6 * kotlin.math.sin(t / 5400.0) + Random(t).nextDouble(-0.2, 0.2)
                put(t, Math.round(c * 100).toInt()); t += 300
            }
        }
        MinuteKind.REST_WINDOW, MinuteKind.REST_HRV, MinuteKind.REST_HEART_RATE, MinuteKind.BREATHS_X4, MinuteKind.IRREGULAR_PCT,
        MinuteKind.OXYGEN -> if (restWindows) rest(kind, fromUtc, clip(toUtc)) else emptyMap()
        else -> emptyMap()
    }

    /**
     * The ring's rest windows as firmware 1.209 takes them: one every ten minutes through the night (an oxygen figure
     * with every third), one every twenty at the desk. Each night sits a little above or below the usual.
     */
    private fun rest(kind: MinuteKind, from: Long, to: Long): Map<Long, Int> = buildMap {
        var t = from - Math.floorMod(from, 600L) + if (Math.floorMod(from, 600L) == 0L) 0 else 600
        while (t < to) {
            val hour = Instant.ofEpochSecond(t).atZone(zone).hour
            val asleep = hour >= 23 || hour < 7
            val desk = (hour in 9..11 || hour in 14..16) && t % 1200 == 0L
            if (asleep || desk) {
                val night = Random(dateOf(t - 43_200).toEpochDay() * 13)
                val r = Random(t)
                val oxygen = asleep && t % 1800 == 0L
                val v = when (kind) {
                    MinuteKind.REST_WINDOW -> 1 or (if (oxygen) 2 else 0)
                    MinuteKind.REST_HRV -> if (asleep) 52 + night.nextInt(-6, 7) + r.nextInt(-5, 6) else 40 + r.nextInt(-14, 15) - (if (hour >= 14) 5 else 0)
                    MinuteKind.REST_HEART_RATE -> if (asleep) 55 + r.nextInt(-3, 4) else 66 + r.nextInt(-5, 6)
                    MinuteKind.BREATHS_X4 -> 56 + night.nextInt(-2, 3) + r.nextInt(-2, 3)
                    MinuteKind.IRREGULAR_PCT -> r.nextInt(0, 5)
                    MinuteKind.OXYGEN -> if (!oxygen) null else if (r.nextInt(16) == 0) 90 else 95 + r.nextInt(-1, 3)
                    else -> null
                }
                if (v != null) put(t, v)
            }
            t += 600
        }
    }

    override fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int): List<Reading> {
        val out = mutableListOf<Reading>()
        var day = dateOf(fromUtc)
        while (day.atStartOfDay(zone).toEpochSecond() < clip(toUtc)) {
            val r = Random(day.toEpochDay())
            when (kind) {
                ReadingKind.HEART_RATE_SPOT -> for (h in listOf(9, 13, 17)) {
                    val t = day.atTime(h, r.nextInt(0, 50)).atZone(zone).toEpochSecond()
                    life.heartRateAt(t - Math.floorMod(t, 60L))?.let { out += Reading(t, kind.key, it, null, null, null) }
                }
                ReadingKind.SPO2 -> {
                    val t = day.atTime(8, r.nextInt(0, 50)).atZone(zone).toEpochSecond()
                    out += Reading(t, kind.key, 96 + r.nextInt(0, 3), null, null, null)
                }
                ReadingKind.BATTERY -> {
                    // charged every other morning at 07:30, then about 1.6 % an hour
                    for (h in 0 until 24) {
                        val t = day.atTime(h, 0).atZone(zone).toEpochSecond()
                        val sinceCharge = ((t - lastCharge(t)) / 3600.0)
                        out += Reading(t, kind.key, (100 - sinceCharge * 1.6).toInt().coerceAtLeast(3), 0, null, profile.name)
                    }
                }
                ReadingKind.SCREEN_NIGHT -> {
                    val (before, after) = screen(day)
                    out += Reading(day.atTime(22, 50).atZone(zone).toEpochSecond(), kind.key, before, after, null, null)
                }
                else -> {}
            }
            day = day.plusDays(1)
        }
        return out.filter { it.utc in fromUtc until clip(toUtc) }.sortedByDescending { it.utc }.take(limit)
    }

    private fun lastCharge(t: Long): Long {
        var d = dateOf(t)
        while (true) {
            val c = d.atTime(7, 30).atZone(zone).toEpochSecond()
            if (d.toEpochDay() % 2 == 0L && c <= t) return c
            d = d.minusDays(1)
        }
    }

    override fun latest(kind: ReadingKind): Reading? = readings(kind, nowUtc - 3 * 86_400, nowUtc + 1, 1).firstOrNull()

    override fun dailyTotals(day: LocalDate): DailyTotals? {
        val from = day.atStartOfDay(zone).toEpochSecond()
        if (from > nowUtc) return null
        val steps = life.stepMinutes(from, clip(day.plusDays(1).atStartOfDay(zone).toEpochSecond())).values.sum()
        return DailyTotals(steps, (steps * 0.74).toInt(), (steps * 0.041).toInt())
    }

    override fun tags(from: LocalDate, toInclusive: LocalDate): List<Tag> {
        val out = mutableListOf<Tag>()
        var d = from
        var id = 1L
        while (!d.isAfter(toInclusive) && d.atStartOfDay(zone).toEpochSecond() <= nowUtc) {
            val r = Random(d.toEpochDay() * 31)
            val t = d.atTime(15, 0).atZone(zone).toEpochSecond()
            if (r.nextInt(3) == 0) out += Tag(id++, d, "Late coffee", t)
            if (r.nextInt(4) == 0) out += Tag(id++, d, "Alcohol", t + 3600 * 5)
            if (life.plan(d).runs.isNotEmpty()) out += Tag(id++, d, "Workout", t + 3600 * 3)
            // a coffee most mornings, a tea some afternoons (logged with the quick caffeine buttons)
            if (r.nextInt(6) != 0) out += Tag(id++, d, "Coffee", t - 3600 * 6 - 1800)
            if (r.nextInt(2) == 0) out += Tag(id++, d, "Tea", t + 1800)
            if (screen(d).first >= panko.core.ScreenTime.LATE_MIN) out += Tag(id++, d, panko.core.ScreenTime.LATE_TAG, t + 7 * 3600 + 3000)
            d = d.plusDays(1)
        }
        return out
    }

    /** Phone minutes before the night that starts on the evening of [d], and after waking from it. */
    private fun screen(d: LocalDate): Pair<Int, Int> { val r = Random(d.toEpochDay() * 7); return r.nextInt(5, 55) to r.nextInt(0, 20) }

    private fun dateOf(t: Long): LocalDate = Instant.ofEpochSecond(t).atZone(zone).toLocalDate()

    private fun isNight(t: Long): Boolean { val h = Instant.ofEpochSecond(t).atZone(zone).hour; return h >= 22 || h < 8 }
}
