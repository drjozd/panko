package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Builds one night of sleep from per-minute data, in two tiers:
 *
 *  1. RING  — the ring's own 0x11 sleep codes (0 awake, 1–79 light, ≥ 80 deep), when it wrote enough of them.
 *     Its awake minutes are trimmed first ([trimAwake]) and the night runs from the first to the last settled sleep
 *     ([settled]): untrimmed, the ring's rule called three times the awake minutes a sleep lab saw.
 *  2. ESTIMATED — Panko's own detection from step minutes (0x10), stored heart-rate minutes (0x16) and,
 *     if overnight mode was on, accelerometer movement minutes. Actigraphy-style: find the longest
 *     still period of the night and mark moving minutes awake.
 *
 * Either way, the sleeping minutes are then split into light, deep and REM by [SleepStager], a rough estimate from
 * time of night and heart rate (see there for how rough). The ring's own light/deep codes only decide the period and
 * the awake minutes, and the deep-sleep part of the score.
 *
 * All maps are keyed by UTC seconds at the start of a minute (multiple of 60).
 */
object SleepScorer {
    const val AWAKE = 0
    const val LIGHT = 1
    const val DEEP = 2
    /** Estimated by [SleepStager], never measured. */
    const val REM = 3

    enum class Source { RING, ESTIMATED }

    data class Input(
        val steps: Map<Long, Int>,
        val sleepCodes: Map<Long, Int>,
        val heartRate: Map<Long, Int>,
        /** Optional accelerometer movement score per minute (overnight mode); 0 = perfectly still. */
        val motion: Map<Long, Int> = emptyMap(),
        /** Step data is complete up to this instant (the ring skips 15-minute blocks with no steps). */
        val stepsKnownUntilUtc: Long,
        /** How much sleep you need; the total-sleep contributor scores against it. */
        val needMin: Int = SleepHabits.DEFAULT_NEED_MIN,
        /** Your own times for the night ([NightEdits]): they replace the detected period, awake spans included. */
        val correction: NightEdits.Correction? = null,
    )

    data class Night(
        val date: LocalDate,
        val source: Source,
        val onsetUtc: Long,
        val wakeUtc: Long,
        /** One stage per minute from onset. */
        val stages: IntArray,
        val deepMin: Int,
        val lightMin: Int,
        val awakeMin: Int,
        /** Estimated, see [SleepStager]. */
        val remMin: Int,
        val awakeBouts: Int,
        val efficiency: Double,
        val lowestHr: Int?,
        val averageHr: Int?,
        val score: Int,
        val contributors: Map<String, Int>,
        val notes: List<String>,
    ) {
        val asleepMin: Int get() = deepMin + lightMin + remMin
        /** Wake-ups of [LONG_WAKE_MIN] minutes or more: the ones restfulness counts. [awakeBouts] has the brief ones too. */
        val longWakeUps: Int get() = longWakeUps(stages)
        val spanMin: Int get() = stages.size
    }

    /** Why a night could not be scored. [message] is written for the person wearing the ring. */
    enum class NoNight(val message: String) {
        NOT_SYNCED("Not enough synced data for this night yet."),
        NO_STEP_HISTORY("The ring sent no step history for this night, so Panko can't tell when you slept."),
        NO_HEART_RATE("No heart-rate readings this night, so Panko can't tell sleep from a ring lying in its case."),
        ALWAYS_MOVING("The ring saw movement all night: no long still period."),
        TOO_SHORT("The longest still period was under 3 hours."),
        NOT_WORN("Still for hours but with few or no heart-rate readings: the ring was off your finger."),
        NO_EDGES("Not enough movement data around this night to find when you fell asleep and woke up."),
    }

    sealed class Result {
        data class Scored(val night: Night) : Result()
        data class Rejected(val reason: NoNight) : Result()

        val nightOrNull: Night? get() = (this as? Scored)?.night
    }

    /** The ring's own period replaces a separate estimate only when the estimate's median heart rate is this much faster. */
    private const val SLEEP_LEVEL_MARGIN = 1.25

    private sealed class Period {
        data class Found(val start: Int, val end: Int) : Period()
        data class None(val reason: NoNight) : Period()
    }

