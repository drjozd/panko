package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.PriorityQueue

class SessionSchedulerTest {
    private val hr = SessionScheduler.Spot.HEART_RATE

    @Test fun spotDuringSyncWaitsThenStarts() {
        val s = SessionScheduler()
        assertEquals(SessionScheduler.Decision.StartNow, s.requestSync(listOf(0)))
        assertEquals(SessionScheduler.Decision.Queued, s.requestSpot(hr, 0))
        assertNull(s.spot)
        assertEquals(hr, s.syncFinished(1000))
        assertEquals(hr, s.spot)
        assertEquals(46_000L, s.spotDeadline)
    }

    @Test fun syncDuringSpotWaitsThenRuns() {
        val s = SessionScheduler()
        assertEquals(SessionScheduler.Decision.StartNow, s.requestSpot(SessionScheduler.Spot.SPO2, 0))
        assertEquals(SessionScheduler.Decision.Queued, s.requestSync(listOf(0, 1)))
        assertEquals(SessionScheduler.Decision.Busy, s.requestSpot(hr, 10))
        assertEquals(listOf(0, 1), s.spotFinished())
        assertTrue(s.syncing)
        assertNull(s.syncFinished(5000)) // nothing waiting
    }

    @Test fun spotTimesOutAndLinkLossClearsEverything() {
        val s = SessionScheduler()
        s.requestSpot(hr, 0)
        s.requestSync(listOf(0))
        assertTrue(!s.spotTimedOut(45_000))
        assertTrue(s.spotTimedOut(45_001))
        s.reset()
        assertNull(s.spot); assertNull(s.queuedSync)
        assertEquals(SessionScheduler.Decision.StartNow, s.requestSync(listOf(0)))
    }

    /** The real sequence against the simulated ring: a heart-rate check asked for mid-sync arrives after it. */
    @Test fun queuedSpotRunsAfterARealSync() {
        val zone = ZoneId.of("Australia/Sydney")
        var now = LocalDate.of(2026, 10, 27).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
        val sim = RingSimulator(SyntheticLife(zone), { now })
        val clock = RingClock(zone)
        val pending = PriorityQueue<Pair<Long, ByteArray>>(compareBy { it.first })
        fun send(p: ByteArray) = sim.onWrite(p).forEach { pending.add(now + it.delayMs to it.packet) }
        send(Commands.timeSync(now / 1000, zone.rules.getOffset(java.time.Instant.ofEpochMilli(now)).totalSeconds))

        val s = SessionScheduler()
        val pager = HistoryPager()
        s.requestSync(listOf(0)); pager.start(listOf(0), now)?.let(::send)
        assertEquals(SessionScheduler.Decision.Queued, s.requestSpot(hr, now))

        val bpm = mutableListOf<Int>()
        var done = false
        var guard = 0
        while (!done && guard++ < 100_000) {
            val next = pending.peek()
            if (next != null && next.first <= now + 250) {
                pending.poll(); now = maxOf(now, next.first)
                pager.onFrame(next.second, now)?.let(::send)
                when (val ev = Decoder.decode(next.second, clock)) {
                    is RingEvent.LiveHeartRate -> { assertTrue("measuring only after the sync", !s.syncing); if (ev.bpm > 0) bpm += ev.bpm }
                    is RingEvent.HeartRateDone -> { s.spotFinished(); done = true }
                    else -> {}
                }
            } else {
                now += 250
                pager.tick(now)?.let(::send)
                if (s.syncing && !pager.running) s.syncFinished(now)?.let { send(Commands.heartRateStart()) }
            }
        }
        assertTrue(done)
        assertTrue("got readings $bpm", bpm.isNotEmpty() && bpm.all { it in 40..200 })
    }

