package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.PriorityQueue
import kotlin.math.abs

/**
 * End to end against the simulated ring: time sync → paged history → decoder → sleep scoring, the same path the
 * app's service takes. Checks that what comes out matches the synthetic person's real night.
 */
class SimulatorTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private val today = LocalDate.of(2026, 10, 27)

    private class Harness(life: SyntheticLife, startMs: Long, historyBroken: Boolean = false) {
        var now = startMs
        val sim = RingSimulator(life, { now }, historyBroken)
        private var seq = 0L
        private val pending = PriorityQueue<Triple<Long, Long, ByteArray>>(compareBy({ it.first }, { it.second }))
        val clock = RingClock(life.zone)
        val steps = HashMap<Long, Int>()
        val hr = HashMap<Long, Int>()
        val events = mutableListOf<RingEvent>()

        fun send(p: ByteArray) { for (e in sim.onWrite(p)) pending.add(Triple(now + e.delayMs, seq++, e.packet)) }

        /** Runs a full history pass for [days] and returns the pager's reports. */
        fun sync(days: List<Int>): List<HistoryPager.DayReport> {
            val pager = HistoryPager()
            pager.start(days, now)?.let(::send)
            var guard = 0
            while (pager.running && guard++ < 1_000_000) {
                val next = pending.peek()
                if (next != null && next.first <= now + 250) {
                    pending.poll(); now = maxOf(now, next.first)
                    pager.onFrame(next.third, now)?.let(::send)
                    store(Decoder.decode(next.third, clock))
                } else {
                    now += 250
                    pager.tick(now)?.let(::send)
                }
            }
            return pager.reports
        }

        private fun store(ev: RingEvent) {
            events += ev
            when (ev) {
                is RingEvent.StepBlock -> ev.steps.forEachIndexed { i, s -> steps[ev.startUtc + i * 60L] = s }
                is RingEvent.HeartRateMinutes -> ev.minuteAverages().forEach { (t, v) -> hr[t] = v }
                else -> {}
            }
        }
    }

    private fun startMs() = today.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()

    private fun connect(h: Harness, intervalMin: Int) {
        val offset = zone.rules.getOffset(java.time.Instant.ofEpochMilli(h.now)).totalSeconds
        h.send(Commands.timeSync(h.now / 1000, offset))
        h.send(Commands.autoHeartRate(0, 0, 23, 59, true, intervalMin))
    }

    @Test fun fullSyncScoresTheSimulatedNight() {
        val life = SyntheticLife(zone)
        val h = Harness(life, startMs())
        connect(h, intervalMin = 2)
        val reports = h.sync(listOf(0, 1))
        assertEquals(2, reports.size)
        assertTrue(reports.all { it.completed })
        assertTrue("step blocks", reports[0].stepBlocks > 5)

        val input = SleepScorer.Input(h.steps, emptyMap(), h.hr, stepsKnownUntilUtc = h.now / 1000)
        val night = SleepScorer.score(today, zone, input).nightOrNull!!
        val truth = life.plan(today)
        assertTrue("onset off by ${(night.onsetUtc - truth.sleepStartUtc) / 60} min", abs(night.onsetUtc - truth.sleepStartUtc) <= 15 * 60)
        assertTrue("wake off by ${(night.wakeUtc - truth.sleepEndUtc) / 60} min", abs(night.wakeUtc - truth.sleepEndUtc) <= 15 * 60)
        assertTrue("deep ${night.deepMin}", night.deepMin > 20)
        // timestamps come back in true UTC after the local-clock round trip
        assertTrue(h.hr.keys.all { it <= h.now / 1000 })
    }

    @Test fun ringInItsCaseGivesNoNight() {
        val life = SyntheticLife(zone, caseNights = setOf(today))
        val h = Harness(life, startMs())
        connect(h, intervalMin = 2)
        h.sync(listOf(0, 1))
        val result = SleepScorer.score(today, zone, SleepScorer.Input(h.steps, emptyMap(), h.hr, stepsKnownUntilUtc = h.now / 1000))
        assertTrue("$result", result is SleepScorer.Result.Rejected)
    }

    @Test fun brokenHistoryFirmwareSendsNoStepBlocksButStillHeartRate() {
        val h = Harness(SyntheticLife(zone), startMs(), historyBroken = true)
        connect(h, intervalMin = 5)
        val reports = h.sync(listOf(0, 1))
        assertTrue(reports.all { it.stepBlocks == 0 })
        assertTrue(reports[1].hrEnded)
        assertEquals(SleepScorer.Result.Rejected(SleepScorer.NoNight.NO_STEP_HISTORY),
            SleepScorer.score(today, zone, SleepScorer.Input(h.steps, emptyMap(), h.hr, stepsKnownUntilUtc = h.now / 1000)))
    }

    @Test fun liveTotalsArePushedAndKeepAliveIsEchoed() {
        val h = Harness(SyntheticLife(zone), startMs())
        connect(h, 5)
        val pushed = h.sim.tick().map { Decoder.decode(it, h.clock) }
        val total = pushed.filterIsInstance<RingEvent.Activity>().first { !it.summary }
        assertEquals(h.sim.stepsToday(), total.steps)
        assertTrue(total.steps > 500) // a morning commute by 10:00
        assertTrue(h.sim.onWrite(Commands.keepAlive()).single().packet[0] == 0x3a.toByte())
    }
}