    /** Scores the night that ends on the morning of [date] (window: 18:00 the day before → 14:00 on [date], local). */
    fun score(date: LocalDate, zone: ZoneId, input: Input): Result {
        val winStart = date.minusDays(1).atTime(LocalTime.of(18, 0)).atZone(zone).toEpochSecond()
        val fullEnd = date.atTime(LocalTime.of(14, 0)).atZone(zone).toEpochSecond()
        val winEnd = minOf(fullEnd, floorMinute(input.stepsKnownUntilUtc))
        if (winEnd - winStart < 3 * 3600) return Result.Rejected(NoNight.NOT_SYNCED)
        val n = ((winEnd - winStart) / 60).toInt()
        val t0 = winStart

        val active = BooleanArray(n) { i ->
            val t = t0 + i * 60L
            (input.steps[t] ?: 0) > 0 || (input.motion[t] ?: 0) > MOTION_ACTIVE
        }
        val hrInWindow = input.heartRate.filterKeys { it in winStart until winEnd }.filterValues { it in 30..220 }

        // Ring-scored minutes in the window.
        val ringCodes = IntArray(n) { -1 }
        var codeCount = 0
        for (i in 0 until n) {
            val c = input.sleepCodes[t0 + i * 60L] ?: continue
            ringCodes[i] = c; codeCount++
        }
        // the period is found on the ring's codes as sent; which minutes inside it were awake, on the trimmed ones
        val codes = trimAwake(ringCodes)

        // the ring sends an all-zero block every day (dated 23:45), so "has steps" means real, non-zero steps
        val stepsInWindow = input.steps.any { (t, v) -> t in winStart until winEnd && v > 0 }
        // With no heart rate and no motion stream there is nothing to tell sleep from a ring on the charger.
        val period: Period = when {
            !stepsInWindow -> Period.None(NoNight.NO_STEP_HISTORY)
            hrInWindow.isEmpty() -> Period.None(NoNight.NO_HEART_RATE)
            else -> when (val p = estimatePeriod(active, hrInWindow, t0)) {
                // a real night has you moving before it and after it; a period glued to the edge of the data is a gap, not sleep
                is Period.Found -> if ((0 until p.start).any { active[it] } && (p.end until n).any { active[it] }) p
                    else Period.None(NoNight.NO_EDGES)
                is Period.None -> p
            }
        }
        val estimated = (period as? Period.Found)?.let { refineWithHeartRate(it.start, it.end, hrInWindow, t0) }
        // The ring's own codes get the same proof of wear as the estimate: heart rate through the period, a sane length.
        val ringPeriod = (if (codeCount >= 60) ringPeriod(ringCodes) else null)?.takeIf { (s, e) ->
            e - s <= MAX_PERIOD && wornShare(s, e, hrInWindow, t0) >= MIN_WORN_SHARE
        }

        val notes = mutableListOf<String>()
        val source: Source
        var start: Int
        var end: Int // exclusive
        var stages: IntArray
        // Where the ring's period and Panko's estimate don't overlap at all, both long enough to be a night, the one
        // with the clearly slower heart is the night (26 Nov 2026: the estimate, its movement scale thrown by a new
        // firmware's sensor stream, chose three hours of a ring on a table at 108-143 bpm over the ring's own
        // 00:09-05:50 at 52-65). A fragment of codes inside the estimate, or a coded nap beside the night, changes nothing.
        fun level(p: Pair<Int, Int>): Double? =
            Stats.median(hrInWindow.filterKeys { ((it - t0) / 60).toInt() in p.first until p.second }.values.map { it.toDouble() })
        val ringIsSlower = ringPeriod != null && estimated != null && ringPeriod.second - ringPeriod.first >= MIN_PERIOD &&
            overlapShare(ringPeriod, estimated) == 0.0 &&
            (level(ringPeriod)?.let { r -> level(estimated)?.let { e -> r * SLEEP_LEVEL_MARGIN < e } } ?: false)
        val ringWins = ringPeriod != null && (estimated == null || overlapShare(ringPeriod, estimated) > 0.5 || ringIsSlower)
        // your own times win over both; the ring's codes still decide the awake minutes where they cover most of it
        val corr = input.correction
        // what Panko would have called the night without you
        val detectedPeriod = if (ringWins) ringPeriod else estimated
        val fixed = corr?.let { c ->
            // up to 14:00 whatever has synced: with the ring out of reach since the early morning, a wake time after
            // its last sync used to be cut back to that sync, so the night's times didn't move until it reconnected
            val s = ((maxOf(c.startUtc, winStart) - t0) / 60).toInt(); val e = ((minOf(c.endUtc, fullEnd) - t0) / 60).toInt()
            if (e - s >= NightEdits.MIN_NIGHT_MIN) s to e else null
        }
        if (fixed != null && corr != null) {
            start = fixed.first; end = fixed.second
            // minutes past [n] are past the last sync: nothing is known about them yet
            val coded = (start until minOf(end, n)).count { codes[it] >= 0 }
            source = if (coded * 2 >= end - start) Source.RING else Source.ESTIMATED
            stages = IntArray(end - start) { k ->
                val i = start + k
                val c = if (i < n) codes[i] else -1
                when {
                    NightEdits.awakeAt(corr, t0 + i * 60L) -> AWAKE
                    // time you added to the night is sleep on your word: whatever made Panko leave it out (a restless
                    // hand, the ring's codes stopping early) can't count it as awake again. Only walking does.
                    detectedPeriod == null || i < detectedPeriod.first || i >= detectedPeriod.second ->
                        if ((input.steps[t0 + i * 60L] ?: 0) > 0) AWAKE else LIGHT
                    source == Source.ESTIMATED || c < 0 -> if (active[i]) AWAKE else LIGHT
                    c == 0 -> AWAKE
                    c >= 80 -> DEEP
                    else -> LIGHT
                }
            }
            notes.add("Times corrected by you (${corr.edits} ${if (corr.edits == 1) "change" else "changes"}).")
        } else if (ringPeriod != null && ringWins) {
            source = Source.RING
            start = ringPeriod.first; end = ringPeriod.second
            stages = IntArray(end - start) { k ->
                val i = start + k
                val c = codes[i]
                when {
                    c < 0 -> if (active[i]) AWAKE else LIGHT
                    c == 0 -> AWAKE
                    c >= 80 -> DEEP
                    else -> LIGHT
                }
            }
            // The ring's period runs from its first asleep minute to its last, so a few still minutes while you lie
            // awake before sleep or after waking stretch it. The night is from the first to the last settled sleep.
            // A quarter of an hour the ring sent no codes for had no asleep minute in it (the ring only sends a block
            // that has one), so it can't open or close the night: 30 Dec 2026, up at 07:00, the half hour without
            // codes that followed was filled in as still, so asleep, and the night ran to 07:26.
            val s0 = start
            settled(IntArray(stages.size) { if (codes[s0 + it] < 0) AWAKE else stages[it] })?.let { (a, b) ->
                if (b - a >= MIN_PERIOD) { stages = stages.copyOfRange(a, b); end = start + b; start += a }
            }
            val missing = (start until end).count { codes[it] < 0 }
            if (missing > 0) notes.add("$missing min had no ring score and were filled from movement")
        } else if (estimated != null) {
            source = Source.ESTIMATED
            start = estimated.first; end = estimated.second
            stages = IntArray(end - start) { if (active[start + it]) AWAKE else LIGHT }
            if (codeCount > 0) notes.add("The ring scored only $codeCount min of this night; using Panko's estimate")
        } else {
            return Result.Rejected((period as Period.None).reason)
        }

        // the deep-sleep part of the score keeps what it had: the ring's own deep minutes, or for an estimate a share
        val scoredDeep = if (source == Source.RING) stages.count { it == DEEP } else (SleepStager.DEEP_SHARE * stages.count { it != AWAKE }).roundToInt()
        val onset = t0 + start * 60L
        val wake = t0 + end * 60L
        val hrNightByMinute = hrInWindow.filterKeys { it in onset until wake }.mapKeys { ((it.key - onset) / 60).toInt() }
        stages = SleepStager.stage(BooleanArray(stages.size) { stages[it] != AWAKE }, hrNightByMinute)
        if (hrNightByMinute.size < SleepStager.MIN_READINGS) notes.add("Too few heart-rate readings: light, deep and REM follow only the usual shape of a night")

        val deep = stages.count { it == DEEP }
        val light = stages.count { it == LIGHT }
        val rem = stages.count { it == REM }
        val awake = stages.count { it == AWAKE }
        val bouts = wakeUps(stages)

        val hrNight = hrNightByMinute.values
        val lowest = hrNight.minOrNull()
        val avgHr = if (hrNight.isEmpty()) null else hrNight.average().roundToInt()
        val eff = if (stages.isEmpty()) 0.0 else (deep + light + rem).toDouble() / stages.size

        val contributors = scoreContributors(deep + light + rem, eff, longWakeUps(stages), stages.size, scoredDeep, onset, wake, zone, source, input.needMin)
        val weights = mapOf("Total sleep" to 0.40, "Efficiency" to 0.15, "Restfulness" to 0.15, "Timing" to 0.15, "Deep sleep" to 0.15)
        val score = contributors.entries.sumOf { (k, v) -> v * (weights[k] ?: 0.0) }.roundToInt().coerceIn(0, 100)
        return Result.Scored(Night(date, source, onset, wake, stages, deep, light, awake, rem, bouts, eff, lowest, avgHr, score, contributors, notes))
    }

