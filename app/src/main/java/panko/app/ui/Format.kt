package panko.app.ui

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Every number and time Panko shows goes through here, so they read the same everywhere. Durations shown as values
 * are short ("41m", "1h 6m", "36h"); inside a sentence they are words ("up to 45 seconds").
 */
object Format {
    /** 10.6 MB, 840 KB, 12 bytes. */
    fun bytes(b: Long): String = when {
        b >= 1_000_000 -> "%.1f MB".format(b / 1_000_000.0)
        b >= 1_000 -> "${(b + 500) / 1_000} KB"
        else -> "$b bytes"
    }

    private val hm = DateTimeFormatter.ofPattern("HH:mm")
    private val dayMonth = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
    private val weekday = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())

    fun time(utc: Long, zone: ZoneId): String = Instant.ofEpochSecond(utc).atZone(zone).format(hm)

    /** For estimates (sleep onset, wake-up): to the nearest 5 minutes, which is as precise as they are. */
    fun approxTime(utc: Long, zone: ZoneId): String {
        val t = Instant.ofEpochSecond(utc).atZone(zone)
        return clock(((t.hour * 60 + t.minute + 2) / 5) * 5)
    }

    /** "23:05–06:40": both ends of an estimate to the nearest 5 minutes. */
    fun approxRange(startUtc: Long, endUtc: Long, zone: ZoneId): String = "${approxTime(startUtc, zone)}–${approxTime(endUtc, zone)}"

    /**
     * Minutes between the two rounded times, so a duration shown next to [approxRange] always matches it
     * (23:05–06:40 is 7h 35m, never 7h 33m).
     */
    fun approxSpanMin(startUtc: Long, endUtc: Long): Int = (rounded(endUtc) - rounded(startUtc)).toInt()

    private fun rounded(utc: Long): Long = Math.floorDiv(Math.floorDiv(utc, 60L) + 2, 5L) * 5

    /** Minutes of day as "22:15". */
    fun clock(minuteOfDay: Int): String = "%02d:%02d".format(Math.floorMod(minuteOfDay, 1440) / 60, Math.floorMod(minuteOfDay, 1440) % 60)

    /** "7h 12m", "8h", "45m". */
    fun duration(min: Int): String = panko.core.SleepScorer.formatDuration(min)

    fun steps(n: Int): String = "%,d".format(n)

    /** Compact step count for chart labels: "8k", "12.5k", "950". */
    fun stepsShort(n: Int): String = when {
        n < 1000 -> "$n"
        n % 1000 == 0 -> "${n / 1000}k"
        else -> "%.1fk".format(n / 1000.0).replace(".0k", "k")
    }

    /** Two-letter weekday for chart axes: "Mo", "Tu". */
    fun weekday2(date: LocalDate): String =
        date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault()).take(2)

    fun km(km: Double): String = if (km < 10) "%.1f km".format(km) else "${km.roundToInt()} km"

    fun ago(utc: Long, nowUtc: Long): String {
        val d = nowUtc - utc
        return when {
            d < 90 -> "just now"
            d < 3600 -> "${d / 60}m ago"
            d < 86_400 -> "${d / 3600}h ago"
            else -> "${d / 86_400}d ago"
        }
    }

    /** "Today", "Yesterday" or "Mon 26 Oct". */
    fun day(date: LocalDate, today: LocalDate): String = when (date) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> date.format(dayMonth)
    }

    /** The night that ends on the morning of [date]: "Last night" or "Sun 25 → Mon 26". */
    fun night(date: LocalDate, today: LocalDate): String =
        if (date == today) "Last night" else "${date.minusDays(1).format(DateTimeFormatter.ofPattern("EEE d"))} → ${date.format(DateTimeFormatter.ofPattern("EEE d"))}"

    fun longDate(date: LocalDate): String = date.format(weekday)

    /** "Tue 27 Oct": under "Today" or "Yesterday" in a tab's header. */
    fun shortDate(date: LocalDate): String = date.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))

    /** The night ending on the morning of [date]: "Mon 26 → Tue 27". */
    fun nightRange(date: LocalDate): String =
        "${date.minusDays(1).format(DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()))} → ${date.format(DateTimeFormatter.ofPattern("EEE d", Locale.getDefault()))}"

    fun hours(h: Double): String = when {
        h >= 48 -> "${(h / 24).roundToInt()} days"
        else -> "${h.roundToInt()} hours"
    }
}
