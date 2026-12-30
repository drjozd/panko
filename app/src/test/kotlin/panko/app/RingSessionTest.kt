package panko.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.app.data.DailyTotals
import panko.app.data.MinuteKind
import panko.app.data.Reading
import panko.app.data.ReadingKind
import panko.app.data.Tag
import panko.app.ring.RingSession
import panko.app.ring.RingTransport
import panko.app.ring.SessionClock
import panko.app.ring.SessionHost
import panko.app.ring.SessionPrefs
import panko.app.ring.SessionStore
import panko.core.HeartRateProfile
import panko.core.RingSimulator
import panko.core.SessionScheduler
import panko.core.SyntheticLife
import java.time.LocalDate
import java.time.ZoneId
import java.util.PriorityQueue

/**
 * The ring session end to end, on the JVM: the real [RingSession] talking to [RingSimulator] through a fake transport,
 * on a virtual clock. Covers what used to be untested service orchestration: reconnecting after days away, losing the
 * link mid-sync, a spot check queued behind a sync, and the phone's clock jumping.
 */
class RingSessionTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private val start = LocalDate.of(2026, 10, 27).atTime(9, 0).atZone(zone).toEpochSecond()

    /** A tiny event loop with a virtual clock. Wall time can be made to jump; elapsed time never does. */
    private inner class World(private val startUtc: Long = start, deskDay: Boolean = false) {
        var elapsed = 0L
        var wallOffsetS = 0L
        /** The phone's time zone; tests move it to simulate travel. */
        var phoneZone: ZoneId = this@RingSessionTest.zone
        private var seq = 0L
        private val queue = PriorityQueue<Triple<Long, Long, () -> Unit>>(compareBy({ it.first }, { it.second }))
        fun at(delayMs: Long, f: () -> Unit) { queue.add(Triple(elapsed + delayMs, seq++, f)) }
        fun utc() = startUtc + elapsed / 1000 + wallOffsetS

        val prefs = MemoryPrefs()
        val store = MemoryStore()
        val life = SyntheticLife(zone, deskDay = deskDay)
        val sim = RingSimulator(life, { utc() * 1000 })
        /** Stored heart-rate minutes in [from, to) whose value isn't what the person's heart actually did then. */
        fun misplacedHeartRate(from: Long, to: Long) =
            store.minutes[MinuteKind.HEART_RATE].orEmpty().filter { (t, v) -> t in from until to && life.heartRateAt(t) != v }
        var transport: FakeTransport? = null
        val clock = object : SessionClock {
            override fun elapsedMs() = elapsed
            override fun utc() = this@World.utc()
            override val zone: ZoneId get() = phoneZone
        }
        private var tickPending = false
        var nudges = 0
        var historyUpdates = 0
        val alerts = mutableListOf<String>()
        val pulseLines = mutableListOf<IntArray>()
        val host = object : SessionHost {
            override fun nudge() { nudges++ }
            override fun historyUpdated() { historyUpdates++ }
            override fun alert(title: String, text: String) { alerts += title }
            override fun pulse(samples: IntArray) { pulseLines += samples }
            override fun schedule(delayMs: Long, block: () -> Unit) = at(delayMs, block)
            override fun wantFastTick() = tick(0)
        }
        val session = RingSession({ l -> FakeTransport(this, l).also { transport = it } }, prefs, store, clock, host)

        private fun tick(delay: Long) {
            if (tickPending && delay > 0) return
            tickPending = true
            at(delay) { tickPending = false; tick(session.tick()) }
        }

        fun begin() { session.start(); tick(0) }

        /** Delivers what the simulated ring says on its own (step pushes, battery, stream), once a second. */
        fun pumpSim() {
            at(1000) {
                val t = transport
                if (t != null && t.state == RingTransport.State.READY) for (p in sim.tick()) t.deliver(p)
                pumpSim()
            }
        }

        fun runFor(ms: Long) {
            val end = elapsed + ms
            while (true) {
                val next = queue.peek() ?: break
                if (next.first > end) break
                queue.poll(); elapsed = maxOf(elapsed, next.first); next.third()
            }
            elapsed = end
        }
    }

    /** Delivers what the simulated ring answers, after its realistic delays; can be taken out of range. */
    private class FakeTransport(private val w: RingSessionTest.World, private val l: RingTransport.Listener) : RingTransport {
        override var state = RingTransport.State.IDLE
        override var address: String? = null
        override val bluetoothOn = true
        var inRange = true
        /** The next drop reports a failure no retry can fix (not a ring). */
        var failPermanently = false
        override var failedPermanently = false
        /** The permanent failure is the ring service missing from discovery. */
        var missingService = false
        override var serviceMissing = false
        var connects = 0
        /** Every fast-link request, in order. */
        val fastAsks = mutableListOf<Boolean>()
        override fun fastLink(on: Boolean) { fastAsks += on }
        /** The ring stops answering (but the link stays up). */
        var mute = false
        val sent = mutableListOf<ByteArray>()

        override fun connect(address: String, autoConnect: Boolean) {
            connects++
            failedPermanently = false; serviceMissing = false
            this.address = address
            state = RingTransport.State.CONNECTING; l.onState(state, "connecting")
            w.at(200) {
                if (state != RingTransport.State.CONNECTING) return@at
                if (!inRange) { state = RingTransport.State.DISCONNECTED; l.onState(state, "out of range"); return@at }
                state = RingTransport.State.READY; l.onState(state, "ready"); l.onReady()
            }
        }

        override fun close() { if (state != RingTransport.State.IDLE) { state = RingTransport.State.IDLE; l.onState(state, "closed") } }

        override fun send(p: ByteArray) {
            if (state != RingTransport.State.READY) return
            sent += p
            l.onSent(p)
            if (mute) return
            for (e in w.sim.onWrite(p)) w.at(e.delayMs) { if (state == RingTransport.State.READY) l.onPacket(e.packet) }
        }

        fun deliver(p: ByteArray) = l.onPacket(p)

        fun dropLink() {
            inRange = false; failedPermanently = failPermanently; serviceMissing = failPermanently && missingService
            state = RingTransport.State.DISCONNECTED; l.onState(state, if (failPermanently) "Not a ring" else "lost")
        }
    }

    private class MemoryPrefs : SessionPrefs {
        override var ringAddress: String? = "02:00:00:AB:CD:EF"
        override var ringName: String? = "Anko"
        override var provenRing: String? = null
        override var linkDrops: String? = null
        override var keepConnected = true
        override val demoRing = false
        override val ageOrDefault = 36
        override val male = true
        override val heightOrDefault = 170
        override val weightOrDefault = 60
        override val stepGoal = 8000
        override val autoHrEnabled = true
        override var heartRateProfile = HeartRateProfile.CONTINUOUS
        override val batteryGuard = true
        override var continuousHeart = false
        override var movingReadings = false
        override val nightStartMin = 22 * 60
        override val nightEndMin = 8 * 60
        override var nudgesOn = false
        override val shortVideo = false
        override var historyCompleteUtc = 0L
        /** The disk is "full": writing the sync ledger fails. */
        var failLedger = false
        override var syncLedger: String? = null
            set(v) { if (failLedger) throw IllegalStateException("disk full"); field = v }
        override var chargeState: String? = null
        override var lastSyncUtc = 0L
        override var lastHistoryUtc = 0L
        override var lastSentHrInterval = -1
        override var lowBatteryWarned = false
        override var ringZoneId: String? = null
        override var ringZoneChangedUtc = 0L
        override var ringClockSetUtc = 0L
        override var ringOffsetS = Int.MIN_VALUE
        override var restNextSeq = 0L
    }

    private class MemoryStore : SessionStore {
        val logs = mutableListOf<String>()
        val minutes = HashMap<MinuteKind, MutableMap<Long, Int>>()
        val daily = HashMap<LocalDate, DailyTotals>()
        val readingsList = mutableListOf<Reading>()
        override fun log(msg: String) { logs += msg }
        val packets = mutableListOf<Pair<Long, String>>()
        override fun raw(dir: String, hex: String, tMs: Long) { if (dir == "rx" && hex.startsWith("a1")) packets += tMs to hex }
        override fun putMinutes(kind: MinuteKind, values: List<Pair<Long, Int>>) { minutes.getOrPut(kind) { HashMap() }.putAll(values) }
        /** The disk is "full": saving a spot reading fails. */
        var failSpotReadings = false
        override fun putReading(kind: ReadingKind, tUtc: Long, v1: Int, v2: Int?, v3: Int?, note: String?) {
            if (failSpotReadings && kind == ReadingKind.HEART_RATE_SPOT) throw IllegalStateException("disk full")
            readingsList += Reading(tUtc, kind.key, v1, v2, v3, note)
        }
        override fun putDaily(day: LocalDate, tUtc: Long, totals: DailyTotals) { daily[day] = totals }
        override fun prune(keepDays: Int) {}
        val workouts = mutableListOf<panko.core.Workout.Record>()
        override fun putWorkout(w: panko.core.Workout.Record) { workouts += w }
        override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long) = minutes[kind].orEmpty().filterKeys { it in fromUtc until toUtc }
        override fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int) =
            readingsList.filter { it.kind == kind.key && it.utc in fromUtc until toUtc }.sortedByDescending { it.utc }.take(limit)
        override fun latest(kind: ReadingKind) = readings(kind, 0, Long.MAX_VALUE, 1).firstOrNull()
        override fun dailyTotals(day: LocalDate): DailyTotals? = null
        override fun tags(from: LocalDate, toInclusive: LocalDate): List<Tag> = emptyList()
        override val historyCompleteUtc = 0L
        fun syncs() = logs.filter { it.startsWith("Sync started") }
    }

    private fun stepsOn(w: World, day: LocalDate): Int {
        val from = day.atStartOfDay(zone).toEpochSecond(); val to = day.plusDays(1).atStartOfDay(zone).toEpochSecond()
        return w.store.minutes(MinuteKind.STEPS, from, to).values.sum()
    }

    @Test fun reconnectingAfterThreeDaysAwayFetchesTheWholeGap() {
        val w = World()
        val before = LocalDate.of(2026, 10, 24).atTime(20, 0).atZone(zone).toEpochSecond()
        w.prefs.historyCompleteUtc = before
        w.begin(); w.runFor(5 * 60_000)
        // nothing on record about the past week yet: all of it
        assertEquals("Sync started for day offsets [0, 1, 2, 3, 4, 5, 6]", w.store.syncs().first())
        assertTrue("steps fetched for the day in the middle of the gap", stepsOn(w, LocalDate.of(2026, 10, 25)) > 0)
        assertTrue(w.prefs.historyCompleteUtc > before)
    }

    /** A manual heart-rate reading on V124 or later shows the pulse live: the bit goes on for the reading only. */
    @Test fun manualReadingStreamsThePulseLine() {
        val w = World()
        w.sim.firmwareVersion = 124
        w.session.sensors = object : panko.app.ring.SensorHooks {
            override var pulseLine = false
            private var sent = false
            override fun update() { if (pulseLine != sent) { w.session.txWhenQuiet(panko.core.Commands.sensorStream(false, pulseLine)); sent = pulseLine } }
        }
        w.begin(); w.runFor(5 * 60_000)
        fun sentHex(): List<String> = w.transport!!.sent.map { panko.core.Bytes.hex(it) }
        val before = sentHex().size
        w.session.measure(panko.core.SessionScheduler.Spot.HEART_RATE); w.runFor(40_000)
        val sent = sentHex().drop(before)
        assertTrue("pulse bit on before the reading starts: $sent", sent.indexOfFirst { it.startsWith("5002") } in 0 until sent.indexOfFirst { it.startsWith("14b4") })
        assertTrue("and off afterwards: $sent", sent.last { it.startsWith("50") }.startsWith("5000"))
        val lines = w.pulseLines
        assertTrue("the line was handed on while measuring: ${lines.size}", lines.count { it.isNotEmpty() } >= 20)
        assertTrue("never more than the window", lines.all { it.size <= panko.core.PulseLine.KEEP })
        assertTrue("it grows", lines.filter { it.isNotEmpty() }.let { it.last().size > it.first().size })
        assertEquals("cleared when the reading ends", 0, lines.last().size)
        assertTrue("the frames stay out of the packet log", w.store.packets.none { it.second.startsWith("a1") })
        assertTrue("the reading itself still finishes with a value", w.store.logs.none { it.contains("Pulse recording") })
    }

    /** V124: a spot heart-rate reading with the raw pulse flag on; frames are counted and the flag is cleared after. */
    @Test fun recordsRawPulseOnV124() {
        val stock = World()
        stock.begin(); stock.runFor(5 * 60_000)
        stock.session.recordPulse(); stock.runFor(1000)
        assertTrue("stock firmware: refused", stock.store.logs.last { it.startsWith("Pulse") }.contains("needs firmware V124"))

        val w = World()
        w.sim.firmwareVersion = 124
        // the session only asks; the sensor controller owns the 0x50 flag (its own test covers the bit arithmetic)
        w.session.sensors = object : panko.app.ring.SensorHooks {
            override var pulse = false
            private var sent = false
            override fun update() { if (pulse != sent) { w.session.txWhenQuiet(panko.core.Commands.sensorStream(false, pulse)); sent = pulse } }
        }
        w.begin(); w.runFor(5 * 60_000)
        fun sentHex(): List<String> = w.transport!!.sent.map { panko.core.Bytes.hex(it) }
        val before = sentHex().size
        w.session.recordPulse(minutes = 1); w.runFor(90_000)
        val sent = sentHex().drop(before)
        assertTrue("pulse bit on before the reading starts: $sent", sent.indexOfFirst { it.startsWith("5002") } in 0 until sent.indexOfFirst { it.startsWith("14b4") })
        assertTrue("and off afterwards", sent.last { it.startsWith("50") }.startsWith("5000"))
        // the ring's own per-minute reading would restart the sensor mid-recording: off first, back on after
        val schedule = sent.filter { it.startsWith("19") }.map { it.substring(10, 12) }
        assertEquals("schedule off, then on again: $sent", listOf("00", "01"), schedule)
        assertTrue(sent.indexOfFirst { it.startsWith("19") } < sent.indexOfFirst { it.startsWith("14b4") })
        val summary = w.store.logs.last { it.startsWith("Pulse recording finished") }
        // the simulated ring ends each reading after 11 s; the recording starts the next until its minute is up
        assertTrue("readings back to back: $sent", sent.count { it.startsWith("14b4") } >= 5)
        assertTrue("ends on its own clock", summary.contains(" over 5") || summary.contains(" over 6"))
        assertTrue(summary, Regex("""\d{3,} frames in \d+ packets, [5-7] readings""").containsMatchIn(summary) && summary.contains("at least 0 broken batches"))
        assertTrue("arrival times in milliseconds", w.store.packets.any { it.first % 1000 != 0L })
    }

    /** A workout keeps the raw pulse coming for as long as it runs, survives a dropped link, and is saved when stopped. */
    @Test fun workoutRunsUntilStoppedAndSurvivesADroppedLink() {
        val w = World()
        w.sim.firmwareVersion = 124
        w.session.sensors = object : panko.app.ring.SensorHooks {
            override var pulse = false
            private var sent = false
            override fun update() { if (pulse != sent) { w.session.txWhenQuiet(panko.core.Commands.sensorStream(false, pulse)); sent = pulse } }
            override fun onDisconnected() { pulse = false; sent = false }
        }
        w.begin(); w.runFor(5 * 60_000)
        fun sentHex(): List<String> = w.transport!!.sent.map { panko.core.Bytes.hex(it) }
        val before = sentHex().size
        w.session.startWorkout(panko.core.Workout.Kind.WALK); w.runFor(3 * 60_000)
        var live = w.session.live.value.workout
        assertTrue("running and recording: $live", live != null && live.running && live.recording)
        assertTrue("pulse bit on", sentHex().drop(before).any { it.startsWith("5002") })
        // the pulse recorder's 30-minute cap and its own stop do not apply: three minutes in, readings still follow each other
        assertTrue(sentHex().drop(before).count { it.startsWith("14b4") } >= 5)
        w.session.recordPulse(); w.runFor(1000)
        assertTrue("the pulse recorder cannot stop a workout", w.session.live.value.workout?.running == true)

        w.transport!!.dropLink(); w.runFor(30_000)
        live = w.session.live.value.workout
        assertTrue("a dropped link pauses it: $live", live != null && live.running && !live.recording)
        assertTrue(w.store.workouts.isEmpty())
        w.transport!!.inRange = true; w.runFor(15 * 60_000)
        live = w.session.live.value.workout
        assertTrue("and it picks up when the ring is back: $live", live != null && live.running && live.recording)

        w.session.stopWorkout(); w.runFor(2000)
        live = w.session.live.value.workout
        assertTrue("stopped: $live", live != null && !live.running)
        assertEquals(1, w.store.workouts.size)
        val rec = w.store.workouts.single()
        assertEquals(panko.core.Workout.Kind.WALK, rec.kind)
        assertTrue("about 18 minutes: ${rec.seconds}", rec.seconds in 17 * 60..20 * 60)
        assertTrue("the ring's own figure on a moving hand is not saved as a spot reading",
            w.store.readingsList.none { it.kind == panko.app.data.ReadingKind.HEART_RATE_SPOT.key && it.utc >= rec.startUtc })
        assertTrue("the schedule is back on", sentHex().last { it.startsWith("19") }.substring(10, 12) == "01")
    }

    /** Raw frames arriving with no reading of the phone's own are one of the ring's periodic readings: heard, and logged when they stop. */
    @Test fun aPeriodicReadingIsHeard() {
        val w = World()
        w.sim.firmwareVersion = 124
        var asked = 0
        w.session.sensors = object : panko.app.ring.SensorHooks {
            override var pulse = false
                set(v) { if (v && !field) asked++; field = v }
            override var pulseListen = false
        }
        w.prefs.movingReadings = true
        w.begin(); w.runFor(5 * 60_000)
        assertTrue("the pulse bit is left on between readings", w.session.sensors.pulseListen)
        val frame = ByteArray(20).also { it[0] = 0xa1.toByte(); it[1] = 2 }
        for (i in 0 until 240) w.at(i * 83L) { w.transport!!.deliver(frame) } // twenty seconds of frames
        w.runFor(10_000)
        assertEquals("movement is asked for beside it", 1, asked)
        assertTrue(w.session.sensors.pulse)
        w.runFor(30_000)
        assertTrue("and switched off when the frames stop", !w.session.sensors.pulse)
        val line = w.store.logs.single { it.startsWith("Periodic reading heard") }
        assertTrue(line, line.contains("hand still, the ring's own stands"))
        assertTrue(w.store.readingsList.none { it.kind == panko.app.data.ReadingKind.HEART_RATE_MOVING.key })
    }

    /** Continuous reading starts itself by day, keeps no raw frames, gives way to a workout started by hand, and stays off at night. */
    @Test fun continuousReadingRunsByDayWithoutRawFrames() {
        fun world(startUtc: Long) = World(startUtc).also { w ->
            w.sim.firmwareVersion = 124
            w.session.sensors = object : panko.app.ring.SensorHooks {
                override var pulse = false
                private var sent = false
                override fun update() { if (pulse != sent) { w.session.txWhenQuiet(panko.core.Commands.sensorStream(false, pulse)); sent = pulse } }
                override fun onDisconnected() { pulse = false; sent = false }
            }
            w.prefs.continuousHeart = true
            w.begin()
        }
        val w = world(start); w.runFor(5 * 60_000)
        var live = w.session.live.value.workout
        assertTrue("started by itself: $live", live != null && live.running && live.recording && live.kind == panko.core.Workout.Kind.CONTINUOUS)
        assertTrue("no raw pulse frames kept", w.store.packets.none { it.second.contains("a1") && it.second.length > 20 && it.second.startsWith("a1") })

        w.session.startWorkout(panko.core.Workout.Kind.WALK); w.runFor(60_000)
        live = w.session.live.value.workout
        assertTrue("a workout takes over: $live", live != null && live.running && live.recording && live.kind == panko.core.Workout.Kind.WALK)
        w.session.stopWorkout(); w.runFor(3 * 60_000)
        live = w.session.live.value.workout
        assertTrue("and continuous reading comes back after it: $live", live != null && live.running && live.kind == panko.core.Workout.Kind.CONTINUOUS)
        assertEquals(listOf(panko.core.Workout.Kind.WALK), w.store.workouts.map { it.kind }.filter { it != panko.core.Workout.Kind.CONTINUOUS })

        w.runFor(40 * 60_000)
        assertTrue("stopped and started again each half hour: ${w.store.logs.filter { it.startsWith("Workout (Continuous)") }}",
            w.store.logs.count { it.startsWith("Workout (Continuous) ended") } >= 2)
        w.prefs.continuousHeart = false; w.runFor(60_000)
        assertTrue("off when switched off", w.session.live.value.workout?.running != true)

        val night = world(start + 14 * 3600); night.runFor(10 * 60_000) // 23:00
        assertTrue("not at night: ${night.session.live.value.workout}", night.session.live.value.workout == null)
    }

    /** In the case: charging, one notification at 100%, then "charged" once the flag drops, until it's worn again. */
    @Test fun chargingInTheCase() {
        val w = World()
        w.begin(); w.pumpSim(); w.runFor(5 * 60_000)
        w.sim.inCase = true
        w.runFor(60_000)
        assertTrue(w.session.live.value.charging)
        assertTrue(w.session.live.value.onCharger)
        w.session.syncNow(0); w.runFor(60_000)
        assertTrue(w.store.logs.last { it.startsWith("No step") }.endsWith("(normal)"))
        w.runFor(10 * 60_000)
        assertEquals(100, w.session.live.value.battery)
        assertEquals(listOf("Ring charged"), w.alerts)
        w.runFor(40 * 60_000)
        val l = w.session.live.value
        assertFalse("the charger finished", l.charging)
        assertTrue("still in the case", l.docked)
        assertFalse("a ring on its charger answers no history: no warning", l.historyMissing)
        assertEquals(listOf("Ring charged"), w.alerts)
        // the case tops it up again: no second notification
        w.sim.drain(1); w.sim.inCase = true
        w.runFor(5 * 60_000)
        assertEquals(listOf("Ring charged"), w.alerts)
        // taken out and walked with
        w.sim.inCase = false
        w.runFor(30 * 60_000)
        assertFalse(w.session.live.value.docked)
    }

    /** The real ring answers about one `10 d` request in six, at random: history must still complete, and later passes stay short. */
    @Test fun aRingThatIgnoresMostHistoryRequestsStillSyncs() {
        val w = World()
        w.sim.historyAnswerRate = 0.17
        // a pass misses today about one time in five; quick retry passes (5 min apart) catch up, yesterday's end too
        w.begin(); w.runFor(35 * 60_000)
        assertTrue(w.prefs.historyCompleteUtc > 0)
        assertTrue(stepsOn(w, LocalDate.of(2026, 10, 27)) > 0)
        w.runFor(2 * 60 * 60_000L) // four more passes
        val last = w.store.syncs().last()
        assertEquals("the week is done: only today is asked for", "Sync started for day offsets [0]", last)
        assertFalse(w.session.live.value.historyMissing)
    }

    // ---- rest blocks (Panko firmware 1.209+) -------------------------------------------------

    private fun rest(w: World, minutesAgo: Long, rmssd: Int = 50, flags: Int = 1, ox: Int = 0, lost: Boolean = false) =
        RingSimulator.RestRecord(w.utc() / 60 - minutesAgo, rmssd, 56, 57, 3, ox, flags, lost)

    @Test fun restBlocksAreFetchedAfterASyncFromWhereTheLastFetchStopped() {
        val w = World()
        w.sim.firmwareVersion = 209
        w.sim.restFirstSeq = 40
        w.sim.restRecords += listOf(rest(w, 90, rmssd = 48), rest(w, 80, lost = true), rest(w, 70, rmssd = 52, flags = 3, ox = 95),
            rest(w, 60, flags = 0), rest(w, 50, rmssd = 44, flags = 5), rest(w, 60L * 24 * 400)) // the last: from before the clock was set
        w.begin(); w.runFor(3 * 60_000)
        // the stored number (0) is older than anything the ring holds: it starts from the oldest kept
        assertEquals(46L, w.prefs.restNextSeq)
        val windows = w.store.minutes[MinuteKind.REST_WINDOW].orEmpty()
        assertEquals("the lost slot and the undated block are not stored", 4, windows.size)
        assertEquals(setOf(1, 3, 0, 5), windows.values.toSet())
        assertEquals(listOf(44, 48, 52), w.store.minutes[MinuteKind.REST_HRV].orEmpty().values.sorted())
        assertEquals("the oxygen figure (95) is stored as the percentage it reads as", listOf(96), w.store.minutes[MinuteKind.OXYGEN].orEmpty().values.toList())
        assertEquals(3, w.store.minutes[MinuteKind.BREATHS_X4].orEmpty().size)
        assertTrue(w.store.logs.any { it == "Rest blocks: 4 new from the ring" })
        assertEquals("the ring's own account is logged once while it doesn't change",
            listOf("Ring rest windows: record log open, 6 records kept, hand still for 0 min, no window started since it restarted, 0 windows in a row without a steady pulse, switches 7"),
            w.store.logs.filter { it.startsWith("Ring rest windows") })
        assertTrue("history is announced once the blocks are in", w.historyUpdates >= 1)
        val asked = w.transport!!.sent.count { (it[0].toInt() and 0xff) == 0xb6 }
        assertEquals(6, asked) // one request a record: the last answer says there are no more
        w.sim.restRecords += rest(w, 5, rmssd = 61)
        w.runFor(31 * 60_000)
        assertEquals(47L, w.prefs.restNextSeq)
        assertEquals(5, w.store.minutes[MinuteKind.REST_WINDOW].orEmpty().size)
        // a ring whose record log didn't open says so, and gives nothing
        w.sim.restLogOpen = false
        w.runFor(31 * 60_000)
        assertTrue(w.store.logs.last { it.startsWith("Ring rest windows") }.startsWith("Ring rest windows: RECORD LOG NOT OPEN, 0 records kept"))
        assertEquals(5, w.store.minutes[MinuteKind.REST_WINDOW].orEmpty().size)
    }

    @Test fun olderFirmwareIsNeverAskedForRestBlocks() {
        val w = World()
        w.begin(); w.runFor(35 * 60_000)
        assertEquals(0, w.transport!!.sent.count { (it[0].toInt() and 0xff) == 0xb6 || (it[0].toInt() and 0xff) == 0xb5 })
        assertTrue(w.historyUpdates >= 1)
    }

    @Test fun aRingThatStopsAnsweringEndsTheFetchAndTheNextPassResumes() {
        val w = World()
        w.sim.firmwareVersion = 209
        w.sim.restRecords += listOf(rest(w, 90), rest(w, 80), rest(w, 70))
        w.begin(); w.runFor(3 * 60_000)
        assertEquals(3L, w.prefs.restNextSeq)
        w.sim.restRecords += listOf(rest(w, 20), rest(w, 10))
        w.sim.firmwareVersion = 208 // stops answering b6 (the session still knows it as 209)
        val before = w.historyUpdates
        w.runFor(31 * 60_000)
        assertEquals(3L, w.prefs.restNextSeq)
        assertTrue("the pass still ends", w.historyUpdates > before)
        w.sim.firmwareVersion = 209
        w.runFor(31 * 60_000)
        assertEquals(5L, w.prefs.restNextSeq)
        assertEquals(5, w.store.minutes[MinuteKind.REST_WINDOW].orEmpty().size)
    }

    /** The service stays alive while the ring is away for days: the next connect must still fill the gap. */
    @Test fun aLongAbsenceWithinOneRunIsStillFilled() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        val firstComplete = w.prefs.historyCompleteUtc
        assertTrue(firstComplete > 0)
        w.transport!!.dropLink()
        w.runFor(3 * 86_400_000L) // three days out of range, reconnect attempts failing
        w.transport!!.inRange = true
        w.session.reconnectNow(); w.runFor(5 * 60_000)
        assertEquals("Sync started for day offsets [0, 1, 2, 3]", w.store.syncs().last())
        assertTrue(w.prefs.historyCompleteUtc > firstComplete)
    }

    @Test fun losingTheLinkMidSyncLeavesHistoryIncompleteAndRetries() {
        val w = World()
        w.begin(); w.runFor(2_500) // connected, first sync just started
        assertTrue(w.session.live.value.syncing)
        w.transport!!.dropLink(); w.runFor(1_000)
        assertFalse(w.session.live.value.syncing)
        assertEquals("nothing is marked complete by a pass that never finished", 0L, w.prefs.historyCompleteUtc)
        w.transport!!.inRange = true
        w.runFor(60_000) // the session reconnects on its own
        assertTrue(w.session.live.value.connected)
        w.runFor(5 * 60_000)
        assertTrue(w.prefs.historyCompleteUtc > 0)
    }

    /** A firmware update borrows the ring: Panko lets go, stays away however long it takes, then connects at once. */
    @Test fun holdingTheRingForAFirmwareUpdate() {
        val w = World()
        w.begin(); w.runFor(30_000)
        assertTrue(w.session.live.value.connected)
        w.session.hold(true); w.runFor(1_000)
        assertFalse(w.session.live.value.connected)
        val connects = w.transport!!.connects
        w.runFor(10 * 60_000) // ten minutes of updating: no reconnect attempt in the way
        assertEquals(connects, w.transport!!.connects)
        w.session.reconnectNow(); w.runFor(5_000)  // even a tap on Connect waits for the update
        assertEquals(connects, w.transport!!.connects)
        w.session.hold(false); w.runFor(5_000)
        assertTrue(w.session.live.value.connected)
    }

    // ---- failures must not leave the session stuck (stability pass, 26 Dec 2026) --------------

    /** A pass whose bookkeeping fails still ends: left "syncing", the session ran the fast tick and held the phone awake. */
    @Test fun aSyncWhoseBookkeepingFailsStillEnds() {
        val w = World()
        w.prefs.failLedger = true
        w.begin(); w.runFor(3 * 60_000)
        assertFalse("the pass is closed", w.session.live.value.syncing)
        assertFalse("nothing left holding the phone awake", w.session.busy)
        assertTrue("the failure is in the event log", w.store.logs.any { it.startsWith("Error in sync bookkeeping") })
        // and the session carries on: keep-alives go out, and the next pass runs once the disk is fine again
        val sentBefore = w.transport!!.sent.size
        w.runFor(60_000)
        assertTrue(w.transport!!.sent.size > sentBefore)
        w.prefs.failLedger = false
        w.runFor(40 * 60_000)
        assertTrue(w.prefs.historyCompleteUtc > 0)
    }

    /** A repeating failure is written once a minute, not on every tick. */
    @Test fun aRepeatingFailureDoesNotFloodTheEventLog() {
        val w = World()
        w.prefs.failLedger = true
        w.begin(); w.runFor(3 * 60 * 60_000L) // three hours of passes, each failing the same way
        val errors = w.store.logs.count { it.startsWith("Error in sync bookkeeping") }
        assertTrue("one line per failed pass at most, got $errors", errors in 1..12)
    }

    /** A spot reading that can't be saved still finishes on screen, and the ring is free for the next one. */
    @Test fun aSpotCheckThatCannotBeSavedStillFinishes() {
        val w = World()
        w.begin(); w.runFor(60_000)
        w.store.failSpotReadings = true
        w.session.measure(SessionScheduler.Spot.HEART_RATE); w.runFor(2 * 60_000)
        val spot = w.session.live.value.spot
        assertNotNull(spot); assertFalse("not left measuring", spot!!.running)
        assertFalse(w.session.busy)
        assertTrue(w.store.logs.any { it.startsWith("Error in saving the reading") })
        w.store.failSpotReadings = false
        w.session.measure(SessionScheduler.Spot.HEART_RATE); w.runFor(2 * 60_000)
        assertTrue(w.store.readings(ReadingKind.HEART_RATE_SPOT, 0, Long.MAX_VALUE).isNotEmpty())
    }

    private fun passSeconds(w: World, run: () -> Unit): Double {
        val t0 = w.elapsed; run()
        var t = 0L
        while (t < 120_000 && (w.session.live.value.syncing || t < 500)) { w.runFor(100); t += 100 }
        return (w.elapsed - t0) / 1000.0
    }

    /**
     * The target: a sync should take 5 to 10 seconds, not more. Panko firmware's closing block saves the
     * 2 seconds of waiting per day that stock firmware needs: over a week, 14 seconds for the same data.
     */
    @Test fun pankoFirmwareSyncsWithoutTheWaitAfterEachDay() {
        fun weekAndToday(firmware: Int): Pair<Double, Double> {
            val w = World()
            w.prefs.heartRateProfile = HeartRateProfile.SAVER
            w.sim.firmwareVersion = firmware
            w.begin(); w.runFor(5 * 60_000)
            val week = passSeconds(w) { w.session.syncNow(6) }
            val today = passSeconds(w) { w.session.syncNow(1) }
            assertTrue(stepsOn(w, LocalDate.of(2026, 10, 27)) > 0)
            return week to today
        }
        val (stockWeek, stockToday) = weekAndToday(116)
        val (pankoWeek, pankoToday) = weekAndToday(223)
        assertTrue("week: stock $stockWeek s, Panko $pankoWeek s", stockWeek - pankoWeek >= 12.0)
        assertTrue("today: stock $stockToday s, Panko $pankoToday s", stockToday - pankoToday >= 1.5)
        assertTrue("the whole week in $pankoWeek s", pankoWeek < 15.0)
    }

    /** Opening the app fetches what's new, but not again and again. */
    @Test fun openingTheAppSyncsUnlessAPassJustRan() {
        val w = World()
        w.begin(); w.runFor(3 * 60_000)
        val afterConnect = w.store.syncs().size
        w.session.syncOnOpen(); w.runFor(30_000)
        assertEquals("a pass ran three minutes ago: nothing new is asked", afterConnect, w.store.syncs().size)
        w.runFor(10 * 60_000)
        w.session.syncOnOpen(); w.runFor(60_000)
        assertEquals("thirteen minutes on, opening the app starts a pass", afterConnect + 1, w.store.syncs().size)
        w.session.syncOnOpen(); w.session.syncOnOpen(); w.runFor(60_000)
        assertEquals(afterConnect + 1, w.store.syncs().size)
    }

    /** "Synced just now" beside a 20-minute-old heart reading: passes a few minutes apart skipped today's heart rate. */
    @Test fun passesMinutesApartStillFetchTodaysHeartRate() {
        val w = World()
        w.begin(); w.runFor(60_000)
        fun hrAsks() = w.transport!!.sent.count { it.isNotEmpty() && it[0] == 0x16.toByte() }
        val first = hrAsks()
        assertTrue("the connect pass asked for heart rate", first > 0)
        w.runFor(5 * 60_000)
        w.session.syncOnOpen(); w.runFor(30_000)
        val second = hrAsks()
        assertTrue("opening the app six minutes on asks for today's heart rate again", second > first)
        w.runFor(3 * 60_000); w.transport!!.dropLink(); w.transport!!.inRange = true; w.session.reconnectNow(); w.runFor(60_000) // the link drops and comes back: the reconnect pass asks too
        assertTrue("a reconnect pass minutes later asks again", hrAsks() > second)
    }

    /** A pass over past days holds a fast link and gives it back; a pass for today alone leaves the link as it is. */
    @Test fun onlyAPassOverPastDaysAsksForAFastLink() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000) // the first pass fetches the whole week
        assertEquals(listOf(true, false), w.transport!!.fastAsks)
        assertFalse(w.session.live.value.syncing)
        w.session.syncNow(); w.runFor(60_000)
        assertEquals("every past day is in: today alone, no fast link", listOf(true, false), w.transport!!.fastAsks)
        w.session.syncNow(6); w.runFor(5 * 60_000)
        assertEquals(listOf(true, false, true, false), w.transport!!.fastAsks)
    }

    @Test fun aSpotCheckAskedForDuringASyncRunsAfterIt() {
        val w = World()
        w.begin(); w.runFor(2_500)
        w.session.measure(SessionScheduler.Spot.HEART_RATE)
        assertEquals("Starts when the sync finishes…", w.session.live.value.spot?.message)
        w.runFor(3 * 60_000)
        val spot = w.session.live.value.spot
        assertNotNull(spot); assertFalse(spot!!.running)
        assertTrue("a reading arrived: ${spot.message}", spot.value != null)
        assertTrue(w.store.readings(ReadingKind.HEART_RATE_SPOT, 0, Long.MAX_VALUE).isNotEmpty())
    }

    /** Deadlines run on elapsed time: the phone's clock going back an hour must not freeze a spot check. */
    @Test fun aClockJumpDoesNotStrandASpotCheck() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        w.transport!!.mute = true // the check can only end by its deadline
        w.session.measure(SessionScheduler.Spot.HEART_RATE)
        w.wallOffsetS = -3600
        w.runFor(60_000)
        assertFalse("the 45 s deadline passed in elapsed time", w.session.live.value.spot!!.running)
    }

    /**
     * Flying Sydney → Perth with the app running: the ring's history is stamped in Sydney time. Read on the new
     * clock it would land three hours late (duplicated steps and heart rate); instead it is read on the old clock
     * first, then the ring moves to Perth time, and nothing from before the move is stored twice.
     */
    @Test fun travellingDoesNotDuplicateOrShiftHistory() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        fun keys(kind: MinuteKind) = w.store.minutes[kind].orEmpty().keys.toSortedSet()
        fun before(kind: MinuteKind, t: Long) = w.store.minutes[kind].orEmpty().filterKeys { it < t }.toSortedMap()
        val moved = w.utc()
        val stepsBefore = before(MinuteKind.STEPS, moved - 300); val hrBefore = before(MinuteKind.HEART_RATE, moved - 300)
        w.phoneZone = ZoneId.of("Australia/Perth")
        w.runFor(10 * 60_000) // the minute check notices, a pass on the old clock, then the move
        w.runFor(35 * 60_000) // and the next periodic sync re-reads today on the new clock
        assertTrue(w.store.logs.any { it.startsWith("Phone clock moved") })
        assertTrue(w.store.logs.contains("Ring moved to Australia/Perth"))
        assertEquals("Australia/Perth", w.prefs.ringZoneId)
        // same minutes, same values: nothing re-read three hours off
        assertEquals("steps from before the move unchanged", stepsBefore, before(MinuteKind.STEPS, moved - 300))
        assertEquals("heart rate from before the move unchanged", hrBefore, before(MinuteKind.HEART_RATE, moved - 300))
        assertTrue("nothing stored in the future", keys(MinuteKind.HEART_RATE).last() <= w.utc() + 60)
        assertTrue("readings after the move still arrive", keys(MinuteKind.HEART_RATE).last() > moved)
    }

    /** The phone changed zone while the ring was away: its history is read on its old clock before it's moved. */
    @Test fun aZoneChangeWhileAwayIsReadOnTheRingsOldClock() {
        val w = World()
        w.prefs.ringZoneId = "Australia/Perth" // the ring was last set in Perth; the phone is now in Sydney
        w.prefs.ringOffsetS = 8 * 3600
        w.sim.onWrite(panko.core.Commands.timeSync(w.utc(), 8 * 3600)) // so it has been stamping in Perth time
        w.prefs.historyCompleteUtc = w.utc() - 3600
        w.begin(); w.runFor(5 * 60_000)
        assertTrue(w.store.logs.any { it.startsWith("Time zone changed (Australia/Perth → Australia/Sydney)") })
        assertEquals("Australia/Sydney", w.prefs.ringZoneId)
        assertTrue(w.store.logs.contains("Ring moved to Australia/Sydney"))
        assertTrue(w.prefs.ringZoneChangedUtc > 0)
        assertEquals("every stored minute at its real time", emptyMap<Long, Int>(), w.misplacedHeartRate(0, Long.MAX_VALUE))
    }

    /**
     * Clocks go forward (Sydney, 3 October 2027, 02:00 → 03:00) while the ring is away. Since its clock was last set
     * it stamped everything at +10; read on the zone's rules, the hours after the change would land an hour off.
     */
    @Test fun clocksChangingWhileTheRingIsAwayDoNotShiftItsHistory() {
        val springForward = zone.rules.nextTransition(java.time.Instant.parse("2027-10-01T00:00:00Z")).instant.epochSecond
        val w = World(startUtc = springForward - 2 * 3600)
        w.begin(); w.runFor(5 * 60_000)
        w.transport!!.dropLink(); w.runFor(4 * 3_600_000L) // away across the change
        // past the next periodic syncs too: those re-read today on the new clock
        w.transport!!.inRange = true; w.session.reconnectNow(); w.runFor(70 * 60_000)
        assertTrue(w.store.logs.any { it.startsWith("Clocks changed while the ring was away") })
        assertEquals("every stored minute at its real time", emptyMap<Long, Int>(), w.misplacedHeartRate(springForward - 3 * 3600, w.utc()))
        assertTrue(w.store.minutes[MinuteKind.HEART_RATE].orEmpty().keys.any { it > springForward + 3600 })
    }

    /**
     * The night clocks go back (Sydney, 5 April 2027, 03:00 → 02:00): both passes of the repeated hour keep their own
     * minutes, and a reconnect afterwards doesn't fold the second pass onto the first.
     */
    @Test fun theRepeatedHourKeepsBothPassesAcrossAReconnect() {
        val fallBack = zone.rules.nextTransition(java.time.Instant.parse("2027-04-01T00:00:00Z")).instant.epochSecond // 16:00Z
        val w = World(startUtc = fallBack - 90 * 60)
        w.begin(); w.runFor(5 * 60_000)
        w.runFor(150 * 60_000) // through the change: a pass on the old clock, the re-sync, the repeated hour
        assertTrue(w.store.logs.contains("Ring clock moved for daylight saving"))
        fun hr(from: Long, to: Long) = w.store.minutes[MinuteKind.HEART_RATE].orEmpty().filterKeys { it in from until to }.toSortedMap()
        val firstPass = hr(fallBack - 3600, fallBack); val secondPass = hr(fallBack, fallBack + 3600)
        assertTrue("readings in both passes", firstPass.size > 30 && secondPass.size > 30)
        w.transport!!.dropLink(); w.runFor(1_000)
        w.transport!!.inRange = true; w.session.reconnectNow(); w.runFor(5 * 60_000)
        assertEquals("the first pass is untouched after re-reading the day", firstPass, hr(fallBack - 3600, fallBack))
        assertEquals(secondPass.keys, hr(fallBack, fallBack + 3600).keys)
    }

    /** The phone dozed through the reconnect timers: the while-idle heartbeat gets the ring back. */
    @Test fun theHeartbeatReconnects() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        w.transport!!.dropLink()
        w.runFor(2 * 3_600_000L) // attempts fail while the ring is away; the backoff is long by now
        w.transport!!.inRange = true
        w.session.heartbeat(); w.runFor(1_000)
        assertTrue(w.session.live.value.connected)
    }

    /** A device that isn't a ring isn't retried, by the timers or the heartbeat, until the user chooses again. */
    @Test fun aPermanentFailureIsNotRetried() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        w.transport!!.failPermanently = true
        w.transport!!.dropLink(); w.runFor(1_000)
        val attempts = w.transport!!.connects
        w.runFor(3_600_000L); w.session.heartbeat(); w.runFor(1_000)
        assertEquals(attempts, w.transport!!.connects)
        assertTrue(w.session.live.value.linkDetail.endsWith("Choose the ring again."))
    }

    /** A ring that keeps losing its link and coming straight back is counted, and the count is saved. */
    @Test fun quickDropsAreCounted() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        repeat(panko.core.LinkDrops.MANY) {
            w.transport!!.dropLink(); w.transport!!.inRange = true
            w.runFor(60_000)
            assertTrue(w.session.live.value.connected)
        }
        assertEquals(panko.core.LinkDrops.MANY, w.session.live.value.quickDrops)
        assertEquals(panko.core.LinkDrops.MANY, panko.core.LinkDrops.decode(w.prefs.linkDrops).recent(w.utc()))
    }

    /** Disconnecting from the app and connecting again is not a drop, and choosing another ring starts the count afresh. */
    @Test fun askedForDisconnectsAreNotDrops() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        repeat(3) { w.session.disconnect(); w.runFor(2_000); w.session.reconnectNow(); w.runFor(10_000) }
        assertTrue(w.session.live.value.connected)
        assertEquals(0, w.session.live.value.quickDrops)
        w.transport!!.dropLink(); w.transport!!.inRange = true; w.runFor(60_000)
        assertEquals(1, w.session.live.value.quickDrops)
        w.session.connectTo("02:00:00:00:00:02", "Other"); w.runFor(10_000)
        assertEquals(0, w.session.live.value.quickDrops)
    }

    /** A ring that has worked before and then comes back without its service (a bad discovery over a poor link)
     *  is retried and gets back by itself. */
    @Test fun aKnownRingMissingItsServiceIsRetried() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        w.transport!!.failPermanently = true; w.transport!!.missingService = true
        w.transport!!.dropLink(); w.runFor(1_000)
        assertFalse(w.session.live.value.linkDetail.endsWith("Choose the ring again."))
        w.transport!!.failPermanently = false; w.transport!!.inRange = true
        w.runFor(3_600_000L)
        assertTrue(w.session.live.value.connected)
    }

    /** A device that has never answered as a ring and has no ring service is still given up on. */
    @Test fun anUnknownDeviceMissingTheServiceIsNotRetried() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        w.prefs.provenRing = null
        w.transport!!.failPermanently = true; w.transport!!.missingService = true
        w.transport!!.dropLink(); w.runFor(1_000)
        val attempts = w.transport!!.connects
        w.runFor(3_600_000L); w.session.heartbeat(); w.runFor(1_000)
        assertEquals(attempts, w.transport!!.connects)
        assertTrue(w.session.live.value.linkDetail.endsWith("Choose the ring again."))
    }

    /** The last step push of a walk comes inside the once-a-minute limit: it is still stored. */
    @Test fun theDaysLastStepTotalIsStored() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        w.runFor(30 * 60_000)
        val today = LocalDate.ofInstant(java.time.Instant.ofEpochSecond(w.utc()), zone)
        val pushed = w.session.live.value.todaySteps
        w.runFor(2 * 60_000) // a minute check after the last push
        assertEquals(pushed, w.store.daily[today]?.steps)
    }

    /** The ring has no vibration motor: move reminders go to the phone, and the ring is never sent a buzz. */
    @Test fun moveRemindersGoToThePhoneNeverTheRing() {
        val w = World(startUtc = LocalDate.of(2026, 10, 27).atTime(10, 0).atZone(zone).toEpochSecond())
        w.prefs.nudgesOn = true
        w.begin(); w.runFor(3 * 3_600_000L)
        assertEquals(w.store.logs.count { it.startsWith("Nudge") }, w.nudges)
        assertTrue("no 0x04 buzz sent to the ring", w.transport!!.sent.none { (it[0].toInt() and 0xff) == 0x04 })
    }

    /** A still day, the ring reporting its chip at [celsius] (null: no reading), on its charger or not. */
    private fun nudgesOnAStillDay(celsius: Double?, charging: Boolean = false): Int {
        val w = World(startUtc = LocalDate.of(2026, 10, 27).atTime(9, 0).atZone(zone).toEpochSecond(), deskDay = true)
        w.prefs.nudgesOn = true
        w.sim.firmwareVersion = 124
        w.sim.chipCelsius = celsius
        w.sim.charging = charging
        w.begin(); w.pumpSim(); w.runFor(10 * 3_600_000L)
        return w.nudges
    }

    /** Worn, a still working day brings move reminders: the baseline the next tests compare against. */
    @Test fun aStillDayOnTheFingerBringsMoveReminders() {
        assertTrue(nudgesOnAStillDay(34.0) > 0)
    }

    /** Off the finger, the ring lies still but you aren't sitting: no move reminders. */
    @Test fun noMoveRemindersWhileTheRingIsOffTheFinger() {
        assertEquals(0, nudgesOnAStillDay(22.0))
    }

    @Test fun noMoveRemindersWhileTheRingIsOnItsCharger() {
        assertEquals(0, nudgesOnAStillDay(34.0, charging = true))
    }

    @Test fun keepAlivesAndPeriodicSyncKeepGoingAfterTheClockGoesBack() {
        val w = World()
        w.begin(); w.runFor(5 * 60_000)
        val syncs = w.store.syncs().size
        w.wallOffsetS = -2 * 3600
        w.runFor(61 * 60_000)
        assertTrue("periodic syncs still run", w.store.syncs().size >= syncs + 2)
        assertTrue(w.session.live.value.connected)
    }
}
