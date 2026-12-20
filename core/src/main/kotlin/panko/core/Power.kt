package panko.core

import kotlin.math.roundToInt

/**
 * How often the ring measures heart rate on its own (command 0x19), by day and by night.
 * More readings = better sleep staging and resting-HR, more battery.
 */
enum class HeartRateProfile(val label: String, val dayMin: Int, val nightMin: Int, val summary: String) {
    CONTINUOUS("Every minute", 1, 1, "As often as the ring allows"),
    DETAILED("Detailed", 5, 2, "Every 5 minutes by day, every 2 minutes at night"),
    BALANCED("Balanced", 15, 5, "Every 15 minutes by day, every 5 minutes at night"),
    SAVER("Battery saver", 30, 10, "Every 30 minutes by day, every 10 minutes at night"),
    ;

    /** Minutes between readings at [minuteOfDay], with the night window [nightStart, nightEnd) (may wrap midnight). */
    fun intervalAt(minuteOfDay: Int, nightStart: Int, nightEnd: Int): Int =
        if (inWindow(minuteOfDay, nightStart, nightEnd)) nightMin else dayMin

    /** The next profile down, used when the battery would not last a day. Null at the bottom. */
    val lighter: HeartRateProfile? get() = values().getOrNull(ordinal + 1)

    companion object {
        val DEFAULT = CONTINUOUS
        fun byName(name: String?): HeartRateProfile = values().firstOrNull { it.name == name } ?: DEFAULT
    }
}

/** True when [minuteOfDay] falls in [start, end), a window that may wrap past midnight. */
fun inWindow(minuteOfDay: Int, start: Int, end: Int): Boolean =
    if (start <= end) minuteOfDay in start until end else minuteOfDay >= start || minuteOfDay < end

data class BatterySample(val utc: Long, val percent: Int, val charging: Boolean)

/** Battery drain from the ring's own battery reports. */
object BatteryModel {
    /** A segment must span this long and drop this much before a rate is believed. */
    const val MIN_SPAN_S = 2 * 3600L
    const val MIN_DROP = 3

    data class Drain(val percentPerHour: Double, val fromUtc: Long, val toUtc: Long) {
        /** Hours a full charge lasts at this rate. */
        val fullChargeHours: Double get() = if (percentPerHour <= 0) Double.MAX_VALUE else 100 / percentPerHour
        fun hoursLeft(percent: Int): Double = if (percentPerHour <= 0) Double.MAX_VALUE else percent / percentPerHour
    }

    /**
     * Drain over the most recent stretch off the charger: least-squares slope of percent over time.
     * Small upward blips (the ring's reading wobbles by a percent) are tolerated; a real rise ends the stretch.
     */
    fun recentDrain(samples: List<BatterySample>, sinceUtc: Long = 0): Drain? {
        val s = samples.filter { it.utc >= sinceUtc }.sortedBy { it.utc }
        if (s.size < 2) return null
        var i = s.size - 1
        while (i >= 0 && s[i].charging) i--
        if (i < 1) return null
        val end = i
        var start = end
        while (start - 1 >= 0) {
            val prev = s[start - 1]
            // walking back in time the battery should only be fuller; more than a 1 % rise means it was charged
            if (prev.charging || prev.percent + 1 < s[start].percent) break
            start--
        }
        val seg = s.subList(start, end + 1)
        val span = seg.last().utc - seg.first().utc
        val drop = seg.first().percent - seg.last().percent
        if (span < MIN_SPAN_S || drop < MIN_DROP) return null
        val slopePerSecond = Stats.slope(seg.map { it.utc.toDouble() to it.percent.toDouble() }) ?: return null
        return Drain(-slopePerSecond * 3600, seg.first().utc, seg.last().utc)
    }

    /** "About 31 h" style text for a number of hours. */
    fun hoursText(h: Double): String = when {
        h > 24 * 14 -> "weeks"
        h >= 48 -> "${(h / 24).roundToInt()} days"
        else -> "${h.roundToInt()} h"
    }
}

/**
 * Keeps the heart-rate profile within a battery budget: if the measured drain means a full charge would not last
 * [minHours], step down to the next lighter profile. Never steps back up on its own; that's the user's call.
 */
object BatteryGuard {
    const val DEFAULT_MIN_HOURS = 24.0

    fun advise(current: HeartRateProfile, drain: BatteryModel.Drain?, minHours: Double = DEFAULT_MIN_HOURS): HeartRateProfile? {
        if (drain == null) return null
        if (drain.fullChargeHours >= minHours) return null
        return current.lighter
    }
}

/**
 * Inactivity nudges from the ring's live step total (0x03 pushes), which works even when step history doesn't.
 * Fires when fewer than [moveSteps] steps were taken in the last [stillMinutes], inside the active window, and not
 * within [stillMinutes] of the previous nudge.
 */
class InactivityTracker(
    private val stillMinutes: Int = 50,
    private val moveSteps: Int = 50,
) {
    private val samples = ArrayDeque<Pair<Long, Int>>() // (utc, total steps today)
    private var lastNudge = 0L

    fun onTotal(utc: Long, totalSteps: Int) {
        val prev = samples.lastOrNull()
        if (prev != null && totalSteps < prev.second) samples.clear() // new day
        samples.addLast(utc to totalSteps)
        while (samples.size > 2 && samples.first().first < utc - stillMinutes * 60L * 2) samples.removeFirst()
    }

    /**
     * The ring is off the finger or on its charger: lying still there isn't you sitting still. The still minutes start
     * again from [utc], so a reminder needs [stillMinutes] of wearing it without moving.
     */
    fun notWorn(utc: Long) {
        val last = samples.lastOrNull() ?: return
        samples.clear()
        samples.addLast(utc to last.second)
    }

    private fun stepsAt(utc: Long): Int = samples.lastOrNull { it.first <= utc }?.second ?: samples.firstOrNull()?.second ?: 0

    /** True when a nudge should go out now; records it. [inWindow] = within the user's active hours. */
    fun shouldNudge(nowUtc: Long, inWindow: Boolean): Boolean {
        if (!inWindow || samples.isEmpty()) return false
        val since = nowUtc - stillMinutes * 60L
        if (samples.first().first > since) return false // not watched for long enough yet
        val moved = (samples.last().second - stepsAt(since))
        if (moved >= moveSteps) return false
        if (nowUtc - lastNudge < stillMinutes * 60L) return false
        lastNudge = nowUtc
        return true
    }
}
