package panko.core

import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * The night heart-rate dip: how far your heart rate falls at night below your still daytime rate.
 *
 * dip % = (daytime still heart rate − lowest 30-minute average while asleep) / daytime still heart rate × 100.
 *
 * Daytime still = the median of the heart-rate minutes with no steps around them during the waking day before the
 * night ([DayTension.still]). Most people's heart rate drops by 10 % or more at night; a smaller dip on several nights
 * often goes with a late meal, alcohol, a hot room, stress or illness. It says nothing about blood pressure: the ring
 * doesn't measure it.
 */
object NightDip {
    const val WINDOW_S = 30 * 60L
    /** Readings a 30-minute window needs (one every ten minutes on the sparsest night profile gives three). */
    const val MIN_WINDOW_READINGS = 2
    /** Still daytime minutes needed for a daytime figure. */
    const val MIN_DAY_STILL = 20
    const val FLAT_PCT = 10.0
    /** A run worth flagging: this many nights under [FLAT_PCT] among the last [LOOK_NIGHTS]. */
    const val FLAT_NIGHTS = 3
    const val LOOK_NIGHTS = 7

    data class Night(val date: LocalDate, val dayStillHr: Int, val sleepLowHr: Int, val dipPct: Double) {
        val flat: Boolean get() = dipPct < FLAT_PCT
    }

    /** The lowest average of any 30-minute stretch of readings ([sleepHr] = epoch seconds → bpm while asleep). */
    fun lowest30(sleepHr: Map<Long, Int>): Double? {
        val r = sleepHr.entries.filter { it.value in 30..220 }.sortedBy { it.key }
        var best: Double? = null
        var j = 0
        var sum = 0
        for (i in r.indices) {
            if (j < i) { j = i; sum = 0 }
            while (j < r.size && r[j].key < r[i].key + WINDOW_S) { sum += r[j].value; j++ }
            val n = j - i
            if (n >= MIN_WINDOW_READINGS) { val m = sum.toDouble() / n; if (best == null || m < best) best = m }
            sum -= r[i].value
        }
        return best
    }

    /** [dayStill] = still daytime heart-rate values for the day before the night dated [date]. */
    fun night(date: LocalDate, dayStill: Collection<Int>, sleepHr: Map<Long, Int>): Night? {
        if (dayStill.size < MIN_DAY_STILL) return null
        val day = Stats.median(dayStill.map { it.toDouble() })!!
        val low = lowest30(sleepHr) ?: return null
        if (day <= 0) return null
        return Night(date, day.roundToInt(), low.roundToInt(), (day - low) / day * 100)
    }

    data class Trend(
        /** Oldest first; nights without a figure are absent. */
        val nights: List<Night>,
        val flatRecent: Int,
        /** [FLAT_NIGHTS] or more of the last [LOOK_NIGHTS] nights dipped less than [FLAT_PCT]. */
        val flagged: Boolean,
        val usual: Double?,
    ) {
        val last: Night? get() = nights.lastOrNull()
    }

    fun trend(today: LocalDate, nights: List<Night>): Trend {
        val sorted = nights.sortedBy { it.date }
        val recent = sorted.filter { it.date > today.minusDays(LOOK_NIGHTS.toLong()) && it.date <= today }
        val flat = recent.count { it.flat }
        return Trend(sorted, flat, flat >= FLAT_NIGHTS, Stats.median(sorted.map { it.dipPct }))
    }
}
