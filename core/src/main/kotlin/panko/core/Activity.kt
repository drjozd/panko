package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * One day of movement, from the ring's per-minute step counts.
 *
 * Walks and runs are found from cadence alone (steps per minute): 60–129 is walking, 130+ is running.
 * A bout is at least [MIN_BOUT_MIN] minutes of that cadence with pauses of up to [MAX_PAUSE_MIN] minutes
 * (traffic lights). Anything else the ring can't tell apart (cycling, gym) is not guessed.
 */
object ActivityAnalysis {
    const val WALK_CADENCE = 60
    const val RUN_CADENCE = 130
    const val MIN_BOUT_MIN = 10
    const val MAX_PAUSE_MIN = 2
    /** An awake hour counts as "moved" with at least this many steps (a couple of minutes on your feet). */
    const val MOVED_HOUR_STEPS = 150

    enum class Kind { WALK, RUN }

    data class Bout(val kind: Kind, val startUtc: Long, val endUtc: Long, val steps: Int) {
        val minutes: Int get() = ((endUtc - startUtc) / 60).toInt()
        val cadence: Int get() = if (minutes == 0) 0 else steps / minutes
    }

    data class Day(
        val date: LocalDate,
        val steps: Int,
        /** Minutes at walking cadence or faster. */
        val activeMin: Int,
        val bouts: List<Bout>,
        /** Steps per local hour, 24 values. */
        val hourly: IntArray,
        /** Hours between [dayStartH] and [dayEndH] (so far) with at least [MOVED_HOUR_STEPS] steps. */
        val movedHours: Int,
        val awakeHoursSoFar: Int,
        /** Longest run of minutes with no steps between [dayStartH] and [dayEndH], in minutes. */
        val longestStillMin: Int,
    )

    fun day(date: LocalDate, zone: ZoneId, steps: Map<Long, Int>, nowUtc: Long, dayStartH: Int = 9, dayEndH: Int = 21): Day {
        val from = date.atStartOfDay(zone).toEpochSecond()
        val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val mins = steps.filterKeys { it in from until to }
        val hourly = IntArray(24)
        for ((t, v) in mins) hourly[Instant.ofEpochSecond(t).atZone(zone).hour] += v
        val active = mins.count { it.value >= WALK_CADENCE }

        val wakeFrom = date.atTime(dayStartH, 0).atZone(zone).toEpochSecond()
        val wakeTo = minOf(date.atTime(dayEndH, 0).atZone(zone).toEpochSecond(), nowUtc)
        var moved = 0; var awake = 0
        for (h in dayStartH until dayEndH) {
            val hs = date.atTime(h, 0).atZone(zone).toEpochSecond()
            if (hs + 3600 > wakeTo) break
            awake++
            if (hourly[h] >= MOVED_HOUR_STEPS) moved++
        }
        var longest = 0; var run = 0
        var t = wakeFrom
        while (t < wakeTo) {
            if ((mins[t] ?: 0) == 0) { run++; longest = maxOf(longest, run) } else run = 0
            t += 60
        }
        return Day(date, mins.values.sum(), active, bouts(mins), hourly, moved, awake, longest)
    }

    /** Walk and run bouts in a set of step minutes. */
    fun bouts(steps: Map<Long, Int>): List<Bout> {
        val keys = steps.keys.sorted()
        val out = mutableListOf<Bout>()
        var start = -1L; var last = -1L; var total = 0; var fastMin = 0; var minutes = 0
        fun close() {
            if (start >= 0 && minutes >= MIN_BOUT_MIN) {
                val kind = if (fastMin * 2 >= minutes) Kind.RUN else Kind.WALK
                out.add(Bout(kind, start, last + 60, total))
            }
            start = -1; total = 0; fastMin = 0; minutes = 0
        }
        for (t in keys) {
            val v = steps[t] ?: 0
            if (v < WALK_CADENCE) continue
            if (start >= 0 && t - last > (MAX_PAUSE_MIN + 1) * 60L) close()
            if (start < 0) start = t
            last = t; total += v; minutes++
            if (v >= RUN_CADENCE) fastMin++
        }
        close()
        // a pause inside a bout still counts toward its length
        return out.map { b -> b.copy(steps = steps.filterKeys { it in b.startUtc until b.endUtc }.values.sum()) }
    }