    @Test fun reconnectTriesDirectlyThenWaitsInTheBackground() {
        val r = ReconnectPolicy(directAttempts = 3)
        val tries = (0 until 5).map { r.next() }
        assertEquals(listOf(false, false, false, true, true), tries.map { it.autoConnect })
        assertEquals(listOf(0L, 2_000L, 2_000L, 2_000L, 5_000L), tries.map { it.delayBeforeMs })
        assertEquals("Connecting", tries[0].announce)
        assertTrue(tries[3].announce!!.startsWith("Waiting"))
        r.reset()
        assertEquals(false, r.next().autoConnect)
    }

    /** In the background the wait grows, so a wedged Bluetooth stack isn't hammered all night; it stops at 10 min. */
    @Test fun backgroundRetriesBackOffToACap() {
        val r = ReconnectPolicy(directAttempts = 3)
        val delays = (0 until 10).map { r.next().delayBeforeMs }
        assertEquals(listOf(0L, 2_000L, 2_000L, 2_000L, 5_000L, 30_000L, 120_000L, 600_000L, 600_000L, 600_000L), delays)
        r.toBackground()
        assertTrue(r.next().autoConnect)
    }

    @Test fun syncPlanAsksForTodayAndEveryUnfinishedPastDay() {
        val today = LocalDate.of(2026, 11, 22)
        val fresh = SyncPlanner.plan(today, SyncLedger())
        assertEquals((0..6).toList(), fresh.map { it.dayOffset })
        assertEquals(SyncPlanner.TODAY_TRIES, fresh[0].stepTries)
        assertTrue(fresh.drop(1).all { it.steps && it.hr && it.stepTries == SyncPlanner.PAST_TRIES })
        // a pass yesterday at 21:00 fetched days 1–6 of then: only the day that has since ended is left
        val l = SyncLedger().record(today.minusDays(1), today.minusDays(1), (1..6).map { HistoryPager.DayReport(it, stepBlocks = 3, hrPackets = 10) })
        assertEquals(listOf(0, 1), SyncPlanner.plan(today, l).map { it.dayOffset })
    }

    @Test fun aPastDayIsFetchedPerLegAndGivenUpAfterRepeatedSilence() {
        val today = LocalDate.of(2026, 11, 22)
        val d1 = today.minusDays(1)
        // HR came, steps didn't: the next pass asks for steps only
        var l = SyncLedger().record(today, today, listOf(HistoryPager.DayReport(1, hrPackets = 50, stepAsks = 3)))
        val p = SyncPlanner.plan(today, l).first { it.dayOffset == 1 }
        assertTrue(p.steps); assertFalse(p.hr)
        repeat(SyncLedger.GIVE_UP - 1) { l = l.record(today, today, listOf(HistoryPager.DayReport(1, stepAsks = 5, plannedHr = false))) }
        assertFalse("a day the ring never answers stops costing every pass", l.stepsNeeded(d1))
        assertEquals(listOf(0), SyncPlanner.plan(today, l).map { it.dayOffset }.filter { it <= 1 })
        // survives prefs, and old days fall out
        val back = SyncLedger.decode(l.encode())
        assertEquals(l.entry(d1), back.entry(d1))
        val later = back.record(today.plusDays(10), today.plusDays(10), emptyList())
        assertEquals("", later.encode())
        assertEquals(SyncLedger.Entry(), SyncLedger.decode("garbage,2026-13-01:s1").entry(d1))
    }

    @Test fun aPassThatCrossedMidnightRecordsNothing() {
        val today = LocalDate.of(2026, 11, 22)
        val l = SyncLedger().record(today, today.plusDays(1), listOf(HistoryPager.DayReport(1, stepBlocks = 5, hrEnded = true)))
        assertTrue(l.stepsNeeded(today.minusDays(1)))
    }