    // ---- estimated tier -------------------------------------------------------------------

    /** Longest still period of at least 3 h, gaps of ≤ 20 min of movement merged, as [start, end) minute indices. */
    private fun estimatePeriod(active: BooleanArray, hr: Map<Long, Int>, t0: Long): Period {
        val n = active.size
        // still = at most one active minute in a centred 11-minute window
        val prefix = IntArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + if (active[i]) 1 else 0
        val still = BooleanArray(n) { i ->
            val a = maxOf(0, i - 5); val b = minOf(n, i + 6)
            prefix[b] - prefix[a] <= 1
        }
        val runs = mutableListOf<IntArray>()
        var i = 0
        while (i < n) {
            if (!still[i]) { i++; continue }
            var j = i
            while (j < n && still[j]) j++
            if (j - i >= MIN_RUN) runs.add(intArrayOf(i, j))
            i = j
        }
        if (runs.isEmpty()) return Period.None(NoNight.ALWAYS_MOVING)
        val merged = mutableListOf<IntArray>()
        for (r in runs) {
            val last = merged.lastOrNull()
            if (last != null && r[0] - last[1] <= MAX_GAP) last[1] = r[1] else merged.add(r.copyOf())
        }
        // a "sleep" longer than 16 h is a ring left somewhere, not a night
        val candidates = merged.filter { it[1] - it[0] >= MIN_PERIOD && it[1] - it[0] <= MAX_PERIOD }
        if (candidates.isEmpty()) return Period.None(NoNight.TOO_SHORT)

        // A ring lying on a desk is also "still". If the ring logged heart rate elsewhere in the
        // window but never inside a candidate, the ring was probably off the finger.
        // Worn = heart-rate readings all through the period. The ring only logs heart rate on a finger, and with
        // the night schedule (≤ 30 min) every hour should have one. Allow one empty hour in four.
        val worn = candidates.filter { c -> wornShare(c[0], c[1], hr, t0) >= MIN_WORN_SHARE }
        if (worn.isEmpty()) return Period.None(NoNight.NOT_WORN)
        val best = worn.maxBy { it[1] - it[0] }
        return Period.Found(best[0], best[1])
    }