    /** The parts are null when they can't be known (no per-minute step history): unknown is not zero. */
    data class Score(val score: Int, val goal: Int, val activeMinutes: Int?, val movedEveryHour: Int?)

    /**
     * Activity score: reaching the step goal (50 %), 30+ active minutes (30 %), moving at least once every
     * awake hour (20 %). Each part 0–100.
     */
    fun score(day: Day, stepGoal: Int, minuteHistory: Boolean = true): Score {
        val goal = (day.steps.toDouble() / stepGoal.coerceAtLeast(1) * 100).coerceIn(0.0, 100.0)
        // without minute history only the day's total is known: score that alone rather than count the rest as zero
        if (!minuteHistory) return Score(goal.roundToInt(), goal.roundToInt(), null, null)
        val active = (day.activeMin / 30.0 * 100).coerceIn(0.0, 100.0)
        val hourly = if (day.awakeHoursSoFar == 0) 100.0 else day.movedHours * 100.0 / day.awakeHoursSoFar
        val total = goal * 0.5 + active * 0.3 + hourly * 0.2
        return Score(total.roundToInt(), goal.roundToInt(), active.roundToInt(), hourly.roundToInt())
    }
}

/**
 * Daytime naps: a still stretch of 20 minutes to 3 hours in the middle of the day, with heart rate readings through
 * it (proof the ring was worn) and a heart rate at least [HR_DROP] bpm below that day's waking median.
 * Without heart rate there is no nap: a ring on a desk is also still.
 */
object Naps {
    const val MIN_MIN = 20
    const val MAX_MIN = 180
    const val HR_DROP = 5

    data class Nap(val startUtc: Long, val endUtc: Long, val averageHr: Int) {
        val minutes: Int get() = ((endUtc - startUtc) / 60).toInt()
    }

    /** Looks between [fromH] and [toH]: by default two hours inside a 08–22 day, clear of a sleep-in or an early night. */
    fun find(date: LocalDate, zone: ZoneId, steps: Map<Long, Int>, heartRate: Map<Long, Int>, motion: Map<Long, Int> = emptyMap(),
             fromH: Int = 10, toH: Int = 20): List<Nap> {
        val from = date.atTime(fromH, 0).atZone(zone).toEpochSecond()
        val to = date.atTime(toH, 0).atZone(zone).toEpochSecond()
        val dayHr = heartRate.filterKeys { it in from until to }
        if (dayHr.size < 6) return emptyList()
        val median = Stats.median(dayHr.values.map { it.toDouble() })!!
        // we only know a minute was still if step history covers it, so require step data around the stretch
        if (steps.keys.none { it in from until to }) return emptyList()
        val out = mutableListOf<Nap>()
        var t = from
        var runStart = -1L
        fun close(end: Long) {
            if (runStart < 0) return
            val len = ((end - runStart) / 60).toInt()
            val hr = dayHr.filterKeys { it in runStart until end }
            val perQuarter = ((end - runStart) / 900).coerceAtLeast(1)
            if (len in MIN_MIN..MAX_MIN && hr.size >= perQuarter) {
                val avg = hr.values.average()
                if (avg <= median - HR_DROP) out.add(Nap(runStart, end, avg.roundToInt()))
            }
            runStart = -1
        }
        while (t < to) {
            val still = (steps[t] ?: 0) == 0 && (motion[t] ?: 0) <= 3
            if (still) { if (runStart < 0) runStart = t } else close(t)
            t += 60
        }
        close(to)
        return out
    }
}
