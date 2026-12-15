package panko.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Which days of history to ask the ring for, and what a finished pass means. The ring keeps about a week
 * (day offsets 0–6).
 *
 * Today is asked for on every pass, with retries, because the ring ignores most history requests (see
 * [HistoryPager]). Each past day is fetched once after it has ended, so the minutes after the day's last
 * sync come in too; the [SyncLedger] remembers which past days are done, so a pass doesn't page through
 * the whole week again.
 */
object SyncPlanner {
    const val MAX_OFFSET = 6
    /** `10 00` asks per pass: at the ring's 17% answer rate, 8 asks get today's history about 3 passes in 4. */
    const val TODAY_TRIES = 8
    const val PAST_TRIES = 5

    /**
     * What to fetch now: today, plus every past day the ring still keeps that the [ledger] says is unfinished.
     * [todayHr] false skips today's heart rate (a quick retry pass right after one that streamed it).
     */
    fun plan(today: LocalDate, ledger: SyncLedger, todayHr: Boolean = true): List<HistoryPager.DayPlan> =
        listOf(HistoryPager.DayPlan(0, hr = todayHr, stepTries = TODAY_TRIES)) + (1..MAX_OFFSET).mapNotNull { k ->
            val d = today.minusDays(k.toLong())
            val steps = ledger.stepsNeeded(d)
            val hr = ledger.hrNeeded(d)
            if (steps || hr) HistoryPager.DayPlan(k, steps, hr, PAST_TRIES) else null
        }

    /** A pass you asked for: these days in full, whatever the ledger says. */
    fun planAll(days: List<Int>): List<HistoryPager.DayPlan> =
        days.map { HistoryPager.DayPlan(it, stepTries = if (it == 0) TODAY_TRIES else PAST_TRIES) }

    /**
     * Step history is known with no gaps up to the start of a pass in which the ring sent today's step and sleep
     * blocks, provided yesterday's end is in too: if the marker is still on an earlier day, yesterday must have been
     * fetched since it ended (or given up, per [ledger], already updated with this pass). Last night's window spans
     * yesterday evening, so a hole there would score the night wrong. A pass that crossed midnight doesn't count:
     * its day offsets may have meant different days.
     */
    fun completeAfter(previousUtc: Long, passStartUtc: Long, reports: List<HistoryPager.DayReport>, zone: ZoneId,
                      finishedUtc: Long = passStartUtc, ledger: SyncLedger): Long {
        val passDate = date(passStartUtc, zone)
        if (passDate != date(finishedUtc, zone)) return previousUtc
        val today = reports.firstOrNull { it.dayOffset == 0 } ?: return previousUtc
        if (!today.stepsAnswered) return previousUtc
        if (date(previousUtc, zone) < passDate && ledger.stepsNeeded(passDate.minusDays(1))) return previousUtc
        return maxOf(previousUtc, passStartUtc)
    }

    fun date(utc: Long, zone: ZoneId): LocalDate = Instant.ofEpochSecond(utc).atZone(zone).toLocalDate()

    /** What a finished pass tells us. */
    data class Outcome(
        /** History is now complete up to the start of this pass. */
        val todayComplete: Boolean,
        /** True: the ring sent no step or sleep history at all (firmware fault). False: it did. Null: can't tell. */
        val historyMissing: Boolean?,
        val summary: String,
    )

    fun outcome(reports: List<HistoryPager.DayReport>): Outcome {
        // the daily all-zero block doesn't count: real history has steps (or the ring's sleep codes) in it
        val anyHistory = reports.any { it.stepBlocksWithSteps + it.sleepBlocks > 0 }
        val asked = reports.filter { it.plannedSteps }
        val missing = when {
            asked.isEmpty() -> null
            anyHistory -> false
            // it answered, with nothing but the daily empty blocks
            asked.any { it.stepsAnswered } -> true
            // silence is the ring's usual flakiness; count it only when the ring had real chances to answer
            asked.sumOf { it.stepAsks } >= TODAY_TRIES -> true
            else -> null
        }
        return Outcome(
            todayComplete = reports.firstOrNull { it.dayOffset == 0 }?.stepsAnswered == true,
            historyMissing = missing,
            summary = reports.joinToString(", ") { r ->
                "d${r.dayOffset}: " + listOfNotNull(
                    if (r.plannedSteps) "${r.stepBlocks} step, ${r.sleepBlocks} sleep (${r.stepAsks} ${if (r.stepAsks == 1) "ask" else "asks"})" else null,
                    if (r.plannedHr) "${r.hrPackets} HR" else null,
                ).joinToString(", ")
            },
        )
    }
}

/**
 * Which past days have been fetched from the ring since they ended, per leg. A day the ring keeps ignoring is
 * given up after [GIVE_UP] passes, so one bad day can't make every pass long. Stored as a short string in prefs.
 */
class SyncLedger private constructor(private val days: MutableMap<LocalDate, Entry>) {
    data class Entry(val steps: Boolean = false, val hr: Boolean = false, val misses: Int = 0)

    constructor() : this(HashMap())

    fun entry(d: LocalDate): Entry = days[d] ?: Entry()
    fun stepsNeeded(d: LocalDate) = entry(d).let { !it.steps && it.misses < GIVE_UP }
    fun hrNeeded(d: LocalDate) = entry(d).let { !it.hr && it.misses < GIVE_UP }

    /**
     * Records a finished pass that started on [passDate] (local). Only past days count, and only if the pass
     * didn't cross midnight. Entries older than the ring's memory are dropped.
     */
    fun record(passDate: LocalDate, finishedDate: LocalDate, reports: List<HistoryPager.DayReport>): SyncLedger {
        if (passDate == finishedDate) for (r in reports) {
            if (r.dayOffset < 1) continue
            val d = passDate.minusDays(r.dayOffset.toLong())
            val e = entry(d)
            val steps = e.steps || (r.plannedSteps && r.stepsAnswered)
            val hr = e.hr || (r.plannedHr && r.hrAnswered)
            // only the step leg counts towards giving up: heart rate is answered every time
            val missed = r.plannedSteps && !r.stepsAnswered
            days[d] = Entry(steps, hr, e.misses + if (missed) 1 else 0)
        }
        days.keys.removeAll { it < passDate.minusDays(SyncPlanner.MAX_OFFSET.toLong() + 1) }
        return this
    }

    /** `2026-11-20:sh0,2026-11-19:-2` — s = steps fetched, h = heart rate fetched, then misses. */
    fun encode(): String = days.entries.sortedBy { it.key }.joinToString(",") { (d, e) ->
        "$d:${if (e.steps) "s" else ""}${if (e.hr) "h" else ""}${if (!e.steps && !e.hr) "-" else ""}${e.misses}"
    }

    companion object {
        /** Passes: at 5 asks a pass and 17% answered, a day is given up about once in a hundred. */
        const val GIVE_UP = 8

        fun decode(s: String?): SyncLedger {
            val m = HashMap<LocalDate, Entry>()
            for (part in s.orEmpty().split(',')) {
                val (d, v) = part.split(':').takeIf { it.size == 2 } ?: continue
                val date = runCatching { LocalDate.parse(d) }.getOrNull() ?: continue
                val misses = v.filter { it.isDigit() }.toIntOrNull() ?: 0
                m[date] = Entry('s' in v, 'h' in v, misses)
            }
            return SyncLedger(m)
        }
    }
}
