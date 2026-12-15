package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Fix my night: your own corrections to a night Panko detected. Each edit is kept on its own (so the last one can be
 * undone and all of them reset), and [apply] folds them, oldest first, over the detected times into one
 * [Correction] that [SleepScorer] then scores instead of its own period. Pure logic; the app stores the edits.
 *
 * - [Kind.BOUNDS]: fell asleep at a, woke at b.
 * - [Kind.SPLIT_KEEP_FIRST] / [Kind.SPLIT_KEEP_SECOND]: the night was two; cut at a and keep one part (the other is
 *   no longer this night, so it can count as a nap).
 * - [Kind.MERGE]: a sleep next to the night (a..b) belongs to it; the time between counts as awake in bed.
 * - [Kind.AWAKE]: awake in bed from a to b.
 *
 * Every time must fall in the scorer's window for the night (18:00 the evening before to 14:00 that day).
 */
object NightEdits {
    enum class Kind(val key: String) {
        BOUNDS("bounds"), SPLIT_KEEP_FIRST("split_first"), SPLIT_KEEP_SECOND("split_second"), MERGE("merge"), AWAKE("awake");

        companion object { fun of(key: String?): Kind? = values().firstOrNull { it.key == key } }
    }

    data class Edit(val date: LocalDate, val kind: Kind, val aUtc: Long, val bUtc: Long = aUtc, val id: Long = 0, val madeUtc: Long = 0)

    /** The night as you corrected it: [startUtc, endUtc) with spans of it awake in bed. */
    data class Correction(val startUtc: Long, val endUtc: Long, val awake: List<Pair<Long, Long>> = emptyList(), val edits: Int = 0) {
        val spanMin: Int get() = ((endUtc - startUtc) / 60).toInt()
    }

    /** A corrected night must be at least this long, and no longer than the scorer would take. */
    const val MIN_NIGHT_MIN = 30
    const val MAX_NIGHT_MIN = 16 * 60

    /** The scorer's window for the night ending on the morning of [date]. */
    fun window(date: LocalDate, zone: ZoneId): Pair<Long, Long> =
        date.minusDays(1).atTime(LocalTime.of(18, 0)).atZone(zone).toEpochSecond() to date.atTime(LocalTime.of(14, 0)).atZone(zone).toEpochSecond()

    /**
     * A clock time picked for the night of [date] as an instant: 18:00–23:59 is the evening before, 00:00–14:00 that
     * morning. Null between 14:00 and 18:00, which belongs to no night.
     */
    fun atNight(date: LocalDate, zone: ZoneId, minuteOfDay: Int): Long? = when {
        minuteOfDay >= 18 * 60 -> clock(date.minusDays(1), zone, minuteOfDay)
        minuteOfDay <= 14 * 60 -> clock(date, zone, minuteOfDay)
        else -> null
    }

    /** The wall-clock time on [day], so a clock change (DST) that night doesn't shift it by an hour. */
    private fun clock(day: LocalDate, zone: ZoneId, m: Int): Long =
        day.atTime(LocalTime.of(m / 60, m % 60)).atZone(zone).toEpochSecond()

    /**
     * Whether [e], added after [earlier] on a night detected as [detected], would be used by [apply]: false for a
     * split outside the night, an awake span or a join with no night to go with, and the like.
     */
    fun takes(detected: Pair<Long, Long>?, earlier: List<Edit>, e: Edit): Boolean {
        val before = apply(detected, earlier)?.edits ?: 0
        val after = apply(detected, earlier + e)?.edits ?: 0
        return after > before
    }

    /** Whether [e] makes sense on its own: times in the window, in order, a span neither empty nor absurd. */
    fun valid(e: Edit, zone: ZoneId): Boolean {
        val (from, to) = window(e.date, zone)
        if (e.aUtc !in from..to || e.bUtc !in from..to) return false
        return when (e.kind) {
            Kind.BOUNDS -> (e.bUtc - e.aUtc) / 60 in MIN_NIGHT_MIN..MAX_NIGHT_MIN
            Kind.MERGE, Kind.AWAKE -> e.bUtc > e.aUtc
            Kind.SPLIT_KEEP_FIRST, Kind.SPLIT_KEEP_SECOND -> true
        }
    }