    /**
     * The bug this guards against (21 Nov 2026): completeness needed all seven days to answer in one pass. The ring
     * answers about one request in six, so it never did, the marker stayed at 0, and every night was hidden as
     * "not synced" although its minutes were stored.
     */
    @Test fun historyIsCompleteWhenTodayAnswered() {
        val zone = ZoneId.of("Australia/Sydney")
        val before = LocalDate.of(2026, 11, 20).atTime(20, 0).atZone(zone).toEpochSecond()
        val pass = LocalDate.of(2026, 11, 22).atTime(9, 0).atZone(zone).toEpochSecond()
        val today = HistoryPager.DayReport(0, stepBlocks = 30, sleepBlocks = 32, stepAsks = 5)
        // yesterday was fetched by an earlier pass; an older day still missing doesn't hold today back
        val l = SyncLedger().record(LocalDate.of(2026, 11, 22), LocalDate.of(2026, 11, 22), listOf(HistoryPager.DayReport(1, stepBlocks = 9, hrEnded = true)))
        val silentOlder = HistoryPager.DayReport(2, stepAsks = 5, hrPackets = 400)
        assertEquals(pass, SyncPlanner.completeAfter(before, pass, listOf(today, silentOlder), zone, ledger = l))
        assertEquals(pass, SyncPlanner.completeAfter(0, pass, listOf(today), zone, ledger = l))
        assertEquals(before, SyncPlanner.completeAfter(before, pass, listOf(HistoryPager.DayReport(0, stepAsks = 8, hrPackets = 90)), zone, ledger = l))
        // started at 23:59, finished after midnight: the offsets may have meant different days
        val lateStart = LocalDate.of(2026, 11, 22).atTime(23, 59).atZone(zone).toEpochSecond()
        assertEquals(before, SyncPlanner.completeAfter(before, lateStart, listOf(today), zone, finishedUtc = lateStart + 120, ledger = l))
        // never moves backwards
        assertEquals(pass, SyncPlanner.completeAfter(pass, pass - 600, listOf(today), zone, ledger = l))
    }

    /** Today answered but yesterday's end hasn't come in: last night's window would have a hole, so wait for it. */
    @Test fun completenessWaitsForYesterdaysEnd() {
        val zone = ZoneId.of("Australia/Sydney")
        val day = LocalDate.of(2026, 11, 22)
        val lastNight = day.minusDays(1).atTime(23, 20).atZone(zone).toEpochSecond()
        val pass = day.atTime(7, 30).atZone(zone).toEpochSecond()
        val today = HistoryPager.DayReport(0, stepBlocks = 30, sleepBlocks = 32)
        val pending = SyncLedger().record(day, day, listOf(HistoryPager.DayReport(1, stepAsks = 5)))
        assertEquals(lastNight, SyncPlanner.completeAfter(lastNight, pass, listOf(today), zone, ledger = pending))
        val fetched = SyncLedger().record(day, day, listOf(HistoryPager.DayReport(1, stepBlocks = 40, hrPackets = 9)))
        assertEquals(pass, SyncPlanner.completeAfter(lastNight, pass, listOf(today), zone, ledger = fetched))
        // later the same day the marker is already on today: yesterday no longer holds it back
        assertEquals(pass + 1800, SyncPlanner.completeAfter(pass, pass + 1800, listOf(today), zone, ledger = pending))
        var givenUp = pending
        repeat(SyncLedger.GIVE_UP) { givenUp = givenUp.record(day, day, listOf(HistoryPager.DayReport(1, stepAsks = 5))) }
        assertEquals(pass, SyncPlanner.completeAfter(lastNight, pass, listOf(today), zone, ledger = givenUp))
    }

    @Test fun theDailyEmptyBlockIsNotHistory() {
        val zeroOnly = HistoryPager.DayReport(0, stepBlocks = 1, hrPackets = 40)
        assertEquals(true, SyncPlanner.outcome(listOf(zeroOnly, HistoryPager.DayReport(1, stepBlocks = 1, hrEnded = true))).historyMissing)
        val real = HistoryPager.DayReport(0, stepBlocks = 30, stepBlocksWithSteps = 29)
        assertEquals(false, SyncPlanner.outcome(listOf(real)).historyMissing)
        assertEquals(null, SyncPlanner.outcome(emptyList()).historyMissing)
    }
}