    /**
     * Stillness alone can't tell the sofa from the bed: an evening in front of the TV is as still as early sleep.
     * When heart rate is dense enough (at least one reading per 15 min), move the edges of the period to where heart
     * rate actually settles to sleep level (two readings in a row within ~8 bpm of the night's low quarter) and where
     * it leaves it. Edges only ever move inwards, and never below the 3-hour minimum.
     */
    private fun refineWithHeartRate(start: Int, end: Int, hr: Map<Long, Int>, t0: Long): Pair<Int, Int> {
        val readings = hr.entries.map { ((it.key - t0) / 60).toInt() to it.value }.filter { it.first in start until end }.sortedBy { it.first }
        if (readings.size < 6 || readings.size < (end - start) / 15) return start to end
        val sleepLevel = Stats.percentile(readings.map { it.second.toDouble() }, 0.25)!!
        val threshold = sleepLevel + maxOf(8.0, sleepLevel * 0.12)
        fun low(i: Int) = readings[i].second <= threshold
        val first = (0 until readings.size - 1).firstOrNull { low(it) && low(it + 1) } ?: return start to end
        val last = (readings.size - 1 downTo 1).firstOrNull { low(it) && low(it - 1) } ?: return start to end
        val gap = Stats.median((1 until readings.size).map { (readings[it].first - readings[it - 1].first).toDouble() })!!.toInt().coerceIn(1, 15)
        val newStart = maxOf(start, readings[first].first)
        val newEnd = minOf(end, readings[last].first + gap)
        return if (newEnd - newStart >= MIN_PERIOD) newStart to newEnd else start to end
    }

