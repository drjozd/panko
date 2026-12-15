package panko.core

/**
 * Phone screen time around sleep, from Android's screen on/off events (Usage Access). Minutes with the screen on in
 * the [BEFORE_MIN] minutes before falling asleep and the [AFTER_MIN] after waking. A night with [LATE_MIN] or more
 * before sleep is tagged [LATE_TAG] so discoveries can compare those nights with the others. Glasses and other
 * screens are only seen when they keep the phone's screen on.
 */
object ScreenTime {
    const val BEFORE_MIN = 60
    const val AFTER_MIN = 30
    const val LATE_MIN = 30
    const val LATE_TAG = "Late screen"
    /** How far before a window the events are read, to know whether the screen was already on as it began. */
    const val LEAD_S = 12 * 3600L

    /** The screen turned on ([on] true) or off at [utc] (epoch seconds). */
    data class Event(val utc: Long, val on: Boolean)

    data class Night(val beforeMin: Int, val afterMin: Int) {
        val late: Boolean get() = beforeMin >= LATE_MIN
    }

    /**
     * Seconds the screen was on in [from, to). The state at [from] is the last event before it (off when there is
     * none); a screen still on at [to] counts up to [to].
     */
    fun onSeconds(events: List<Event>, from: Long, to: Long): Long {
        if (to <= from) return 0
        val sorted = events.sortedBy { it.utc }
        var on = sorted.lastOrNull { it.utc < from }?.on ?: false
        var since = from
        var total = 0L
        for (e in sorted) {
            if (e.utc < from) continue
            if (e.utc >= to) break
            if (on && !e.on) total += e.utc - since
            if (!on && e.on) since = e.utc
            on = e.on
        }
        if (on) total += to - maxOf(since, from)
        return total
    }

    fun night(events: List<Event>, onsetUtc: Long, wakeUtc: Long): Night = Night(
        minutes(events, onsetUtc - BEFORE_MIN * 60L, onsetUtc),
        minutes(events, wakeUtc, wakeUtc + AFTER_MIN * 60L),
    )

    private fun minutes(events: List<Event>, from: Long, to: Long): Int = ((onSeconds(events, from, to) + 30) / 60).toInt()
}
