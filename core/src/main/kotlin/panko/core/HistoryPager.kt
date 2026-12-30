package panko.core

/**
 * Pulls history one day at a time, never sending the next request before the current day's
 * stream has finished. The ring answers one history request at a time; a request that lands
 * mid-stream truncates the one in flight (PulseLoop issue #73: a night of sleep shrank to 45 min).
 *
 * Per day: `10 d` → 0x10 step blocks + 0x11 sleep blocks until [settleMs] of silence → `16 d` →
 * 0x16 heart-rate minutes until `16 ff` (or [hrSettleMs] of silence) → next day.
 *
 * The ring ignores most `10 d` requests: on 21–22 Nov 2026 it answered 140 of 840 (17%), at the
 * same rate for every day, after any command and whatever else it was doing, and a repeat had the
 * same odds as a first try. When it does answer, the first block arrives within a second. So a
 * silent step leg is asked again after [stepStallMs], up to the day's [DayPlan.stepTries], before
 * the pager moves on. `16 d` is answered every time but streams slowly, with pauses.
 *
 * Panko's own firmware closes every step and sleep stream with an all-zero step block dated 23:45 of the day asked
 * for, after the last sleep block (pk_hist.c; all 53 streams in a 25 Dec 2026 log ended that way, and a real block
 * with no steps is never sent). With [endBlock] on, that block ends the leg at once instead of after [settleMs] of
 * silence: about 2 s saved per day asked for. Stock firmware sends the same block, but whether always last isn't
 * known, so there the silence still decides.
 *
 * Pure state machine: the caller feeds frames and clock ticks and writes whatever comes back.
 */
class HistoryPager(
    private val settleMs: Long = 2_000,
    private val stepStallMs: Long = 2_500,
    private val hrSettleMs: Long = 3_500,
    private val stallMs: Long = 6_000,
) {
    enum class Leg { STEPS_SLEEP, HEART_RATE }

    /** One day to fetch: which legs, and how many times to ask for steps and sleep if the ring stays silent. */
    data class DayPlan(val dayOffset: Int, val steps: Boolean = true, val hr: Boolean = true, val stepTries: Int = 1)

    data class DayReport(val dayOffset: Int, var stepBlocks: Int = 0, var sleepBlocks: Int = 0, var hrPackets: Int = 0,
                         var hrEnded: Boolean = false,
                         /** Step blocks with at least one step (the ring also sends an all-zero block every day). */
                         var stepBlocksWithSteps: Int = 0,
                         /** How many `10 d` requests went out for this day (0 if the step leg wasn't planned). */
                         var stepAsks: Int = 0,
                         val plannedSteps: Boolean = true, val plannedHr: Boolean = true) {
        /** The ring sent this day's step and sleep blocks. */
        val stepsAnswered: Boolean get() = stepBlocks + sleepBlocks > 0
        /** The ring sent this day's heart rate (or said it has none). */
        val hrAnswered: Boolean get() = hrEnded || hrPackets > 0
        /** Every leg that was planned for this day was answered. */
        val completed: Boolean get() = (!plannedSteps || stepsAnswered) && (!plannedHr || hrAnswered)
    }

    private val queue = ArrayDeque<DayPlan>()
    private var plan: DayPlan? = null
    var leg: Leg = Leg.STEPS_SLEEP; private set
    private var deadline = 0L
    private var gotData = false
    val reports = mutableListOf<DayReport>()
    private var report: DayReport? = null

    val running: Boolean get() = plan != null

    /** The ring runs Panko firmware: its closing step block ends the step and sleep leg straight away. */
    var endBlock = false

    /** An all-zero step block dated 23:45 (ring time) of some day: how Panko firmware says "that was the day". */
    private fun isEndBlock(p: ByteArray): Boolean =
        p.size >= 20 && (Bytes.u32(p, 1) + 900) % 86_400 == 0L && (5 until 20).all { p[it].toInt() == 0 }

    /** Starts a pass over whole days (both legs, one try each). */
    fun start(dayOffsets: List<Int>, now: Long): ByteArray? = startPlan(dayOffsets.map { DayPlan(it) }, now)

    /** Starts a pass. Returns the first command to send, or null if a pass is already running or there's nothing to do. */
    fun startPlan(days: List<DayPlan>, now: Long): ByteArray? {
        val todo = days.filter { it.steps || it.hr }.distinctBy { it.dayOffset }
        if (running || todo.isEmpty()) return null
        queue.clear(); queue.addAll(todo); reports.clear()
        return nextDay(now)
    }

    fun cancel() { queue.clear(); plan = null; report = null }

    /** Feed every notification. Returns a command to send if this frame finished a leg. */
    fun onFrame(packet: ByteArray, now: Long): ByteArray? {
        if (!running || packet.isEmpty()) return null
        val cmd = packet[0].toInt() and 0xFF
        val r = report ?: return null
        when (leg) {
            Leg.STEPS_SLEEP -> if (cmd == 0x10 || cmd == 0x11) {
                if (cmd == 0x10) {
                    r.stepBlocks++
                    if ((5 until minOf(packet.size, 20)).any { packet[it].toInt() != 0 }) r.stepBlocksWithSteps++
                } else r.sleepBlocks++
                gotData = true; deadline = now + settleMs
                if (endBlock && cmd == 0x10 && isEndBlock(packet)) return legDone(now)
            }
            Leg.HEART_RATE -> if (cmd == 0x16) {
                r.hrPackets++
                if (packet.size > 1 && (packet[1].toInt() and 0xFF) == 0xff) { r.hrEnded = true; return legDone(now) }
                gotData = true; deadline = now + hrSettleMs
            }
        }
        return null
    }

    /** Call regularly (every ~250 ms). Returns a command when a leg settles, stalls or is asked again. */
    fun tick(now: Long): ByteArray? {
        if (!running || now < deadline) return null
        val p = plan ?: return null
        val r = report ?: return null
        if (leg == Leg.STEPS_SLEEP && !gotData && r.stepAsks < p.stepTries) return askSteps(p, r, now)
        return legDone(now)
    }

    private fun askSteps(p: DayPlan, r: DayReport, now: Long): ByteArray {
        r.stepAsks++
        deadline = now + stepStallMs
        return Commands.history(p.dayOffset)
    }

    private fun legDone(now: Long): ByteArray? {
        val p = plan ?: return null
        return if (leg == Leg.STEPS_SLEEP && p.hr) askHr(p, now) else nextDay(now)
    }

    private fun askHr(p: DayPlan, now: Long): ByteArray {
        leg = Leg.HEART_RATE; gotData = false; deadline = now + stallMs
        return Commands.heartRateHistory(p.dayOffset)
    }

    private fun nextDay(now: Long): ByteArray? {
        report?.let { reports.add(it) }
        val p = queue.removeFirstOrNull()
        plan = p
        if (p == null) { report = null; return null }
        gotData = false
        val r = DayReport(p.dayOffset, plannedSteps = p.steps, plannedHr = p.hr)
        report = r
        return if (p.steps) { leg = Leg.STEPS_SLEEP; askSteps(p, r, now) } else askHr(p, now)
    }
}