    /** Share of the period's hours that contain at least one heart-rate reading. */
    internal fun wornShare(start: Int, end: Int, hr: Map<Long, Int>, t0: Long): Double {
        val hours = maxOf(1, (end - start) / 60)
        val covered = hr.keys.map { ((it - t0) / 60).toInt() }.filter { it in start until end }.map { (it - start) / 60 }.toSet().count { it < hours }
        return covered.toDouble() / hours
    }

    // ---- ring tier ------------------------------------------------------------------------

    private fun ringPeriod(codes: IntArray): Pair<Int, Int>? {
        val scored = codes.indices.filter { codes[it] > 0 }
        if (scored.isEmpty()) return null
        // group sleep minutes with gaps ≤ 60 min, take the longest group
        var bestS = scored[0]; var bestE = scored[0]; var s = scored[0]; var e = scored[0]
        for (i in scored.drop(1)) {
            if (i - e <= 60) e = i else {
                if (e - s > bestE - bestS) { bestS = s; bestE = e }
                s = i; e = i
            }
        }
        if (e - s > bestE - bestS) { bestS = s; bestE = e }
        return if (bestE - bestS + 1 >= 60) bestS to bestE + 1 else null
    }

    private fun overlapShare(a: Pair<Int, Int>, b: Pair<Int, Int>): Double {
        val o = minOf(a.second, b.second) - maxOf(a.first, b.first)
        return if (o <= 0) 0.0 else o.toDouble() / (b.second - b.first)
    }

    // ---- score ------------------------------------------------------------------------------

    /**
     * Each contributor 0–100. Calibrated so an ordinary decent night lands in the 70s–80s and 100 means genuinely
     * nothing to improve:
     *  - total sleep against your need (100 at or above it, about −37 per missing hour);
     *  - efficiency, asleep / in bed (100 from 95 %, 0 at 70 %);
     *  - restfulness, wake-ups of [LONG_WAKE_MIN] minutes or more per hour (100 up to one every 4 h). Brief ones don't
     *    count: a sleep lab sees about twelve a night in healthy sleepers (see [trimAwake]), nearly all forgotten;
     *  - timing, the midpoint of sleep (100 between 00:00 and 03:30);
     *  - deep sleep share (100 from 13 %; for Panko's own estimate it counts half, since it is an estimate).
     */
    private fun scoreContributors(asleep: Int, eff: Double, bouts: Int, span: Int, deep: Int, onset: Long, wake: Long,
                                  zone: ZoneId, source: Source, needMin: Int): Map<String, Int> {
        val ratio = asleep.toDouble() / needMin.coerceAtLeast(60)
        val total = when {
            ratio >= 1.0 -> (100 - ((asleep - needMin - 120).coerceAtLeast(0)) / 60.0 * 10).coerceAtLeast(60.0)
            else -> (100 - (1 - ratio) * 300).coerceIn(0.0, 100.0)
        }
        val efficiency = ((eff - 0.70) / 0.25 * 100).coerceIn(0.0, 100.0)
        val boutsPerHour = if (span == 0) 0.0 else bouts / (span / 60.0)
        val restful = (100 - (boutsPerHour - 0.25).coerceAtLeast(0.0) * 60).coerceIn(0.0, 100.0)
        val mid = Instant.ofEpochSecond((onset + wake) / 2).atZone(zone).toLocalTime()
        val midH = mid.hour + mid.minute / 60.0
        val midShift = if (midH > 12) midH - 24 else midH // -12..12, 0 = midnight
        val dist = when {
            midShift < 0 -> -midShift
            midShift > 3.5 -> midShift - 3.5
            else -> 0.0
        }
        val timing = (100 - dist * 25).coerceIn(0.0, 100.0)
        val deepShare = if (asleep == 0) 0.0 else deep.toDouble() / asleep
        val deepScore = (deepShare / 0.13 * 100).coerceIn(0.0, 100.0)
        return linkedMapOf(
            "Total sleep" to total.roundToInt(), "Efficiency" to efficiency.roundToInt(),
            "Restfulness" to restful.roundToInt(), "Timing" to timing.roundToInt(),
            "Deep sleep" to (if (source == Source.ESTIMATED) (deepScore * 0.5 + 50).roundToInt() else deepScore.roundToInt()),
        )
    }

    fun floorMinute(t: Long): Long = t - Math.floorMod(t, 60L)

    /** "7h 12m", "8h", "45m": the one duration format, shared with the app. */
    fun formatDuration(min: Int): String = when {
        abs(min) < 60 -> "${min}m"
        min % 60 == 0 -> "${min / 60}h"
        else -> "${min / 60}h ${abs(min % 60)}m"
    }

