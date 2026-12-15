package panko.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

/**
 * The smart alarm's decision: within the wake window before your latest wake time, ring at the first good moment;
 * always ring at the deadline. An estimate. The ring has a still-hand heart-rate reading only about every 10 minutes, so
 * the decision leans on movement (the minute movement score, 0–60 moving seconds a minute, from the accelerometer
 * stream) and uses heart rate when a reading is there.
 *
 * A good moment, never before the window starts:
 *  - a movement burst: a minute well above how still you were in the two hours before the window, or a few restless
 *    minutes in a row;
 *  - heart rate up on the night's settled level (the median of the two hours before the window);
 *  - a light or REM guess from [SleepStager] for this minute together with a stir (any movement in the last 2 minutes).
 *    The guess alone isn't enough: most minutes of a night are light sleep.
 */
object WakeWindow {
    enum class Reason { DEADLINE, MOVEMENT, HEART_RATE, LIGHT_SLEEP }

    data class Input(
        val windowStartUtc: Long,
        val deadlineUtc: Long,
        val nowUtc: Long,
        /** Minute start (UTC seconds) → moving seconds in that minute. */
        val motion: Map<Long, Int> = emptyMap(),
        /** Minute start (UTC seconds) → bpm, from any source. */
        val heartRate: Map<Long, Int> = emptyMap(),
        /** [SleepStager]'s stage for the latest minute, if there's a night to stage. */
        val stageNow: Int? = null,
    )

    data class Decision(val ring: Boolean, val reason: Reason?, val detail: String)

    /** How far back the night's settled level is read. */
    const val SETTLED_S = 2 * 3600L
    /** A minute this restless (moving seconds) is a burst whatever the night was like. */
    const val BURST_MIN = 8
    const val BURST_SUM_3 = 12
    /** Heart rate counts as up this many bpm (or 12 %, whichever is more) above the settled level. */
    const val HR_RISE = 8
    /** Only a reading this fresh counts. */
    const val HR_FRESH_S = 10 * 60L

    val WINDOWS = listOf(10, 20, 30, 45)
    const val DEFAULT_WINDOW = 30

    fun decide(i: Input): Decision {
        if (i.nowUtc < i.windowStartUtc) return Decision(false, null, "Window not open yet")
        if (i.nowUtc >= i.deadlineUtc) return Decision(true, Reason.DEADLINE, "Your latest wake time")
        val windowMinute = i.windowStartUtc / 60 * 60
        val settledMotion = median(i.motion.filterKeys { it >= i.windowStartUtc - SETTLED_S && it < windowMinute }.values) ?: 0.0
        val recent = i.motion.filterKeys { it >= windowMinute && it <= i.nowUtc && it > i.nowUtc - 3 * 60 }
        val burst = maxOf(BURST_MIN.toDouble(), settledMotion * 3 + 4)
        val sumBurst = maxOf(BURST_SUM_3.toDouble(), settledMotion * 6 + 6)
        if (recent.values.any { it >= burst } || recent.values.sum() >= sumBurst)
            return Decision(true, Reason.MOVEMENT, "You moved (${recent.values.maxOrNull() ?: 0} s in a minute)")

        val settledHr = i.heartRate.filterKeys { it >= i.windowStartUtc - SETTLED_S && it < windowMinute }.values.takeIf { it.size >= 3 }?.let(::median)
        val latest = i.heartRate.filterKeys { it >= windowMinute && it <= i.nowUtc && it > i.nowUtc - HR_FRESH_S }.maxByOrNull { it.key }?.value
        if (settledHr != null && latest != null && latest >= settledHr + maxOf(HR_RISE.toDouble(), settledHr * 0.12))
            return Decision(true, Reason.HEART_RATE, "Heart rate up to $latest from about ${settledHr.toInt()}")

        val stir = i.motion.filterKeys { it >= windowMinute && it <= i.nowUtc && it > i.nowUtc - 2 * 60 }.values.any { it >= 2 }
        if (stir && (i.stageNow == SleepStager.LIGHT || i.stageNow == SleepStager.REM))
            return Decision(true, Reason.LIGHT_SLEEP, "Light sleep (estimate) and a stir")
        return Decision(false, null, "Still asleep, by the look of it")
    }

    /**
     * The next alarm after [now]: the latest wake time [wakeMin] (minutes after midnight) on a day in [days]
     * (bit 0 = Monday … bit 6 = Sunday). Null when no day is chosen.
     */
    fun nextDeadline(now: ZonedDateTime, wakeMin: Int, days: Int): ZonedDateTime? {
        if (days and 0x7f == 0) return null
        val m = wakeMin.coerceIn(0, 24 * 60 - 1)
        val time = LocalTime.of(m / 60, m % 60)
        for (d in 0..8) {
            val date = now.toLocalDate().plusDays(d.toLong())
            if (days and (1 shl (date.dayOfWeek.value - 1)) == 0) continue
            // wall-clock time on that date (a DST change in the night doesn't shift it)
            val at = date.atTime(time).atZone(now.zone)
            if (at.isAfter(now)) return at
        }
        return null
    }

    /**
     * Like [nextDeadline], but never the alarm already handled (dismissed or given up on), whose latest wake time was
     * [handledDeadlineUtc] (UTC seconds, 0 for none): the search starts after max(now, handled + 1 s), so a dismissed
     * alarm doesn't ring again the same morning.
     */
    fun nextDeadline(now: ZonedDateTime, wakeMin: Int, days: Int, handledDeadlineUtc: Long): ZonedDateTime? {
        val after = Instant.ofEpochSecond(handledDeadlineUtc + 1).atZone(now.zone)
        return nextDeadline(if (handledDeadlineUtc > 0 && after.isAfter(now)) after else now, wakeMin, days)
    }

    fun dayBit(d: DayOfWeek) = 1 shl (d.value - 1)

    private fun median(v: Collection<Int>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2].toDouble() else (s[s.size / 2 - 1] + s[s.size / 2]) / 2.0
    }
}
