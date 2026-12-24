package panko.app.data

import panko.core.HeartFilter
import panko.core.OffFinger
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * What Panko writes to Android Health Connect, as plain values: [HealthConnectSync] turns them into Health Connect
 * records. Kept apart from the Health Connect library so the choices (what counts, what is left out) are tested on the
 * JVM like the rest of the analysis.
 *
 * Everything reads through [WornStore], so heart rate, rest windows and sleep from when the ring lay off the finger
 * (chip under 30 °C) never leave the phone; heart rates go through [HeartFilter] (lone spikes and a moving hand's
 * readings that nothing stands by stay out), exactly as the screens show them. Each item has a stable [Item.key]: writing it again replaces
 * the earlier copy instead of adding a second one.
 */
object HealthExport {
    sealed class Item { abstract val key: String }

    /** One hour's heart-rate readings (Health Connect keeps heart rate as series). */
    data class HeartRate(val hourStartUtc: Long, val samples: List<Pair<Long, Int>>) : Item() { override val key = "panko-hr-$hourStartUtc" }
    /** The night's resting heart rate, as Panko works it out, at wake time. */
    data class RestingHeartRate(val date: LocalDate, val utc: Long, val bpm: Int) : Item() { override val key = "panko-rhr-$date" }
    /** A steady rest window's RMSSD. */
    data class Hrv(val utc: Long, val rmssdMs: Double) : Item() { override val key = "panko-hrv-$utc" }
    data class Breathing(val utc: Long, val perMinute: Double) : Item() { override val key = "panko-rr-$utc" }
    /** Blood oxygen: a rest window's check ([spot] false) or a reading you asked for. */
    data class Oxygen(val utc: Long, val percent: Int, val spot: Boolean) : Item() {
        override val key = if (spot) "panko-spo2spot-$utc" else "panko-spo2-$utc"
    }
    /** A night with its stages as runs: (start, end exclusive, SleepScorer stage). */
    data class Sleep(val date: LocalDate, val startUtc: Long, val endUtc: Long, val stages: List<Triple<Long, Long, Int>>) : Item() {
        override val key = "panko-sleep-$date"
    }
    /** Steps in a quarter hour (the ring's own block size). */
    data class Steps(val startUtc: Long, val endUtc: Long, val count: Int) : Item() { override val key = "panko-steps-$startUtc" }

    /** A reading you took with another device and typed in; written as entered by hand, not by the ring. */
    data class Manual(val reading: panko.core.ManualReading) : Item() { override val key = key(reading.id) }

    /** The client id of a typed-in reading, also used to delete it from Health Connect. */
    fun key(manualId: Long) = "panko-manual-$manualId"

    /** Health Connect's accepted ranges. */
    const val HRV_MAX_MS = 200.0
    const val STEP_BLOCK_S = 15 * 60L
    /** The rest windows' oxygen figure below this is left out: on this sensor such a value is more likely noise. */
    const val OXYGEN_MIN = 80

    /**
     * Everything measured in [fromUtc, toUtc). [toUtc] should be no later than the store's complete history, so a
     * half-synced day isn't written as a quiet one. [insights] scores the nights (pass the same store and zone).
     */
    fun items(store: HealthStore, insights: Insights, zone: ZoneId, fromUtc: Long, toUtc: Long): List<Item> {
        val worn = if (store is WornStore) store else WornStore(store)
        val out = ArrayList<Item>()

        val hr = HeartFilter.clean(worn.minutes(MinuteKind.HEART_RATE, fromUtc, toUtc),
            worn.minutes(MinuteKind.STEPS, fromUtc - 600, toUtc + 600), worn.minutes(MinuteKind.HEART_QUALITY, fromUtc, toUtc)).shown
        hr.filter { it.second in 30..220 }.groupBy { it.first - Math.floorMod(it.first, 3600L) }.toSortedMap()
            .forEach { (hour, samples) -> out += HeartRate(hour, samples) }

        val windows = worn.minutes(MinuteKind.REST_WINDOW, fromUtc, toUtc)
        if (windows.isNotEmpty()) {
            val hrv = worn.minutes(MinuteKind.REST_HRV, fromUtc, toUtc); val bpm = worn.minutes(MinuteKind.REST_HEART_RATE, fromUtc, toUtc)
            val breaths = worn.minutes(MinuteKind.BREATHS_X4, fromUtc, toUtc); val oxygen = worn.minutes(MinuteKind.OXYGEN, fromUtc, toUtc)
            for ((t, flags) in windows.toSortedMap()) {
                val perMin = breaths[t]?.let { it / 4.0 }
                if (flags and 1 == 0 || OffFinger.implausibleWindow(bpm[t], perMin)) continue
                hrv[t]?.takeIf { it in 1..HRV_MAX_MS.toInt() }?.let { out += Hrv(t, it.toDouble()) }
                perMin?.takeIf { it > 0 }?.let { out += Breathing(t, it) }
                oxygen[t]?.takeIf { flags and 2 != 0 && it in OXYGEN_MIN..100 }?.let { out += Oxygen(t, it, spot = false) }
            }
        }
        for (r in store.readings(ReadingKind.SPO2, fromUtc, toUtc, 5000)) if (r.v1 in OXYGEN_MIN..100) out += Oxygen(r.utc, r.v1, spot = true)

        // nights that ended inside the range
        var d = Instant.ofEpochSecond(fromUtc).atZone(zone).toLocalDate()
        val last = Instant.ofEpochSecond(toUtc).atZone(zone).toLocalDate()
        while (!d.isAfter(last)) {
            val n = insights.night(d).nightOrNull
            if (n != null && n.wakeUtc in fromUtc..toUtc) {
                out += Sleep(d, n.onsetUtc, n.wakeUtc, runs(n.stages, n.onsetUtc))
                insights.summary(d)?.restingHr?.let { out += RestingHeartRate(d, n.wakeUtc, it) }
            }
            d = d.plusDays(1)
        }

        val steps = store.minutes(MinuteKind.STEPS, fromUtc, toUtc)
        steps.entries.filter { it.value > 0 }.groupBy { it.key - Math.floorMod(it.key, STEP_BLOCK_S) }.toSortedMap().forEach { (start, mins) ->
            val end = start + STEP_BLOCK_S
            if (end <= toUtc) out += Steps(start, end, mins.sumOf { it.value })
        }
        // readings you typed in: Health Connect has no record for a temperature's context, so only the value goes
        for (r in store.manual(fromUtc, toUtc)) if (r.id != 0L) out += Manual(r)
        return out
    }

    /** A night's minute stages as runs, each (start, end exclusive, stage). */
    fun runs(stages: IntArray, onsetUtc: Long): List<Triple<Long, Long, Int>> {
        val out = ArrayList<Triple<Long, Long, Int>>()
        var i = 0
        while (i < stages.size) {
            var j = i
            while (j < stages.size && stages[j] == stages[i]) j++
            out += Triple(onsetUtc + i * 60L, onsetUtc + j * 60L, stages[i])
            i = j
        }
        return out
    }

    /** Where the next export starts: two days before the last one ended (late history, nights scored later), at most [MAX_DAYS] back. */
    fun from(lastExportedUntilUtc: Long, nowUtc: Long): Long = maxOf(lastExportedUntilUtc - 2 * 86_400L, nowUtc - MAX_DAYS * 86_400L)

    const val MAX_DAYS = 30L
}