    private const val MOTION_ACTIVE = 3
    private const val MIN_RUN = 20
    private const val MAX_GAP = 20
    private const val MIN_PERIOD = 180
    private const val MAX_PERIOD = 16 * 60
    private const val MIN_WORN_SHARE = 0.75
    /** What a trimmed awake minute becomes: the ring's own light code. */
    private const val TRIMMED_LIGHT = 40

    /**
     * Minutes taken off each end of a run of the ring's awake codes. The ring (firmware/core/pk_sleep.h) calls a minute
     * awake when the weighted movement of the nine minutes around it is high, so one strong turn in bed marks five
     * minutes awake: the two before it and the two after as well.
     *
     * Checked on the 23 people of Walch et al. 2019 (PhysioNet "sleep-accel": a watch's raw movement beside a sleep
     * lab's scoring) whose watch recorded at the ring's 50 samples a second, their movement counted the way the ring
     * counts it. Per night, lab against ring rule as sent against trimmed by 2: awake minutes 31 / 86 / 34, wake-ups of
     * 5 minutes or more 1 / 10 / 2, agreement beyond chance (kappa) 0.30 before and 0.39 after, the same on either half
     * of the people. A watch on the wrist, not a ring on a finger: nights from a ring are the next check.
     * Cole and Kripke's 1992 rule with Webster's 1982 rescoring reaches 0.48 on the same counts, but needs every
     * minute's movement count, which the ring keeps and doesn't send yet.
     */
    const val AWAKE_TRIM_MIN = 2

    /** Sleep this long without a break is settled sleep: the night starts at the first such stretch and ends with the last. */
    const val SETTLED_MIN = 10

    /** A wake-up this long counts against restfulness. The lab's nights above have one of these, the median night. */
    const val LONG_WAKE_MIN = 5

    /** [codes] (ring sleep codes per minute, -1 = none) with [AWAKE_TRIM_MIN] minutes at each end of every awake run turned to light sleep. */
    fun trimAwake(codes: IntArray): IntArray {
        val out = codes.copyOf()
        var i = 0
        while (i < codes.size) {
            if (codes[i] != 0) { i++; continue }
            var j = i
            while (j < codes.size && codes[j] == 0) j++
            for (k in i until j) if (k - i < AWAKE_TRIM_MIN || j - k <= AWAKE_TRIM_MIN) out[k] = TRIMMED_LIGHT
            i = j
        }
        return out
    }

    /** From the start of the first to the end of the last sleep stretch of [SETTLED_MIN] minutes or more, or null without one. */
    fun settled(stages: IntArray): Pair<Int, Int>? {
        var first = -1; var last = -1
        var i = 0
        while (i < stages.size) {
            if (stages[i] == AWAKE) { i++; continue }
            var j = i
            while (j < stages.size && stages[j] != AWAKE) j++
            if (j - i >= SETTLED_MIN) { if (first < 0) first = i; last = j }
            i = j
        }
        return if (first < 0) null else first to last
    }

    /** How many [longWakes] there were. */
    fun longWakeUps(stages: IntArray): Int = longWakes(stages).size

    /** Awake runs of [LONG_WAKE_MIN] minutes or more in [stages], merged like [wakeUps]: (first minute, end exclusive). */
    fun longWakes(stages: IntArray): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var from = 0; var run = 0; var end = -1 // the current wake-up: where it began, its awake minutes, where it ended
        fun close() { if (run >= LONG_WAKE_MIN) out += from to end }
        for ((m, s) in stages.withIndex()) if (s == AWAKE) {
            if (end < 0 || m - end >= WAKE_MERGE_MIN) { close(); from = m; run = 0 }
            run++; end = m + 1
        }
        close()
        return out
    }

    /** Wake-ups closer than this (minutes of sleep between them) are one wake-up, as the hypnogram draws them. */
    const val WAKE_MERGE_MIN = 3

    /** Wake-ups in [stages]: awake runs, counting two separated by under [WAKE_MERGE_MIN] minutes of sleep as one. */
    fun wakeUps(stages: IntArray): Int {
        var count = 0
        var sleepSince = Int.MAX_VALUE // minutes of sleep since the last awake minute
        for (s in stages) {
            if (s == AWAKE) { if (sleepSince >= WAKE_MERGE_MIN) count++; sleepSince = 0 }
            else if (sleepSince != Int.MAX_VALUE) sleepSince++
        }
        return count
    }
}
