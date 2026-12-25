package panko.core

/**
 * When the ring lay off the finger, read from its chip temperature (firmware V120+, every 5 minutes).
 *
 * Measured on 26 Nov – 11 Dec 2026 (firmware 1.209): worn, the chip reads 31–39 °C; lying on a table or the
 * bedside, 20–29 °C. In that time the ring logged 67 "steady" rest windows with the chip under 30 °C, every one at
 * 137–160 bpm with no breathing rhythm, and 393 of its 519 heart rates with the chip under 30 °C were over 110.
 * With the chip at 30 °C or more, 1 steady window in 284 was over 110 bpm.
 *
 * A chip cools for a few minutes after the ring comes off, and warms within one reading once it is back on, so each
 * cold reading covers the [COOLING_S] before it and the [WARMING_S] after it.
 *
 * Cold alone is not enough: a worn hand out walking often reads under 30 °C (27 Nov – 16 Dec: 88 of 1021 readings
 * with 100 or more steps in the five minutes before; asleep, 5 of 1408). So a cold reading with steps in the
 * [MOVING_S] before it is a cool hand, not a ring on a table (firmware 1.220 decides the same way).
 */
object OffFinger {
    const val WORN_MIN_CENTI = 30_00
    const val COOLING_S = 15 * 60L
    const val WARMING_S = 5 * 60L
    const val MOVING_S = 10 * 60L

    /** Stretches off the finger, oldest first, merged where they touch. Times are UTC seconds, ends inclusive. */
    fun spans(temperatureCenti: Map<Long, Int>, stepsByMinute: Map<Long, Int> = emptyMap()): List<LongRange> {
        val out = ArrayList<LongRange>()
        val stepTimes = stepsByMinute.filterValues { it > 0 }.keys.sorted()
        fun moved(t: Long): Boolean {
            val i = stepTimes.binarySearch(t - MOVING_S).let { if (it < 0) -it - 1 else it }
            return i < stepTimes.size && stepTimes[i] <= t
        }
        for (t in temperatureCenti.filterValues { it < WORN_MIN_CENTI }.keys.sorted()) {
            if (moved(t)) continue
            val a = t - COOLING_S
            val b = t + WARMING_S
            val last = out.lastOrNull()
            if (last != null && a <= last.last + 1) out[out.size - 1] = last.first..maxOf(last.last, b) else out.add(a..b)
        }
        return out
    }

    /** Whether [t] lies in one of [spans] (as [spans] returns them: sorted, not overlapping). */
    fun covers(spans: List<LongRange>, t: Long): Boolean {
        var lo = 0
        var hi = spans.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = spans[mid]
            when {
                t < s.first -> hi = mid - 1
                t > s.last -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    /**
     * A rest window the ring called steady that can't have come from a resting hand on a finger: a rate over
     * [RESTING_MAX_BPM] with no breathing rhythm in the beat intervals. Catches the off-finger windows when no
     * chip temperature is at hand.
     */
    fun implausibleWindow(bpm: Int?, breathsPerMin: Double?): Boolean = bpm != null && bpm > RESTING_MAX_BPM && breathsPerMin == null

    const val RESTING_MAX_BPM = 110
}