    /**
     * Folds [edits] (in the order made) over [detected] (the scorer's own times, or null when it found no night).
     * Edits that need a night and come before there is one, or that would leave less than [MIN_NIGHT_MIN], are
     * skipped. Null when there are no edits or nothing usable is left.
     */
    fun apply(detected: Pair<Long, Long>?, edits: List<Edit>): Correction? {
        if (edits.isEmpty()) return null
        var start = detected?.first
        var end = detected?.second
        val awake = mutableListOf<Pair<Long, Long>>()
        var used = 0
        for (e in edits) {
            val s = start; val en = end
            when (e.kind) {
                Kind.BOUNDS -> {
                    if (e.bUtc - e.aUtc < MIN_NIGHT_MIN * 60L || e.bUtc - e.aUtc > MAX_NIGHT_MIN * 60L) continue
                    start = e.aUtc; end = e.bUtc
                }
                Kind.SPLIT_KEEP_FIRST -> {
                    if (s == null || en == null || e.aUtc - s < MIN_NIGHT_MIN * 60L || e.aUtc >= en) continue
                    end = e.aUtc
                }
                Kind.SPLIT_KEEP_SECOND -> {
                    if (s == null || en == null || en - e.aUtc < MIN_NIGHT_MIN * 60L || e.aUtc <= s) continue
                    start = e.aUtc
                }
                Kind.MERGE -> {
                    if (s == null || en == null || e.bUtc <= e.aUtc) continue
                    val ns = minOf(s, e.aUtc); val ne = maxOf(en, e.bUtc)
                    if ((ne - ns) / 60 > MAX_NIGHT_MIN) continue
                    // the gap between the two sleeps was time awake in bed
                    if (e.bUtc < s) awake += e.bUtc to s
                    if (e.aUtc > en) awake += en to e.aUtc
                    start = ns; end = ne
                }
                Kind.AWAKE -> {
                    if (s == null || en == null || e.bUtc <= e.aUtc) continue
                    awake += e.aUtc to e.bUtc
                }
            }
            used++
        }
        val s = start ?: return null
        val en = end ?: return null
        if (used == 0) return null
        return Correction(s, en, mergeSpans(awake.mapNotNull { (a, b) -> clip(a, b, s, en) }), used)
    }

    /** Whether minute [t] of a corrected night is awake in bed. */
    fun awakeAt(c: Correction, t: Long): Boolean = c.awake.any { t >= it.first && t < it.second }

    private fun clip(a: Long, b: Long, from: Long, to: Long): Pair<Long, Long>? {
        val x = maxOf(a, from); val y = minOf(b, to)
        return if (y > x) x to y else null
    }

    internal fun mergeSpans(spans: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val out = mutableListOf<Pair<Long, Long>>()
        for (sp in spans.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && sp.first <= last.second) out[out.size - 1] = last.first to maxOf(last.second, sp.second) else out += sp
        }
        return out
    }

    /**
     * Sleeps next to the night that could be joined to it: still stretches of at least [minMin] minutes (no steps,
     * heart rate seen in them) within the night's window, ending before [onsetUtc] or starting after [wakeUtc], with
     * at least [gapMin] minutes between them and the night. The nearest one each side, earlier first.
     */
    fun neighbours(steps: Map<Long, Int>, heartRate: Map<Long, Int>, onsetUtc: Long, wakeUtc: Long, windowFrom: Long, windowTo: Long,
                   minMin: Int = 30, gapMin: Int = 10): List<Pair<Long, Long>> {
        val runs = mutableListOf<Pair<Long, Long>>()
        var runStart = -1L
        var t = windowFrom - Math.floorMod(windowFrom, 60L)
        val end = windowTo - Math.floorMod(windowTo, 60L)
        fun close(at: Long) {
            if (runStart >= 0 && (at - runStart) / 60 >= minMin && heartRate.keys.any { it in runStart until at }) runs += runStart to at
            runStart = -1L
        }
        while (t < end) {
            val inNight = t in onsetUtc until wakeUtc
            val still = !inNight && (steps[t] ?: 0) == 0
            if (still) { if (runStart < 0) runStart = t } else close(t)
            t += 60
        }
        close(end)
        val before = runs.filter { it.second <= onsetUtc - gapMin * 60L }.maxByOrNull { it.second }
        val after = runs.filter { it.first >= wakeUtc + gapMin * 60L }.minByOrNull { it.first }
        return listOfNotNull(before, after)
    }

    /** One plain line per edit for the list on the night ("Woke at 07:10"). */
    fun describe(e: Edit, zone: ZoneId): String {
        fun hm(t: Long) = Instant.ofEpochSecond(t).atZone(zone).toLocalTime().withSecond(0).withNano(0).toString()
        return when (e.kind) {
            Kind.BOUNDS -> "Asleep ${hm(e.aUtc)} to ${hm(e.bUtc)}"
            Kind.SPLIT_KEEP_FIRST -> "Split at ${hm(e.aUtc)}, kept the part before"
            Kind.SPLIT_KEEP_SECOND -> "Split at ${hm(e.aUtc)}, kept the part after"
            Kind.MERGE -> "Joined the sleep ${hm(e.aUtc)}–${hm(e.bUtc)}"
            Kind.AWAKE -> "Awake in bed ${hm(e.aUtc)}–${hm(e.bUtc)}"
        }
    }
}
