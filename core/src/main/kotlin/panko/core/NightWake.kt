package panko.core

/**
 * Getting up in the night: stretches between sleep onset and wake when the ring saw you on your feet (steps, or a
 * run of strong movement from the overnight motion stream). A trip to the bathroom lifts heart rate and lowers
 * variability for a while after you lie down again, which says nothing about how recovered you are, so the rest
 * windows and heart-rate readings from such a stretch and the [AFTER_S] after it are left out of the night's
 * variability, resting heart rate and night dip. A night with no such stretch is computed exactly as before.
 */
object NightWake {
    /** Steps in one stretch that mean you were up and walking. */
    const val STEPS_UP = 10
    /** Overnight motion above this in a minute is moving ([SleepScorer]'s threshold for active). */
    const val MOTION_ACTIVE = 3
    /**
     * Strongly moving minutes in a row that make a stretch without steps count as up. In a row: a restless night
     * (turning over every few minutes) joins into long stretches but is still lying down.
     */
    const val MOTION_MINUTES_UP = 5
    /** Moving minutes this close together are one stretch. */
    const val JOIN_GAP_S = 5 * 60L
    /** How long after a stretch the readings are left out. */
    const val AFTER_S = 20 * 60L
    /** A rest window measures the two minutes before its end time. */
    const val WINDOW_S = 120L

    /** [startUtc] = the first moving minute, [endUtc] = the end of the last. */
    data class Span(val startUtc: Long, val endUtc: Long, val steps: Int)

    /** The stretches up between [onsetUtc] and [wakeUtc] (minute keys, epoch seconds). Empty on a still night. */
    fun spans(onsetUtc: Long, wakeUtc: Long, steps: Map<Long, Int>, motion: Map<Long, Int> = emptyMap()): List<Span> {
        val moving = (steps.filter { it.value > 0 }.keys + motion.filter { it.value > MOTION_ACTIVE }.keys)
            .filter { it >= onsetUtc && it < wakeUtc }.toSortedSet()
        if (moving.isEmpty()) return emptyList()
        val out = ArrayList<Span>()
        var start = -1L; var last = -1L; var s = 0; var run = 0; var bestRun = 0; var lastStrong = -1L
        fun close() {
            if (start >= 0 && (s >= STEPS_UP || bestRun >= MOTION_MINUTES_UP)) out += Span(start, last + 60, s)
        }
        for (t in moving) {
            if (start >= 0 && t - last > JOIN_GAP_S) { close(); start = -1 }
            if (start < 0) { start = t; s = 0; run = 0; bestRun = 0; lastStrong = -1L }
            last = t
            s += steps[t] ?: 0
            if ((motion[t] ?: 0) > MOTION_ACTIVE) {
                run = if (lastStrong >= 0 && t - lastStrong == 60L) run + 1 else 1
                lastStrong = t
                if (run > bestRun) bestRun = run
            }
        }
        close()
        return out
    }

    /** Whether something measured at [t] falls in a stretch up or the [AFTER_S] after it. */
    fun affected(t: Long, spans: List<Span>, lengthS: Long = 0): Boolean =
        spans.any { t >= it.startUtc && t - lengthS <= it.endUtc + AFTER_S }

    /** [readings] (epoch seconds → value) without those in a stretch up or just after it; the same map when there's none. */
    fun <V> clean(readings: Map<Long, V>, spans: List<Span>): Map<Long, V> =
        if (spans.isEmpty()) readings else readings.filterKeys { !affected(it, spans) }

    /** Rest windows without those that overlap a stretch up or the [AFTER_S] after it; the same list when there's none. */
    fun cleanWindows(windows: List<RestWindow>, spans: List<Span>): List<RestWindow> =
        if (spans.isEmpty()) windows else windows.filter { !affected(it.endUtc, spans, WINDOW_S) }
}
