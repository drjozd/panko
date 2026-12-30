package panko.app.ring

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import panko.app.data.DailyTotals
import panko.app.data.Db
import panko.app.data.MinuteKind
import panko.app.data.ReadingKind
import panko.core.BatteryGuard
import panko.core.BatteryModel
import panko.core.BatterySample
import panko.core.Bytes
import panko.core.Commands
import panko.core.Decoder
import panko.core.HeartFilter
import panko.core.HeartRateProfile
import panko.core.HistoryPager
import panko.core.InactivityTracker
import panko.core.ReconnectPolicy
import panko.core.RingActions
import panko.core.RingClock
import panko.core.RingEvent
import panko.core.SessionScheduler
import panko.core.ChargeTracker
import panko.core.SyncLedger
import panko.core.SyncPlanner
import panko.core.Vec3
import panko.core.Workout
import panko.core.BeliefHeart
import panko.core.WorkoutHeart
import panko.core.inWindow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The settings a session reads and the bookkeeping it keeps. [panko.app.data.Prefs] in the app, a plain object in tests. */
interface SessionPrefs {
    var ringAddress: String?
    var ringName: String?
    /** Address of the chosen ring once it has connected and answered as a ring; null until then. */
    var provenRing: String?
    /** [panko.core.LinkDrops.encode]: when the chosen ring lately dropped its link and came straight back. */
    var linkDrops: String?
    var keepConnected: Boolean
    val demoRing: Boolean
    val ageOrDefault: Int
    val male: Boolean
    val heightOrDefault: Int
    val weightOrDefault: Int
    val stepGoal: Int
    val autoHrEnabled: Boolean
    var heartRateProfile: HeartRateProfile
    val batteryGuard: Boolean
    /** Continuous reading: outside the night hours the heart rate is streamed all the time instead of read once in a while. */
    val continuousHeart: Boolean get() = false
    /** Trial: while the hand moves during one of the ring's own periodic readings, the phone works a heart rate out of its raw signal. */
    val movingReadings: Boolean get() = false
    val nightStartMin: Int
    val nightEndMin: Int
    val nudgesOn: Boolean
    val shortVideo: Boolean
    var historyCompleteUtc: Long
    /** [ChargeTracker.encode]: on the charger, charged in the case, or neither. */
    var chargeState: String?
    /** Which past days have been fetched since they ended ([SyncLedger.encode]). */
    var syncLedger: String?
    /** When a pass last finished (the ring was in reach). */
    var lastSyncUtc: Long
    /** When today's step and sleep history last arrived ("synced"). */
    var lastHistoryUtc: Long
    var lastSentHrInterval: Int
    var lowBatteryWarned: Boolean
    /** The zone the ring's clock was set in (its history is stamped in that zone's local time). */
    var ringZoneId: String?
    /** When Panko last moved the ring's clock (travel or daylight saving); history from before then was already fetched on the old clock. */
    var ringZoneChangedUtc: Long
    /** When the ring's clock was last set (decides which pass of a repeated hour its records mean). */
    var ringClockSetUtc: Long
    /** The UTC offset the ring's clock was last set to (Int.MIN_VALUE if never). */
    var ringOffsetS: Int
    /** The next rest block to ask the ring for (Panko firmware 1.209+). */
    var restNextSeq: Long
}

/** Where a session writes what the ring sends (and reads battery history back). [Db] in the app, in memory in tests. */
interface SessionStore : panko.app.data.HealthStore {
    fun log(msg: String)
    fun raw(dir: String, hex: String, tMs: Long)
    fun putMinutes(kind: MinuteKind, values: List<Pair<Long, Int>>)
    fun putReading(kind: ReadingKind, tUtc: Long, v1: Int, v2: Int? = null, v3: Int? = null, note: String? = null)
    fun putDaily(day: LocalDate, tUtc: Long, totals: DailyTotals)
    fun putWorkout(w: panko.core.Workout.Record) {}
    fun prune(keepDays: Int)
}

/**
 * Two clocks, never mixed: [elapsedMs] (monotonic, for every interval, deadline and timeout) and [utc] (wall time, only
 * for timestamps). A phone whose clock jumps back an hour must not leave a spot check "measuring" for an hour.
 */
interface SessionClock {
    fun elapsedMs(): Long
    fun utc(): Long
    val zone: ZoneId
}

/** What a session needs from Android: run code later on the ring thread, notifications, the widget, the phone's alarm. */
interface SessionHost {
    fun schedule(delayMs: Long, block: () -> Unit)
    /** The status line changed (connection, battery, syncing). */
    fun statusChanged() {}
    fun alert(title: String, text: String) {}
    /** Time to move: the ring has no vibration motor, so the phone does the nudging. */
    fun nudge() {}
    fun historyUpdated() {}
    fun findPhone() {}
    fun packet(p: Db.Packet) {}
    /** The raw pulse of the manual heart-rate reading in progress, newest last (empty when there is none). */
    fun pulse(samples: IntArray) {}
    /** Work just started that needs the fast tick (a sync or a spot check), and the phone kept awake for it. */
    fun wantFastTick() {}
}

/** The accelerometer side ([SensorController]); a session forwards it events and lifecycle. */
interface SensorHooks {
    fun onSensor(ev: RingEvent.Sensor, t: Long) {}
    fun onClench(t: Long) {}
    fun onDisconnected() {}
    fun stop() {}
    fun update() {}
    /** Ask the ring for raw pulse frames alongside whatever stream is on (firmware V124+); applied by [update]. */
    var pulse: Boolean get() = false; set(_) {}
    /** Raw pulse frames alone, for the live line beside a manual heart-rate reading: no accelerometer stream with them. */
    var pulseLine: Boolean get() = false; set(_) {}
    /** Raw pulse frames alone, left on between readings so the ring's own periodic readings can be heard ([RingSession.listenTick]). */
    var pulseListen: Boolean get() = false; set(_) {}
    fun everyMinute() {}
    /** Knock reports on; the first command on every connect. */
    fun knockReportsOn() {}

    object None : SensorHooks
}

/**
 * Everything the app does with a connected ring, without Android: the connect sequence, history sync, spot checks,
 * the heart-rate schedule and battery guard, move reminders, and writing what arrives. [RingService] hosts it on its
 * ring thread; tests drive it with the simulated ring and a virtual clock. Not thread-safe: call it from one thread.
 */
class RingSession(
    transport: (RingTransport.Listener) -> RingTransport,
    private val prefs: SessionPrefs,
    private val store: SessionStore,
    private val clock: SessionClock,
    private val host: SessionHost,
    val live: MutableStateFlow<LiveRing> = MutableStateFlow(LiveRing()),
) : RingTransport.Listener {
    companion object {
        const val FAST_TICK_MS = 250L
        const val IDLE_TICK_MS = 5_000L
        const val KEEPALIVE_MS = 15_000L
        /** How often the chip temperature is read while the ring is worn. */
        const val TEMPERATURE_EVERY_MS = 5 * 60_000L
        /** A chip temperature older than this says nothing about whether the ring is on a finger now. */
        const val NUDGE_TEMP_FRESH_S = 20 * 60L
        const val SYNC_EVERY_MS = 30 * 60_000L
        /** Firmware numbers from here on are Panko's own (stock ones are V1xx). */
        const val PANKO_FIRMWARE_FROM = 200
        /** A pass skips today's heart rate only if another pass streamed it this recently. */
        const val TODAY_HR_FRESH_MS = 2 * 60_000L
        /** Opening the app starts a pass unless one started this recently. */
        const val OPEN_SYNC_MIN_GAP_MS = 5 * 60_000L
        /** Silent passes in a row before Today says history is missing. */
        const val SILENT_PASSES_TO_WARN = 5
        /** Passes this soon after midnight don't mark days done. */
        val MIDNIGHT_GRACE: java.time.LocalTime = java.time.LocalTime.of(0, 3)
        /** How soon a pass that missed today's history is tried again. */
        const val RETRY_PASS_MS = 5 * 60_000L
        /** A reading that ends sooner than this during a pulse recording ends the recording. */
        const val MIN_PULSE_SEGMENT_MS = 5_000L
        const val ORDINARY_SPOT_MS = 23_000L
        /** A live reading on hold for a finger (firmware 1.215+): re-posted this often, given up after this long. */
        const val HOLD_REPOST_MS = 10_000L
        const val HOLD_MAX_MS = 60_000L
        /** How often a pulse recording re-posts the heart-rate request, well inside the firmware's 22 s. */
        const val PULSE_KEEP_MS = 15_000L
        /** A workout left running ends itself after this long: the ring's light is on throughout. */
        const val WORKOUT_MAX_MS = 3 * 3_600_000L
        const val DAY_MAX_MS = 24 * 3_600_000L
        const val BELIEF_LOG_MS = 10_000L
        /** Continuous reading is saved, and the stream stopped for a history sync, this often. */
        const val CONTINUOUS_CHUNK_MS = 30 * 60_000L
        const val CONTINUOUS_RETRY_MS = 30_000L
        /** A periodic reading being listened to is over once its frames have stopped this long. */
        const val LISTEN_END_MS = 3_000L
        /** Shorter than this and the method has not had the signal long enough to be believed. */
        const val LISTEN_MIN_MS = 15_000L
        /** Spread of the acceleration's size over the reading from which the hand counts as moving (g). */
        const val LISTEN_MOVING_G = 0.03
        const val WORKOUT_RETRY_MS = 5_000L
        const val LOW_BATTERY = 15
        const val BATTERY_LOG_EVERY_S = 15 * 60L
        const val CONNECT_SETTLE_MS = 1_500L
        /** The first Panko firmware that takes rest windows and keeps their results (commands B5, B6). */
        const val REST_BLOCKS_FROM = 209
        /** A rest-block fetch that hears nothing for this long is over; the next pass picks it up where it stopped. */
        const val REST_FETCH_QUIET_MS = 8_000L
        /** Rest blocks older than this, or dated ahead of the phone, were written before the ring's clock was set. */
        const val REST_BLOCK_MAX_AGE_S = 30 * 86_400L
        /** The same error is written to the event log at most this often. */
        const val ERROR_REPEAT_MS = 60_000L
    }

    val link: RingTransport = transport(this)
    var sensors: SensorHooks = SensorHooks.None

    private val zone get() = clock.zone
    private var ringClock = RingClock(zone, prefs.ringClockSetUtc)
    private var sentOffset = Int.MIN_VALUE
    private var lastTotalsDay = ""
    private var pendingTotals: Triple<LocalDate, Long, DailyTotals>? = null
    private var storedTotals: Pair<LocalDate, DailyTotals>? = null
    private var lastStoredTotalsUtc = 0L

    private fun flushTotals() {
        val (day, utc, totals) = pendingTotals ?: return
        if (storedTotals != day to totals) { store.putDaily(day, utc, totals); storedTotals = day to totals }
        lastStoredTotalsUtc = nowUtc(); pendingTotals = null
    }
    private val lastActivityLogMin = HashMap<Int, Long>()
    private val scheduler = SessionScheduler()
    private val pager = HistoryPager()
    private var passStartUtc = 0L
    private var passZone: ZoneId = ZoneId.systemDefault()
    private var silentPasses = 0
    /** A pass waiting for a spot measurement to finish. */
    private var queuedPlan: List<HistoryPager.DayPlan>? = null
    private var lastTodayHrMs = Long.MIN_VALUE / 2
    private var lastTx = 0L
    private var lastSyncStart = 0L
    private val reconnect = ReconnectPolicy()
    private var lastBatteryLog = 0L
    private var lastLoggedBattery = -1
    private var spotBest: Int? = null
    private val inactivity = InactivityTracker()
    private var lastMinuteCheck = 0L
    private var lastHourCheck = 0L
    private var lastTemperatureAt = -TEMPERATURE_EVERY_MS
    private var lastStatus = ""

    fun publish(f: (LiveRing) -> LiveRing) = live.update(f)

    private fun now() = clock.elapsedMs()
    private fun nowUtc() = clock.utc()
    private fun floorMin(t: Long) = t - Math.floorMod(t, 60L)

    // ---- requests (from the service, on the ring thread) -----------------------------------------

    /**
     * Runs [wipe] (the database) on the ring thread, between packets: a sync in flight is dropped, so it can't put
     * back history or the "history complete" marker the wipe just removed.
     */
    fun forgetHistory(wipe: () -> Unit) {
        endLine()
        endPulseRecording("interrupted")
        // a spot check in progress is stopped and shown as interrupted, not left "measuring"
        scheduler.spot?.let { kind ->
            tx(if (kind == SessionScheduler.Spot.HEART_RATE) Commands.heartRateStop() else Commands.spo2Stop())
            publish { it.copy(spot = LiveRing.Spot(kind, false, null, "Interrupted")) }
        }
        pager.cancel(); scheduler.reset(); deferred.clear(); queuedPlan = null; silentPasses = 0
        wipe()
        prefs.historyCompleteUtc = 0
        prefs.syncLedger = null
        prefs.restNextSeq = 0
        restFetchAtMs = 0
        if (fastLink) { fastLink = false; link.fastLink(false) }
        publish { it.copy(syncing = false, dataVersion = it.dataVersion + 1) }
    }

    fun start() {
        publish { it.copy(serviceError = null, lastSyncUtc = prefs.lastSyncUtc, lastHistoryUtc = prefs.lastHistoryUtc, docked = charge.state == ChargeTracker.State.DOCKED, quickDrops = drops.recent(nowUtc())) }
        connectIfWanted()
    }

    fun connectTo(address: String, name: String?) {
        if (address != prefs.ringAddress) { prefs.provenRing = null; forgetDrops() }
        prefs.ringAddress = address; prefs.ringName = name; prefs.keepConnected = true
        reconnect.reset(); cancelReconnect()
        store.log("Connecting to ${name ?: address}")
        open(address, false)
    }

    fun disconnect() { prefs.keepConnected = false; cancelReconnect(); sensors.stop(); link.close() }

    fun reconnectNow() { prefs.keepConnected = true; connectIfWanted(force = true) }

    fun forget() { prefs.keepConnected = false; cancelReconnect(); link.close(); prefs.ringAddress = null; prefs.ringName = null; prefs.provenRing = null; forgetDrops() }

    /**
     * A pass you asked for. The Sync buttons ([days] up to 1) fetch what's new: today, plus any past day not yet
     * complete. More [days] asks for every one of them in full, whatever is already stored: on a worn ring with a
     * week of readings that takes most of a minute, so no button does it any more.
     */
    fun syncNow(days: Int = 1) = startSync(
        if (days <= 1) plannedDays(todayHr = true) else SyncPlanner.planAll((0..days.coerceIn(0, SyncPlanner.MAX_OFFSET)).toList()), manual = true)

    /**
     * The app was just opened: fetch what's new now instead of waiting for the half-hourly pass, so the screens don't
     * show data up to half an hour old. Nothing happens if a pass started in the last [OPEN_SYNC_MIN_GAP_MS] (opening
     * the app again and again must not keep the ring busy), or if the ring is away, busy or on its charger.
     */
    fun syncOnOpen() {
        if (link.state != RingTransport.State.READY || settling || scheduler.syncing || scheduler.spot != null || live.value.onCharger) return
        if (now() - lastSyncStart < OPEN_SYNC_MIN_GAP_MS) return
        store.log("App opened: fetching what's new")
        startSync(plannedDays(todayHr = true))
    }

    fun send(p: ByteArray) = tx(p)

    fun measure(kind: SessionScheduler.Spot) = startSpot(kind)

    private var pulseRecording = false
    private var pulseFrames = 0
    private var pulsePackets = 0
    private var pulseFirstMs = 0L
    private var pulseLastMs = 0L
    /** Batches whose countdown skipped a packet (the ring's send queue dropped one). */
    private var pulseGaps = 0
    private var pulseExpectLeft = 0

    private var pulseUntilMs = 0L
    private var spotStartMs = 0L
    private var pulseKeepMs = 0L
    private var pulseSegmentStart = 0L
    private var pulseSegments = 0

    /**
     * Records the raw pulse for [minutes] (firmware V124+): heart-rate readings back to back with the raw stream and the
     * accelerometer on. Every A1 and 50 00 packet goes to the packet log with its arrival time in milliseconds; the
     * event log gets a summary. Calling it again while it runs stops it. For studying the signal, not a feature yet.
     */
    fun recordPulse(minutes: Int = 5) {
        if (workout != null) { store.log("Pulse recording not started: a workout is running"); return }
        if (pulseRecording) { pulseUntilMs = 0; finishSpot(); return }
        startRecording(minutes.coerceIn(1, 30) * 60_000L, "Pulse recording")?.let { store.log("Pulse recording not started: $it") }
    }

    /** Starts the raw pulse and accelerometer streams with a live reading for [forMs]. Returns why not, or null once started. */
    private fun startRecording(forMs: Long, what: String): String? {
        val version = firmwareNumber()
        val why = when {
            link.state != RingTransport.State.READY -> "the ring isn't connected"
            version < 124 -> "it needs firmware V124 (this ring has V$version)"
            live.value.onCharger -> "the ring is on its charger"
            scheduler.spot != null || scheduler.syncing -> "the ring is busy; try again in a moment"
            else -> null
        }
        if (why != null) return why
        pulseRecording = true; pulseFrames = 0; pulsePackets = 0; pulseFirstMs = 0; pulseLastMs = 0; pulseGaps = 0; pulseExpectLeft = 0
        pulseUntilMs = now() + forMs; pulseSegments = 1; pulseSegmentStart = now(); pulseKeepMs = now()
        wallAnchorMs = clock.utc() * 1000 - clock.elapsedMs() // in step with the phone's clock as it is now
        sensors.pulse = true; sensors.update()
        // The ring's own per-minute reading restarts the sensor twice a minute (seen 24 Nov: a bogus sample and half a
        // second lost each time). Off for the recording; finishSpot puts the schedule back.
        tx(Commands.autoHeartRate(0, 0, 23, 59, false, 30)); prefs.lastSentHrInterval = 0
        store.log("$what started (${forMs / 60_000} min) t=${wallMs()}")
        startSpot(SessionScheduler.Spot.HEART_RATE)
        publish { it.copy(spot = it.spot?.copy(message = pulseLeftMessage())) }
        return null
    }

    // ---- workout ---------------------------------------------------------------------------------------

    private class WorkoutRun(val kind: Workout.Kind, val startUtc: Long, val startMs: Long, val untilMs: Long, val stepsAtStart: Int?) {
        val heart = WorkoutHeart()
        /** The learned method, run beside [heart] while it is being proven: shown and logged, not yet what is saved. */
        // null if its model could not be read: the workout must not fail over a method still on trial
        val belief: BeliefHeart? = runCatching { BeliefHeart() }.getOrNull()
        var beliefNow: BeliefHeart.Estimate? = null
        var beliefLogMs = 0L
        val points = ArrayList<Workout.Point>()
        var stopping = false
        var retryMs = 0L
        var ringBpm = 0
        var lastPointS = -Workout.POINT_EVERY_S
    }
    private var workout: WorkoutRun? = null

    /**
     * Starts a workout: the raw pulse and the accelerometer stream on for as long as it runs (the pulse recorder's
     * machinery, so every packet is in the packet log for study), and [WorkoutHeart] working the heart rate out of
     * them on the phone once a second. A dropped link does not end it: recording picks up when the ring is back.
     * It ends with [stopWorkout], after [WORKOUT_MAX_MS], or on the charger.
     */
    fun startWorkout(kind: Workout.Kind) {
        // a whole-day recording runs up to a day and waits out a charge rather than ending on it
        val maxMs = if (kind == Workout.Kind.DAY) DAY_MAX_MS else WORKOUT_MAX_MS
        val quiet = kind == Workout.Kind.CONTINUOUS // starts itself: a refusal is tried again, not shown
        workout?.let { cur ->
            if (cur.kind != Workout.Kind.CONTINUOUS || quiet) return
            // a workout started by hand takes over from continuous reading: that is saved, and the stream runs on
            endWorkout("a workout was started")
            if (pulseRecording) {
                val w = WorkoutRun(kind, nowUtc(), now(), now() + maxMs, live.value.todaySteps)
                pulseUntilMs = w.untilMs; workout = w
                store.log("Workout (${kind.label}) started over continuous reading t=${wallMs()}")
                publishWorkout(w, null)
                return
            }
        }
        if (pulseRecording) { if (!quiet) publishWorkoutRefusal(kind, "a pulse recording is running"); return }
        val why = startRecording(maxMs, "Workout (${kind.label})")
        if (why != null) { if (!quiet) { store.log("Workout not started: $why"); publishWorkoutRefusal(kind, why) }; return }
        val w = WorkoutRun(kind, nowUtc(), now(), now() + maxMs, live.value.todaySteps)
        workout = w
        publishWorkout(w, null)
    }

    private fun publishWorkoutRefusal(kind: Workout.Kind, why: String) =
        publish { it.copy(workout = LiveRing.Workout(kind, 0, running = false, recording = false, message = "Not started: $why.")) }

    fun stopWorkout() {
        val w = workout ?: return
        w.stopping = true
        if (pulseRecording) { pulseUntilMs = 0; finishSpot() } else endWorkout("stopped")
    }

    private fun publishWorkout(w: WorkoutRun, e: WorkoutHeart.Estimate?) = publish {
        it.copy(workout = LiveRing.Workout(w.kind, w.startUtc, running = true, recording = pulseRecording, bpm = e?.bpm, held = e?.held == true,
            moving = e?.moving == true, quality = e?.quality ?: 0f, ringBpm = w.ringBpm,
            newBpm = w.beliefNow?.bpm, newSure = w.beliefNow?.sure == true, sun = w.beliefNow?.sun == true,
            message = if (!pulseRecording) "Waiting for the ring…" else if (e?.bpm == null) "Looking for your pulse…" else ""))
    }

    private fun onWorkoutSample(w: WorkoutRun, light: Int, sample: Int) {
        w.belief?.frame(sample, light, now())?.let { b ->
            w.beliefNow = b
            // continuous reading keeps what the learned method is sure of: the older tracker is sure too rarely to fill a day
            if (w.kind == Workout.Kind.CONTINUOUS) b.bpm?.takeIf { b.sure }?.let { v ->
                val s = ((now() - w.startMs) / 1000).toInt()
                if (s - w.lastPointS >= Workout.POINT_EVERY_S) { w.lastPointS = s; w.points += Workout.Point(s, v, false) }
            }
            if (now() - w.beliefLogMs >= (if (w.kind == Workout.Kind.CONTINUOUS) 6 * BELIEF_LOG_MS else BELIEF_LOG_MS)) {
                w.beliefLogMs = now()
                store.log("New method: ${b.bpm ?: "-"} confidence ${"%.2f".format(java.util.Locale.ROOT, b.confidence)}${if (b.sun) " sun" else ""}; current: ${live.value.workout?.bpm ?: "-"}${if (live.value.workout?.held == true) " held" else ""}")
            }
        }
        val e = w.heart.pulse(sample, now()) ?: return
        val s = ((now() - w.startMs) / 1000).toInt()
        val bpm = e.bpm
        if (bpm != null && !(w.kind == Workout.Kind.CONTINUOUS && w.belief != null) && s - w.lastPointS >= Workout.POINT_EVERY_S) { w.lastPointS = s; w.points += Workout.Point(s, bpm, e.held) }
        publishWorkout(w, e)
    }

    /** The recording under a workout ended ([why]). The workout itself ends if it was asked to, ran out, or the ring is charging. */
    private fun onWorkoutRecordingEnded(why: String) {
        val w = workout ?: return
        if (w.stopping || now() >= w.untilMs || (live.value.onCharger && w.kind != Workout.Kind.DAY)) endWorkout(if (w.stopping) "stopped" else if (live.value.onCharger) "ring on its charger" else "time limit")
        else { w.heart.reset(); w.belief?.reset(); w.beliefNow = null; w.retryMs = now(); store.log("Workout: recording $why; it picks up when the ring is ready"); publishWorkout(w, null) }
    }

    private fun endWorkout(why: String) {
        val w = workout ?: return
        workout = null
        val steps = live.value.todaySteps?.let { end -> w.stepsAtStart?.let { (end - it).coerceAtLeast(0) } } ?: 0
        val rec = Workout.Record(kind = w.kind, startUtc = w.startUtc, endUtc = nowUtc(), points = w.points.toList(), steps = steps)
        val sum = rec.summary
        // under a minute with nothing measured is a mis-tap, not a workout
        // (and a piece of continuous reading with nothing in it is not worth a row)
        if (if (w.kind == Workout.Kind.CONTINUOUS) sum.avg != null else rec.seconds >= 60 || sum.avg != null) guarded("saving the workout") { store.putWorkout(rec) }
        store.log("Workout (${w.kind.label}) ended, $why: ${rec.seconds / 60} min, ${w.points.size} values, average ${sum.avg ?: "none"}, highest ${sum.max ?: "none"}")
        publish { it.copy(workout = if (w.kind == Workout.Kind.CONTINUOUS) null else LiveRing.Workout(w.kind, w.startUtc, running = false, recording = false, bpm = sum.avg, message = "Saved.")) }
        host.historyUpdated()
    }

    /** A workout whose recording stopped (a dropped link, a reading the ring ended) starts it again once the ring is free. Runs on every tick. */
    private fun workoutTick(t: Long) {
        val w = workout ?: return
        if (pulseRecording) return
        if (t >= w.untilMs) { endWorkout("time limit"); return }
        if (link.state != RingTransport.State.READY || settling || scheduler.syncing || scheduler.spot != null || t - w.retryMs < WORKOUT_RETRY_MS) return
        w.retryMs = t
        if (live.value.onCharger) { if (w.kind != Workout.Kind.DAY) endWorkout("ring on its charger"); return }
        if (startRecording(w.untilMs - t, "Workout recording") == null) publishWorkout(w, null)
    }

    // ---- the ring's own periodic readings, heard on the phone ------------------------------------------

    private class Listen {
        val belief = BeliefHeart()
        var active = false
        var startMs = 0L
        var lastMs = 0L
        var est: BeliefHeart.Estimate? = null
        var n = 0; var sum = 0.0; var sumSq = 0.0
        /** Spread of the acceleration's size, in g: how much the hand moved. */
        fun movement(): Double = if (n < 2) 0.0 else Math.sqrt((sumSq / n - (sum / n) * (sum / n)).coerceAtLeast(0.0))
    }
    private var listen: Listen? = null
    private var listenFailed = false

    /**
     * Raw frames with no reading of the phone's own running: the ring is taking one of its periodic readings (the pulse
     * bit is left on for this, [SensorHooks.pulseListen]). The learned method follows it from a cold start, with the
     * accelerometer switched on beside it for as long as it lasts.
     */
    private fun onListenFrames(ev: RingEvent.PulseFrames, t: Long) {
        if (listenFailed) return
        val l = listen ?: runCatching { Listen() }.getOrNull()?.also { listen = it } ?: run { listenFailed = true; return }
        if (!l.active) {
            l.active = true; l.startMs = t; l.est = null; l.n = 0; l.sum = 0.0; l.sumSq = 0.0
            l.belief.reset()
            sensors.pulse = true; sensors.update()
        }
        l.lastMs = t
        ev.frames.forEach { f -> l.belief.frame(f.second, f.first, t)?.let { l.est = it } }
    }

    /**
     * Ends a reading that was listened to. The ring's own figure stands when the hand was still. When it moved, and the
     * learned method is sure and no light reached the sensor, its value is kept as a reading of its own kind. Every one
     * leaves a line in the event log, for comparing with a watch.
     */
    private fun listenTick(t: Long) {
        if (sensors.pulseListen != prefs.movingReadings) { sensors.pulseListen = prefs.movingReadings; sensors.update() }
        val l = listen?.takeIf { it.active } ?: return
        val takenOver = pulseRecording || scheduler.spot != null
        if (!takenOver && t - l.lastMs < LISTEN_END_MS && link.state == RingTransport.State.READY) return
        l.active = false
        if (!pulseRecording) { sensors.pulse = false; sensors.update() }
        if (takenOver) return
        val e = l.est
        val ms = l.lastMs - l.startMs
        if (ms < 5_000) return // the tail of a reading that just ended, not a reading
        val moving = l.n >= 100 && l.movement() >= LISTEN_MOVING_G
        val keep = ms >= LISTEN_MIN_MS && moving && e != null && e.sure && !e.sun
        store.log("Periodic reading heard: ${ms / 1000} s, movement ${"%.2f".format(java.util.Locale.ROOT, l.movement())} g, new method ${e?.bpm ?: "-"}" +
            " confidence ${"%.2f".format(java.util.Locale.ROOT, e?.confidence ?: 0f)}${if (e?.sun == true) " sun" else ""}; " +
            (if (keep) "kept as a moving reading" else if (!moving) "hand still, the ring's own stands" else "not kept") + " t=${clock.utc() * 1000}")
        if (keep) guarded("saving the reading") { store.putReading(ReadingKind.HEART_RATE_MOVING, nowUtc(), e!!.bpm!!) }
    }

    private var continuousTryMs = 0L

    /**
     * Continuous reading ([SessionPrefs.continuousHeart]): outside the night hours, off the charger and above a low
     * battery, the stream is kept on as a workout of its own kind. Only the heart rate is kept, not the raw packets.
     * Every [CONTINUOUS_CHUNK_MS] it is saved and stopped, which lets a waiting history sync through, and starts again.
     */
    private fun continuousTick(t: Long) {
        val w = workout
        val want = prefs.continuousHeart && !inNight() && (live.value.battery ?: 100) > LOW_BATTERY
        if (w == null) {
            if (!want || pulseRecording || t - continuousTryMs < CONTINUOUS_RETRY_MS) return
            if (link.state != RingTransport.State.READY || settling || scheduler.syncing || scheduler.spot != null || live.value.onCharger) return
            continuousTryMs = t
            startWorkout(Workout.Kind.CONTINUOUS)
        } else if (w.kind == Workout.Kind.CONTINUOUS && !w.stopping && (!want || t - w.startMs >= CONTINUOUS_CHUNK_MS)) {
            continuousTryMs = t
            stopWorkout()
        }
    }

    /** "This is what I am doing from now": a line in the event log, for labelling a whole-day recording afterwards. */
    fun markActivity(label: String) = store.log("Activity mark: ${label.take(40)} t=${clock.utc() * 1000}")

    /** "I felt something now": a line in the event log on the packet log's clock. */
    fun markPulse() {
        if (!pulseRecording) { store.log("Mark ignored: no pulse recording is running"); return }
        store.log("Pulse mark t=${wallMs()}" + if (pulsePackets > 0) " (+%.1f s)".format(java.util.Locale.ROOT, (now() - pulseFirstMs) / 1000.0) else "")
    }

    /**
     * The ring ends each heart-rate reading itself after about 23 s. While a recording has time left, start the next
     * one straight away. True if it did.
     */
    private fun continuePulse(): Boolean {
        if (!pulseRecording || now() >= pulseUntilMs || live.value.onCharger) return false
        // a ring that ends readings at once (off the finger) must not be asked again at link speed
        if (now() - pulseSegmentStart < MIN_PULSE_SEGMENT_MS) return false
        scheduler.keepSpot(now()); pulseSegments++; pulseSegmentStart = now(); pulseKeepMs = now()
        tx(Commands.heartRateStart())
        publish { it.copy(spot = it.spot?.copy(message = pulseLeftMessage())) }
        return true
    }

    private fun pulseLeftMessage(): String {
        val left = ((pulseUntilMs - now()) / 1000).coerceAtLeast(0)
        if (workout != null) return "A workout is running."
        return "Recording pulse… %d:%02d left. Keep your hand still.".format(left / 60, left % 60)
    }

    /** Wall-clock milliseconds for the packet log: whole-second UTC at start plus elapsed time, so intervals are exact. */
    private var wallAnchorMs = clock.utc() * 1000 - clock.elapsedMs()
    private fun wallMs() = wallAnchorMs + clock.elapsedMs()

    // the live line beside a manual heart-rate reading: the last few seconds of the raw pulse, handed on ten times a second
    private val line = ArrayDeque<Int>()
    private var lineSentMs = 0L

    private fun startLine() {
        line.clear(); lineSentMs = 0L
        sensors.pulseLine = true; sensors.update()
    }

    private fun endLine() {
        if (sensors.pulseLine) { sensors.pulseLine = false; sensors.update() }
        if (line.isNotEmpty()) { line.clear(); host.pulse(IntArray(0)) }
    }

    private fun onPulse(ev: RingEvent.PulseFrames) {
        val t = now()
        if (spotRunning(SessionScheduler.Spot.HEART_RATE)) {
            ev.frames.forEach { line.addLast(it.second) }
            while (line.size > panko.core.PulseLine.KEEP) line.removeFirst()
            if (t - lineSentMs >= 100) { lineSentMs = t; host.pulse(line.toIntArray()) }
        }
        if (!pulseRecording) { if (scheduler.spot == null && prefs.movingReadings) onListenFrames(ev, t); return }
        workout?.let { w -> ev.frames.forEach { onWorkoutSample(w, it.first, it.second) } }
        if (pulsePackets == 0) pulseFirstMs = t
        pulseLastMs = t
        // within a batch the countdown drops by two a packet; anything else that isn't a new batch is a lost packet
        if (pulseExpectLeft > 0 && ev.left != pulseExpectLeft) pulseGaps++
        pulseExpectLeft = (ev.left - 2).coerceAtLeast(0)
        // frames arriving = the reading is alive: only 45 s of silence counts as a timeout (and starts the next reading)
        scheduler.keepSpot(t)
        pulsePackets++; pulseFrames += ev.frames.size
    }

    private fun endPulseRecording(why: String) {
        if (!pulseRecording) return
        pulseRecording = false
        prefs.lastSentHrInterval = -1 // the schedule was switched off for the recording: send it again at the next check
        sensors.pulse = false; sensors.update()
        val s = (pulseLastMs - pulseFirstMs) / 1000.0
        store.log("Pulse recording $why: $pulseFrames frames in $pulsePackets packets, $pulseSegments ${if (pulseSegments == 1) "reading" else "readings"}" +
            (if (s > 1) " over %.1f s (%.1f frames a second)".format(java.util.Locale.ROOT, s, pulseFrames / s) else "") +
            // a lost first packet or a whole lost batch can't be seen from the countdown, so this is a lower bound
            ", at least $pulseGaps broken ${if (pulseGaps == 1) "batch" else "batches"}")
        onWorkoutRecordingEnded(why)
    }

    fun bluetoothOff() { if (!prefs.demoRing) { link.close(); publish { it.copy(linkDetail = "Bluetooth is off") } } }

    fun bluetoothOn() = connectIfWanted(force = true)

    /** Re-sends profile, goal, heart-rate schedule and device settings. */
    fun applySettings() {
        if (link.state != RingTransport.State.READY) return
        txWhenQuiet(Commands.userProfile(prefs.ageOrDefault, prefs.male, prefs.heightOrDefault, prefs.weightOrDefault))
        txWhenQuiet(Commands.stepGoal(prefs.stepGoal))
        prefs.lastSentHrInterval = -1
        checkHrSchedule()
        txWhenQuiet(Commands.deviceSettings(prefs.shortVideo))
        sensors.update()
    }

    fun close() = link.close()

    /** True while a firmware update has the ring to itself: Panko doesn't connect or reconnect meanwhile. */
    var held = false; private set

    /** Lets go of the ring for a firmware update ([on]), or takes it back and connects at once. */
    fun hold(on: Boolean) {
        if (on) { held = true; cancelReconnect(); sensors.stop(); link.close() }
        else { held = false; connectIfWanted(force = true) }
    }

    /** True while something needs the fast tick: a sync stream or a spot check. */
    val busy: Boolean get() = settling || scheduler.syncing || scheduler.spot != null || pager.running

    /** Between connecting and the first sync starting. */
    private var settling = false

    // ---- connection --------------------------------------------------------------------------------

    /** The link failed in a way retrying can't fix. A missing ring service doesn't count on a ring that has worked
     *  before: a poor link can make service discovery come back incomplete, and giving up then strands the wearer. */
    private val gaveUp: Boolean get() =
        link.failedPermanently && !(link.serviceMissing && prefs.provenRing != null && prefs.provenRing == prefs.ringAddress)

    /** Connects if a ring is chosen and wanted. [force] starts over with quick attempts even if one is under way. */
    private fun connectIfWanted(force: Boolean = false) {
        if (held) return
        if (force) { reconnect.reset(); cancelReconnect() }
        val addr = if (prefs.demoRing) SimTransport.ADDRESS else prefs.ringAddress ?: run { publish { it.copy(linkDetail = "No ring chosen") }; return }
        if (!prefs.keepConnected) return
        // not a ring, a bad address, no permission: only the user choosing again can fix it
        if (gaveUp && !force) return
        if (!force && link.state in setOf(RingTransport.State.CONNECTING, RingTransport.State.DISCOVERING, RingTransport.State.READY)) return
        if (!link.bluetoothOn) { publish { it.copy(linkDetail = "Bluetooth is off") }; return }
        val attempt = reconnect.next()
        attempt.announce?.let { store.log("$it: ${prefs.ringName ?: addr}") }
        open(addr, attempt.autoConnect)
    }

    /** A failure here (a full disk, a bug) is logged, never allowed to take the ring thread down. */
    private inline fun guarded(what: String, block: () -> Unit) {
        try { block() } catch (e: Exception) { logError("Error in $what: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private var lastError = ""
    private var lastErrorMs = 0L
    private var errorsHeld = 0

    /**
     * An error for the event log. The same one again within a minute is counted, not written: a fault that repeats
     * on every tick (four times a second) would otherwise bury everything else in the log.
     */
    private fun logError(line: String) {
        val t = now()
        if (line == lastError && t - lastErrorMs < ERROR_REPEAT_MS) { errorsHeld++; return }
        val again = if (errorsHeld > 0 && line == lastError) " ($errorsHeld more like it in the last minute)" else ""
        lastError = line; lastErrorMs = t; errorsHeld = 0
        runCatching { store.log(line + again) }
    }

    override fun onState(state: RingTransport.State, detail: String) = guarded("link state") { onStateInner(state, detail) }

    private fun onStateInner(state: RingTransport.State, detail: String) {
        val was = live.value.link
        if (state != was && state != RingTransport.State.READY) store.log("Link: ${state.name.lowercase()} — $detail")
        publish { it.copy(link = state, linkDetail = detail) }
        val lost = was == RingTransport.State.READY && state != RingTransport.State.READY
        if (lost) flushTotals() // don't leave the last step total unwritten while the ring is away
        // a drop nobody asked for: the app closing the link (IDLE), a ring update or Bluetooth going off don't count
        if (lost) {
            if (state != RingTransport.State.IDLE && !opening && !held && prefs.keepConnected && link.bluetoothOn && !prefs.demoRing) drops.onLost(nowUtc())
            else drops.forgetLoss()
        }
        if (lost || state == RingTransport.State.DISCONNECTED || state == RingTransport.State.IDLE) {
            endPulseRecording("cut short by a disconnect")
            if (line.isNotEmpty()) { line.clear(); host.pulse(IntArray(0)) }
            pager.cancel(); sensors.onDisconnected(); scheduler.reset(); deferred.clear()
            fastLink = false // the next connection starts on the normal link
            publish { s -> s.copy(syncing = false, streaming = false, sensorHz = 0.0,
                spot = s.spot?.takeIf { !it.running } ?: s.spot?.copy(running = false, message = "Interrupted")) }
            if (lost) store.log("Disconnected: $detail")
        }
        if (state == RingTransport.State.DISCONNECTED && prefs.keepConnected && link.bluetoothOn) when {
            // retrying can't fix these: say so and wait for the user
            gaveUp -> { cancelReconnect(); publish { it.copy(linkDetail = "$detail. Choose the ring again.") } }
            // the ring just walked out of range: hand straight over to the Bluetooth stack's background wait,
            // which needs no timer of ours (timers stall while the phone dozes)
            was == RingTransport.State.READY -> {
                store.log("Waiting for the ring to come back in range")
                reconnect.toBackground(); scheduleReconnect(0)
            }
            else -> scheduleReconnect(reconnect.peekDelay())
        }
        statusChanged()
    }

    /** Quick losses of the link to the chosen ring, for the "drops often" note on the Ring page. */
    private val drops = panko.core.LinkDrops.decode(prefs.linkDrops)
    /** True while the session itself starts a connection: a link it replaces that way was not dropped by the ring. */
    private var opening = false
    private fun open(address: String, autoConnect: Boolean) {
        opening = true
        try { link.connect(address, autoConnect) } finally { opening = false }
    }
    private fun forgetDrops() { drops.clear(); prefs.linkDrops = null; publish { it.copy(quickDrops = 0) } }

    /** One pending reconnect at a time: a newer request (or a connection) cancels the older one. */
    private var reconnectToken = 0
    private fun cancelReconnect() { reconnectToken++ }
    private fun scheduleReconnect(delayMs: Long) {
        val token = ++reconnectToken
        host.schedule(delayMs) { if (token == reconnectToken) guarded("reconnect") { connectIfWanted() } }
    }

    override fun onWarning(message: String) = guarded("warning") { store.log(message) }

    override fun onRssi(dbm: Int) = publish { it.copy(rssi = dbm, rssiAtMs = clock.elapsedMs()) }

    /** Find-my-ring: asks the open link for its signal strength. False when there's no link to ask. */
    fun readRssi(): Boolean = link.readRssi()

    override fun onReady() = guarded("connect") { onReadyInner() }

    private fun onReadyInner() {
        reconnect.reset(); cancelReconnect()
        if (!prefs.demoRing && link.address != null && link.address == prefs.ringAddress) prefs.provenRing = link.address
        store.log("Connected to ${prefs.ringName ?: link.address}")
        if (drops.onBack(nowUtc())) prefs.linkDrops = drops.encode()
        publish { it.copy(quickDrops = drops.recent(nowUtc())) }
        lastSyncStart = now()
        settling = true; host.wantFastTick()
        sensors.knockReportsOn()   // must be the very first command: see SensorController.update
        tx(Commands.appState(true))
        Commands.jringHandshake().forEach { tx(it) }
        val ringZone = prefs.ringZoneId?.let { runCatching { ZoneId.of(it) }.getOrNull() }
        val nowOffset = zone.rules.getOffset(Instant.ofEpochSecond(nowUtc())).totalSeconds
        val ringOffset = prefs.ringOffsetS
        if (ringZone != null && (ringZone != zone || (ringOffset != Int.MIN_VALUE && ringOffset != nowOffset))) {
            // the phone changed zone, or the clocks changed, while the ring was away. Since its clock was last set the
            // ring has stamped everything with that one offset, so read its history on exactly that offset first
            ringClock = if (ringOffset != Int.MIN_VALUE) RingClock(java.time.ZoneOffset.ofTotalSeconds(ringOffset)) else RingClock(ringZone, prefs.ringClockSetUtc)
            clockChangePending = true
            store.log(if (ringZone != zone) "Time zone changed (${ringZone.id} → ${zone.id}): fetching history on the ring's old clock first"
                else "Clocks changed while the ring was away: fetching history on the ring's old clock first")
        } else {
            sendTimeSync()
            ringClock = RingClock(zone, prefs.ringClockSetUtc)
        }
        tx(Commands.deviceInfo())
        tx(Commands.features())
        tx(Commands.userProfile(prefs.ageOrDefault, prefs.male, prefs.heightOrDefault, prefs.weightOrDefault))
        tx(Commands.stepGoal(prefs.stepGoal))
        prefs.lastSentHrInterval = -1
        checkHrSchedule()
        // let the ring answer the connect burst first, then fetch every day since history was last complete
        host.schedule(CONNECT_SETTLE_MS) { guarded("first sync") {
            settling = false
            // a workout waiting on this link gets it first: every sync after a dropped link cost it 15 s or more
            // of recording (seen 29 Dec, twice in five minutes). The history is fetched once the workout ends.
            if (workout != null) store.log("Sync put off: a workout is recording") else startSync(plannedDays())
        } }
        sensors.update()
    }

    /** Day offsets count in the ring's own calendar: its zone until a pending clock change is applied. */
    private fun plannedDays(
        // a quick retry pass right after one that streamed today's heart rate doesn't stream it again; any later pass
        // does, so the newest reading on screen is never much older than the last sync
        todayHr: Boolean = now() - lastTodayHrMs > TODAY_HR_FRESH_MS,
    ) = SyncPlanner.plan(SyncPlanner.date(nowUtc(), ringZone()), SyncLedger.decode(prefs.syncLedger), todayHr)
        // on its charger the ring answers no step or sleep requests at all: asking 8 times only wastes 20 seconds
        .map { if (live.value.onCharger) it.copy(stepTries = 1) else it }

    private fun ringZone() = if (clockChangePending) ringClock.zone else zone

    private fun sendTimeSync() {
        val offset = zone.rules.getOffset(Instant.ofEpochSecond(nowUtc())).totalSeconds
        tx(Commands.timeSync(nowUtc(), offset))
        sentOffset = offset
        prefs.ringZoneId = zone.id
        prefs.ringClockSetUtc = nowUtc()
        prefs.ringOffsetS = offset
    }

    /**
     * The phone's clock moved (daylight saving or travel). The ring's stored history is stamped in its old local
     * time, so first a pass reads it with the old clock, then the ring is moved to the new time. After travel,
     * history from before the move is not stored again: re-read on the new clock it would land hours off.
     */
    private var clockChangePending = false

    private fun applyClockChange() {
        val travelled = prefs.ringZoneId != null && prefs.ringZoneId != zone.id
        sendTimeSync()
        ringClock = RingClock(zone, prefs.ringClockSetUtc)
        // every move of the ring's clock (travel or daylight saving): history from before it was stored on the old
        // clock, and re-read on the new one later it would land off by the difference
        prefs.ringZoneChangedUtc = nowUtc()
        clockChangePending = false
        store.log(if (travelled) "Ring moved to ${zone.id}" else "Ring clock moved for daylight saving")
    }

    /**
     * History minutes worth storing. Never anything in the future: after a move west, the ring's last hours on the
     * old clock read as hours ahead (the genuine ones overwrite the rest, as the ring sends oldest first). After any
     * move of the ring's clock, nothing from before the move: it was stored on the old clock, and re-read now it is off.
     */
    private fun keep(minutes: List<Pair<Long, Int>>): List<Pair<Long, Int>> {
        val cutoff = if (clockChangePending) 0L else prefs.ringZoneChangedUtc
        val latest = nowUtc() + 60
        return minutes.filter { it.first in cutoff..latest }
    }

    // ---- sending / receiving -------------------------------------------------------------------------

    fun tx(p: ByteArray) {
        if (link.state != RingTransport.State.READY) return
        link.send(Commands.normalise(p))
    }

    /** Writes that can wait: held while a history stream runs (any request mid-stream truncates it), sent after. */
    private val deferred = ArrayDeque<ByteArray>()

    fun txWhenQuiet(p: ByteArray) { if (pager.running) deferred.addLast(p) else tx(p) }

    private fun flushDeferred() { while (deferred.isNotEmpty() && !pager.running) tx(deferred.removeFirst()) }

    override fun onSent(p: ByteArray) {
        lastTx = now()
        if (Bytes.u8(p, 0) == 0x3a) return // keep-alive: not worth a row every 15 s
        logPacket("tx", p)
    }

    private fun logPacket(dir: String, p: ByteArray) = guarded("packet log") {
        val pk = Db.Packet(wallMs(), dir, Bytes.hex(p))
        store.raw(pk.dir, pk.hex, pk.tMs)
        // the live console would re-lay out 45 times a second during a pulse recording
        // (a1 frames of a manual reading's live line stay out too: about 12 a second)
        if (!(dir == "rx" && (pk.hex.startsWith("a1") || (pulseRecording && pk.hex.startsWith("5000"))))) host.packet(pk)
    }

    override fun onPacket(p: ByteArray) {
        // one bad packet (or a full disk) must not take the ring thread down with it
        try { receive(p) } catch (e: Exception) { logError("Error handling ${Bytes.hex(p).take(4)}: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private fun receive(p: ByteArray) {
        val t = now()
        val cmd = Bytes.u8(p, 0)
        // keep the packet log readable: the ring echoes every keep-alive and pushes 03/13 on every step
        val minute = nowUtc() / 60
        val noisy = cmd == 0x3a || ((cmd == 0x03 || cmd == 0x13) && minute == lastActivityLogMin.getOrDefault(cmd, -1L))
        if (cmd == 0x03 || cmd == 0x13) lastActivityLogMin[cmd] = minute
        // sensor frames stay out of the log (up to 50 a second), except beside a pulse recording, where movement explains the signal
        // raw pulse frames are logged for a recording only: the live line of a manual reading is for looking at
        // (continuous reading keeps the heart rate only: a day of raw frames is some 9 MB an hour)
        val keepRaw = pulseRecording && workout?.kind != Workout.Kind.CONTINUOUS
        if ((cmd != 0x50 || keepRaw) && (cmd != 0xa1 || keepRaw) && !noisy) logPacket("rx", p)
        pager.onFrame(p, t)?.let { tx(it) }
        handle(Decoder.decode(p, ringClock), t)
    }

    private fun handle(ev: RingEvent, t: Long) {
        when (ev) {
            is RingEvent.Battery -> onBattery(ev.percent, ev.charging)
            is RingEvent.DeviceInfo -> publish { it.copy(firmware = ev.firmware, mac = ev.mac) }
            is RingEvent.Features -> publish { it.copy(features = ev) }
            // 0x03 is the ring's running total for today. 0x13 follows it every time and on this ring always reads 0
            // (its meaning is unknown), so it is kept in the packet log only, never as a total.
            is RingEvent.Activity -> if (!ev.summary) onTotals(ev)
            is RingEvent.StepBlock -> {
                if (ev.startUtc > nowUtc() + 60 && ev.steps.all { it == 0 }) return // empty block dated in the future
                store.putMinutes(MinuteKind.STEPS, keep(ev.steps.mapIndexed { i, s -> floorMin(ev.startUtc) + i * 60L to s }))
            }
            is RingEvent.SleepBlock -> {
                store.putMinutes(MinuteKind.SLEEP_CODE, keep(ev.codes.mapIndexed { i, c -> floorMin(ev.startUtc) + i * 60L to c }))
                store.log("Ring sent a sleep block at ${Instant.ofEpochSecond(ev.startUtc).atZone(zone).toLocalTime()}")
            }
            is RingEvent.HeartRateMinutes -> {
                val hrMinutes = keep(ev.minuteAverages().map { floorMin(it.first) to it.second })
                store.putMinutes(MinuteKind.HEART_RATE, hrMinutes)
                val hrQuality = HeartFilter.quality(ev.grade, ev.movement)
                if (hrQuality != 0) store.putMinutes(MinuteKind.HEART_QUALITY, hrMinutes.map { it.first to hrQuality })
            }
            is RingEvent.LiveHeartRate -> if (spotRunning(SessionScheduler.Spot.HEART_RATE) && ev.bpm in 30..220) {
                spotBest = ev.bpm
                workout?.ringBpm = ev.bpm
                publish { it.copy(notWornAtUtc = 0, spot = it.spot?.copy(value = ev.bpm, message = if (pulseRecording) pulseLeftMessage() else "Measuring…")) }
            }
            is RingEvent.PulseFrames -> onPulse(ev)
            is RingEvent.HeartRateDone -> {
                if (ev.notWorn) onNotWorn(ev.offReason)
                if (spotRunning(SessionScheduler.Spot.HEART_RATE) && (ev.notWorn || !continuePulse())) finishSpot(notWorn = ev.notWorn)
            }
            is RingEvent.SpotResult -> if (spotRunning(SessionScheduler.Spot.SPO2)) {
                if (ev.spo2 in 70..100) { spotBest = ev.spo2; publish { it.copy(spot = it.spot?.copy(value = ev.spo2)) } }
                if (ev.heartRate in 30..220) store.putReading(ReadingKind.HEART_RATE_SPOT, nowUtc(), ev.heartRate, note = "with SpO2")
                if (ev.fatigue > 0) store.putReading(ReadingKind.FATIGUE, nowUtc(), ev.fatigue)
                if (ev.stress > 0) store.putReading(ReadingKind.STRESS, nowUtc(), ev.stress)
            }
            is RingEvent.Spo2Done -> {
                if (ev.notWorn) onNotWorn(ev.offReason)
                if (spotRunning(SessionScheduler.Spot.SPO2)) finishSpot(notWorn = ev.notWorn)
            }
            is RingEvent.ReadingOnHold -> onReadingOnHold(ev.reason)
            is RingEvent.ReadingResumed -> onReadingResumed()
            is RingEvent.LightWear -> store.log("Ring wear check: ${if (ev.enabled) "on" else "OFF"}, " +
                "${if (ev.offFinger) "counts as off the finger" else "counts as worn"}, ${ev.readingsEnded} readings ended since it started" +
                "${if (ev.holdReason != 0) ", a reading on hold (${offReasonText(ev.holdReason)})" else ""}; last probe: infrared back ${ev.irReflect}, green back ${ev.greenReflect}, dark ${ev.dark}")
            is RingEvent.LightWearLimits -> store.log("Ring wear check limits: ${if (ev.enabled) "on" else "OFF"}, green ≥ ${ev.greenMin}, " +
                "infrared ≥ ${ev.irMin}, dark ≤ ${ev.darkMax}")
            is RingEvent.RestBlock -> onRestBlock(ev, t)
            is RingEvent.RestState -> logRestState(ev)
            is RingEvent.Bind -> {
                store.log("Ring bind handshake: action ${ev.action}, state ${ev.state}")
                if (ev.action == 0 && ev.state == 0) tx(Commands.bindAppStart())
                else if (ev.action == 2) tx(Commands.bindSuccess())
            }
            is RingEvent.RingAction -> when (ev.code) {
                RingActions.CLENCH -> sensors.onClench(t)
                RingActions.FIND_PHONE -> { store.log("Ring asked to find the phone"); host.findPhone() }
                else -> store.log("Ring action: ${RingActions.name(ev.code)}")
            }
            is RingEvent.Sensor -> {
                workout?.let { it.heart.accel(ev.ax, ev.ay, ev.az); it.belief?.accel(ev.ax, ev.ay, ev.az) }
                listen?.takeIf { it.active }?.let { l ->
                    l.belief.accel(ev.ax, ev.ay, ev.az)
                    val g = Math.sqrt((ev.ax * ev.ax + ev.ay * ev.ay + ev.az * ev.az).toDouble()); l.n++; l.sum += g; l.sumSq += g * g
                }
                sensors.onSensor(ev, t)
            }
            // a reading far outside a worn or resting ring is a glitch (or a firmware without A0 10)
            is RingEvent.ChipTemperature -> ev.celsius.takeIf { it in 10.0..50.0 }?.let { c ->
                store.putMinutes(MinuteKind.TEMPERATURE, listOf(floorMin(nowUtc()) to Math.round(c * 100).toInt()))
                publish { it.copy(chipTemp = c, chipTempAtUtc = nowUtc()) }
            }
            else -> {}
        }
    }

    private fun onTotals(ev: RingEvent.Activity) {
        val day = Instant.ofEpochSecond(ev.utc.coerceAtLeast(0)).atZone(zone).toLocalDate()
        // the ring pushes its total on every step: written at most once a minute, and the latest one is never lost
        // (the minute check writes whatever is still pending)
        // a new day: yesterday's last total is written before today's replaces it
        if (pendingTotals?.first?.let { it != day } == true) flushTotals()
        pendingTotals = Triple(day, ev.utc, DailyTotals(ev.steps, ev.distanceM, ev.kcal))
        if (nowUtc() - lastStoredTotalsUtc >= 60 || day.toString() != lastTotalsDay) flushTotals()
        if (day != Instant.ofEpochSecond(nowUtc()).atZone(zone).toLocalDate()) return
        inactivity.onTotal(nowUtc(), ev.steps)
        // totals only grow within a day; a new day starts from the ring's fresh count
        val newDay = day.toString() != lastTotalsDay
        if (!newDay && ev.steps > (live.value.todaySteps ?: Int.MAX_VALUE)) ringHandled("steps")
        lastTotalsDay = day.toString()
        publish { s ->
            if (newDay) s.copy(todaySteps = ev.steps, todayMetres = ev.distanceM, todayKcal = ev.kcal)
            else s.copy(todaySteps = maxOf(ev.steps, s.todaySteps ?: 0), todayMetres = maxOf(ev.distanceM, s.todayMetres ?: 0),
                todayKcal = maxOf(ev.kcal, s.todayKcal ?: 0))
        }
    }

    private val charge = ChargeTracker.decode(prefs.chargeState)
    private var chargedAlertArmed = false

    /** Steps or a knock while it looked docked: someone has the ring. */
    fun ringHandled(why: String) {
        if (!charge.pickedUp()) return
        prefs.chargeState = charge.encode()
        store.log("Charger: off ($why)")
        publish { it.copy(docked = false) }
        sensors.update()
        offTheCharger()
    }

    /** The ring answers no history on the charger: sync a few minutes after it comes off, not up to half an hour. */
    private fun offTheCharger() { lastSyncStart = minOf(lastSyncStart, now() - SYNC_EVERY_MS + RETRY_PASS_MS) }

    /** A short accelerometer look while docked (see [ChargeTracker.onProbe]). */
    fun dockProbe(samples: List<Vec3>) {
        val hadRef = charge.ref != null
        val left = charge.onProbe(samples)
        if (left) { prefs.chargeState = charge.encode(); store.log("Charger: off (the ring moved)"); publish { it.copy(docked = false) }; sensors.update(); offTheCharger() }
        else if (!hadRef && charge.ref != null) prefs.chargeState = charge.encode()
    }

    private fun onBattery(percent: Int, charging: Boolean) {
        val wasOnCharger = live.value.onCharger
        val stateBefore = charge.state
        if (charge.onBattery(percent, charging, now())) {
            // a real charge (not the case topping up a full ring) earns one "charged" notification
            if (stateBefore == ChargeTracker.State.OFF && charge.state == ChargeTracker.State.CHARGING) chargedAlertArmed = percent < 95
            prefs.chargeState = charge.encode()
            store.log("Charger: ${charge.state.name.lowercase()} at $percent%")
        }
        publish { it.copy(battery = percent, charging = charging, docked = charge.state == ChargeTracker.State.DOCKED) }
        if (wasOnCharger != live.value.onCharger) sensors.update() // background streams pause on the charger
        if (wasOnCharger && !live.value.onCharger) offTheCharger()
        // one notification per charge, when it reaches 100% (the flag stays on for a while after that)
        if (charging && percent >= 100 && chargedAlertArmed && !prefs.demoRing) {
            chargedAlertArmed = false
            host.alert("Ring charged", "It's at 100% and ready to wear.")
        }
        // the ring repeats its battery often; one row per change or per quarter hour is plenty for the drain model
        if (percent != lastLoggedBattery || nowUtc() - lastBatteryLog >= BATTERY_LOG_EVERY_S) {
            store.putReading(ReadingKind.BATTERY, nowUtc(), percent, if (charging) 1 else 0, note = prefs.heartRateProfile.name)
            lastLoggedBattery = percent; lastBatteryLog = nowUtc()
        }
        if (charging || percent > LOW_BATTERY + 5) prefs.lowBatteryWarned = false
        else if (percent <= LOW_BATTERY && !prefs.lowBatteryWarned && !prefs.demoRing) {
            prefs.lowBatteryWarned = true
            host.alert("Ring battery at $percent%", "Charge it soon to keep tonight's sleep.")
        }
        statusChanged()
    }

    // ---- spot measurements ---------------------------------------------------------------------------

    private fun spotRunning(kind: SessionScheduler.Spot) = scheduler.spot == kind

    private fun startSpot(kind: SessionScheduler.Spot) {
        if (link.state != RingTransport.State.READY) {
            publish { it.copy(spot = LiveRing.Spot(kind, false, null, "Connect the ring first.")) }; return
        }
        when (scheduler.requestSpot(kind, now())) {
            SessionScheduler.Decision.Busy -> {}
            // never interrupt a history stream; the scheduler starts it right after
            SessionScheduler.Decision.Queued -> publish { it.copy(spot = LiveRing.Spot(kind, true, null, "Starts when the sync finishes…")) }
            SessionScheduler.Decision.StartNow -> beginSpot(kind)
        }
    }

    private fun beginSpot(kind: SessionScheduler.Spot) {
        spotBest = null; spotStartMs = now()
        publish { it.copy(spot = LiveRing.Spot(kind, true, null, "Measuring… keep still")) }
        if (kind == SessionScheduler.Spot.HEART_RATE) startLine()
        tx(if (kind == SessionScheduler.Spot.HEART_RATE) Commands.heartRateStart() else Commands.spo2Start())
        host.wantFastTick()
    }

    /**
     * Firmware 1.215+: the ring put a live reading on hold, light off, because no finger was there. It looks for the
     * finger once a second while the reading is still wanted, so it is re-posted every [HOLD_REPOST_MS] for up to
     * [HOLD_MAX_MS]; a finger again and the ring carries on ([onReadingResumed]).
     */
    private fun onReadingOnHold(reason: Int) {
        if (!spotRunning(SessionScheduler.Spot.HEART_RATE)) return
        store.log("Ring: no finger (${offReasonText(reason)}); the reading is on hold with the light off")
        holdSinceMs = now(); holdRepostMs = now()
        spotBest = null
        publish { it.copy(notWornAtUtc = nowUtc(), spot = it.spot?.copy(value = null,
            message = "Not on your finger. Put the ring back on and the reading carries on.")) }
    }

    private fun onReadingResumed() {
        if (holdSinceMs == 0L) return
        store.log("Ring: finger back after %.1f s; the reading carries on".format(java.util.Locale.ROOT, (now() - holdSinceMs) / 1000.0))
        holdSinceMs = 0L
        spotBest = null; spotStartMs = now(); scheduler.keepSpot(now())
        publish { it.copy(notWornAtUtc = 0, spot = it.spot?.copy(value = null, message = "Measuring… keep still")) }
    }

    /** Keeps a reading on hold wanted, and gives up after [HOLD_MAX_MS]. Runs on every tick. */
    private fun holdTick(t: Long) {
        if (holdSinceMs == 0L) return
        if (!spotRunning(SessionScheduler.Spot.HEART_RATE)) { holdSinceMs = 0L; return }
        if (t - holdSinceMs >= HOLD_MAX_MS) { holdSinceMs = 0L; finishSpot(notWorn = true); return }
        if (t - holdRepostMs >= HOLD_REPOST_MS) { holdRepostMs = t; tx(Commands.heartRateStart()) }
        scheduler.keepSpot(t)
    }

    private var holdSinceMs = 0L
    private var holdRepostMs = 0L

    /** The ring ended a reading because no finger was there (firmware 1.215+): its light is already off. */
    private fun onNotWorn(reason: Int) {
        store.log("Ring: not on a finger (${offReasonText(reason)}); it ended the reading and switched its light off")
        publish { it.copy(notWornAtUtc = nowUtc()) }
        if (live.value.connected) tx(Commands.lightWearState())   // its own account, for the event log
    }

    private fun offReasonText(reason: Int) = when (reason) {
        0 -> "none"
        1 -> "too little green light came back"
        2 -> "room light reached the sensor"
        3 -> "blood oxygen found no finger"
        4 -> "too little infrared came back"
        else -> "reason $reason"
    }

    private fun finishSpot(notWorn: Boolean = false) {
        val kind = scheduler.spot ?: return
        holdSinceMs = 0L
        // a workout's values are its own: the ring's last figure on a moving hand is not saved as a spot reading
        val inWorkout = workout != null
        val v = spotBest.takeIf { !notWorn && !inWorkout }
        endLine()
        endPulseRecording("finished")
        tx(if (kind == SessionScheduler.Spot.HEART_RATE) Commands.heartRateStop() else Commands.spo2Stop())
        // a reading that can't be saved must not leave the spot check open: it would time out again on every tick
        if (v != null) guarded("saving the reading") {
            store.putReading(if (kind == SessionScheduler.Spot.HEART_RATE) ReadingKind.HEART_RATE_SPOT else ReadingKind.SPO2, nowUtc(), v)
        }
        publish { it.copy(spot = LiveRing.Spot(kind, false, v, when {
            notWorn -> "Not on your finger. Put the ring on and try again."
            inWorkout -> ""
            v == null -> "No reading. Wear the ring snugly and keep still."
            else -> "Done"
        })) }
        // a live measurement can pause the automatic schedule; re-arm it
        prefs.lastSentHrInterval = -1; checkHrSchedule()
        // a sync you asked for runs as asked; a periodic one is planned afresh (it may be after midnight now)
        scheduler.spotFinished()?.let { beginSync(queuedPlan ?: plannedDays()) }
    }

    // ---- sync ------------------------------------------------------------------------------------------

    private fun startSync(days: List<HistoryPager.DayPlan>, manual: Boolean = false) {
        if (link.state != RingTransport.State.READY) return
        when (scheduler.requestSync(days.map { it.dayOffset })) {
            SessionScheduler.Decision.StartNow -> beginSync(days)
            // a periodic request leaves a queued manual one in place; otherwise the pass is planned when it starts
            SessionScheduler.Decision.Queued -> if (manual) queuedPlan = days
            else -> {}
        }
    }

    /** This pass asked for a fast link, to be given back when it ends (a dropped link starts on the normal one). */
    private var fastLink = false

    private fun beginSync(days: List<HistoryPager.DayPlan>) {
        queuedPlan = null
        passStartUtc = nowUtc()
        passZone = ringZone()
        tx(Commands.userProfile(prefs.ageOrDefault, prefs.male, prefs.heightOrDefault, prefs.weightOrDefault))
        lastSyncStart = now()
        tx(Commands.batteryRequest()) // before the stream starts, never during it
        pager.endBlock = firmwareNumber() >= PANKO_FIRMWARE_FROM
        // past days are the bulk of a pass: worth a fast link. Today alone is over in a few seconds on the normal one,
        // and changing the link's speed twice for that only gives a weak link two more chances to drop
        if (days.any { it.dayOffset > 0 }) { fastLink = true; link.fastLink(true) }
        val first = pager.startPlan(days, now())
        if (first == null) { scheduler.syncFinished(now())?.let(::beginSpot); return }
        publish { it.copy(syncing = true) }
        store.log("Sync started for day offsets ${days.map { it.dayOffset }}")
        tx(first)
        statusChanged()
        host.wantFastTick()
    }

    /**
     * A pass ended. Whatever happens to its bookkeeping (a full disk, a bug), the pass itself is always closed: a
     * session left "syncing" would run the fast tick and hold the phone awake until the link next dropped.
     */
    private fun onSyncFinished() {
        if (fastLink) { fastLink = false; link.fastLink(false) }
        var missing = live.value.historyMissing
        guarded("sync bookkeeping") { missing = recordPass() }
        guarded("sync follow-up") { flushDeferred() }
        publish { s -> s.copy(syncing = false, dataVersion = s.dataVersion + 1, lastSyncUtc = prefs.lastSyncUtc, lastHistoryUtc = prefs.lastHistoryUtc, historyMissing = missing) }
        scheduler.syncFinished(now())?.let(::beginSpot)
        statusChanged()
        // with rest blocks to fetch, "history is in" is said once they are (the morning note reads them)
        if (!fetchRestBlocks()) host.historyUpdated()
    }

    /** Writes down what the pass that just ended brought. Returns whether Today should say history is missing. */
    private fun recordPass(): Boolean {
        val reports = pager.reports
        val o = SyncPlanner.outcome(reports)
        store.log("Sync finished — ${o.summary}")
        val passDate = SyncPlanner.date(passStartUtc, passZone)
        // the ring's clock may lag the phone's by a minute or two: just after midnight its "today" may still be yesterday
        val trusted = Instant.ofEpochSecond(passStartUtc).atZone(passZone).toLocalTime() >= MIDNIGHT_GRACE
        val finishedUtc = if (trusted) nowUtc() else passStartUtc + 86_400L
        val ledger = SyncLedger.decode(prefs.syncLedger).record(passDate, SyncPlanner.date(finishedUtc, passZone), reports)
        prefs.syncLedger = ledger.encode()
        if (reports.firstOrNull { it.dayOffset == 0 }?.hrAnswered == true) lastTodayHrMs = now()
        // the ring ignores most requests, so one silent pass means nothing; several in a row are worth telling you about
        // on the charger the ring answers no history requests at all (7 of 7 and every pass on 22 Nov): not a fault
        val charging = live.value.onCharger
        silentPasses = when (o.historyMissing) { true -> if (charging) silentPasses else silentPasses + 1; false -> 0; null -> silentPasses }
        // (there each day is asked for once only, so the pass is short: see plannedDays)
        val silentOnCharger = charging && reports.any { it.plannedSteps } && reports.none { it.stepsAnswered }
        if (o.historyMissing == true || silentOnCharger) store.log(if (charging) "No step/sleep history while on the charger (normal)"
                                              else "No step/sleep history from the ring ($silentPasses passes in a row)")
        val complete = SyncPlanner.completeAfter(prefs.historyCompleteUtc, passStartUtc, reports, passZone, finishedUtc, ledger)
        if (complete != prefs.historyCompleteUtc) prefs.historyCompleteUtc = complete
        else if (reports.any { it.dayOffset == 0 }) {
            store.log(if (o.todayComplete) "Today is in, yesterday's end isn't yet; the next pass asks again"
                      else "The ring ignored today's history requests; the next pass asks again")
            // try again in a few minutes rather than half an hour, but don't keep hammering a ring that never answers
            if (silentPasses < SILENT_PASSES_TO_WARN && !charging) lastSyncStart = now() - SYNC_EVERY_MS + RETRY_PASS_MS
        }
        prefs.lastSyncUtc = nowUtc()
        // "synced" means today's history came in, not that a pass ran
        if (o.todayComplete) prefs.lastHistoryUtc = nowUtc()
        return when (o.historyMissing) { false -> false; else -> silentPasses >= SILENT_PASSES_TO_WARN }
    }

    // ---- rest blocks (Panko firmware 1.209+) --------------------------------------------------------

    private var restFetchAtMs = 0L
    private var restFetched = 0

    /** The ring's firmware number, 0 before it has said. */
    private fun firmwareNumber() = live.value.firmwareNumber ?: 0

    private fun restFetching() = restFetchAtMs != 0L

    /** Asks for the rest blocks written since the last one stored, one at a time: each answer asks for the next. */
    private fun fetchRestBlocks(): Boolean {
        if (firmwareNumber() < REST_BLOCKS_FROM || restFetching() || !live.value.connected) return false
        restFetchAtMs = now(); restFetched = 0
        tx(Commands.restState())   // for the event log: is the ring taking windows at all?
        tx(Commands.restBlock(prefs.restNextSeq))
        return true
    }

    private var lastRestState: String? = null

    /** The ring's own account of its rest windows, in the event log whenever it changes (it is asked at every fetch). */
    private fun logRestState(ev: RingEvent.RestState) {
        val last = if (ev.lastWindowUtc == 0L) "no window started since it restarted"
            else "last window started ${Instant.ofEpochSecond(ev.lastWindowUtc).atZone(zone).toLocalDateTime()}"
        val line = (if (ev.logOk) "record log open" else "RECORD LOG NOT OPEN") + ", ${(ev.next - ev.first) and 0xffffffffL} records kept, " +
            "hand still for ${ev.stillMinutes}${if (ev.stillMinutes >= 255) "+" else ""} min, $last, " +
            "${ev.fails} windows in a row without a steady pulse, switches ${ev.config}"
        if (line != lastRestState) { lastRestState = line; store.log("Ring rest windows: $line") }
    }

    private fun endRestFetch() {
        restFetchAtMs = 0
        if (restFetched > 0) {
            store.log("Rest blocks: $restFetched new from the ring")
            publish { it.copy(dataVersion = it.dataVersion + 1) }
        }
        host.historyUpdated()
    }

    private fun onRestBlock(ev: RingEvent.RestBlock, t: Long) {
        if (!restFetching()) return // an answer to the raw console, or one that came after the fetch was given up
        when (ev.status) {
            1 -> {
                // a block dated before the ring's clock was set says nothing about when it was taken
                if (ev.endUtc in nowUtc() - REST_BLOCK_MAX_AGE_S..nowUtc() + 300) storeRestBlock(ev)
                prefs.restNextSeq = (ev.seq + 1) and 0xffffffffL    // sequence numbers wrap at 32 bits on the ring
            }
            // a lost slot, or a record the ring couldn't read back: on to the one after it
            else -> prefs.restNextSeq = if (ev.status == 2 || ev.seq != ev.next) (ev.seq + 1) and 0xffffffffL else ev.next
        }
        if (prefs.restNextSeq != ev.next && live.value.connected) { restFetchAtMs = t; tx(Commands.restBlock(prefs.restNextSeq)) }
        else endRestFetch()
    }

    private fun storeRestBlock(ev: RingEvent.RestBlock) {
        val minute = floorMin(ev.endUtc)
        restFetched++
        // every window is kept, steady or not: how many found a pulse is what says the ring was worn
        store.putMinutes(MinuteKind.REST_WINDOW, listOf(minute to ((if (ev.steady) 1 else 0) or (if (ev.moved) 4 else 0) or (if (ev.oxygen > 0) 2 else 0))))
        if (ev.steady) {
            store.putMinutes(MinuteKind.REST_HRV, listOf(minute to ev.rmssd))
            if (ev.bpm in 30..220) store.putMinutes(MinuteKind.REST_HEART_RATE, listOf(minute to ev.bpm))
            if (ev.breathsX4 > 0) store.putMinutes(MinuteKind.BREATHS_X4, listOf(minute to ev.breathsX4))
            store.putMinutes(MinuteKind.IRREGULAR_PCT, listOf(minute to ev.oddPct))
        }
        if (ev.oxygen > 0) store.putMinutes(MinuteKind.OXYGEN, listOf(minute to ev.oxygen))
    }

    // ---- heart-rate schedule, battery guard, move reminders -----------------------------------------

    private fun minuteOfDay(): Int { val t = Instant.ofEpochSecond(nowUtc()).atZone(zone); return t.hour * 60 + t.minute }

    fun inNight(): Boolean = inWindow(minuteOfDay(), prefs.nightStartMin, prefs.nightEndMin)

    private fun checkHrSchedule() {
        if (link.state != RingTransport.State.READY || pulseRecording) return
        val want = if (!prefs.autoHrEnabled) 0 else prefs.heartRateProfile.intervalAt(minuteOfDay(), prefs.nightStartMin, prefs.nightEndMin)
        if (want == prefs.lastSentHrInterval) return
        txWhenQuiet(Commands.autoHeartRate(0, 0, 23, 59, want > 0, if (want > 0) want else 30))
        prefs.lastSentHrInterval = want
        store.log(if (want > 0) "Automatic heart rate every $want min (${prefs.heartRateProfile.label})" else "Automatic heart rate off")
    }

    /** Hourly: if this profile's measured drain wouldn't last a day, step down one profile and say so. */
    private fun checkBatteryGuard() {
        // the simulated ring's battery says nothing about yours: never let it change your real setting
        if (!prefs.batteryGuard || prefs.demoRing) return
        val samples = store.readings(ReadingKind.BATTERY, nowUtc() - 2 * 86_400, nowUtc() + 1, 5000)
            .filter { it.note == prefs.heartRateProfile.name }.map { BatterySample(it.utc, it.v1, it.v2 == 1) }
        val drain = BatteryModel.recentDrain(samples) ?: return
        val lighter = BatteryGuard.advise(prefs.heartRateProfile, drain) ?: return
        store.log("Battery guard: ${prefs.heartRateProfile.label} would last ${BatteryModel.hoursText(drain.fullChargeHours)} per charge; switching to ${lighter.label}")
        prefs.heartRateProfile = lighter
        prefs.lastSentHrInterval = -1
        checkHrSchedule()
        host.alert("Heart-rate readings reduced", "At %.1f%% an hour the ring wouldn't last a day, so Panko switched to ${lighter.label}.".format(drain.percentPerHour))
    }

    private fun checkInactivity() {
        if (!prefs.nudgesOn || !live.value.connected) return
        // a ring on the desk or the charger is still, but you aren't sitting: no reminder, and the 50 minutes start
        // again once it's back on a finger
        if (!wornForNudges()) { inactivity.notWorn(nowUtc()); return }
        // the waking day is everything outside the night, the same day the Activity screen measures
        if (inactivity.shouldNudge(nowUtc(), !inNight())) {
            host.nudge()
            store.log("Nudge: still for 50 minutes")
        }
    }

    /**
     * On a finger, as far as Panko can tell: off the charger, and neither the latest chip temperature (under 30 °C,
     * [panko.core.OffFinger]) nor a newer "no finger" from the ring's light check (firmware 1.215+) says otherwise.
     */
    private fun wornForNudges(): Boolean {
        val s = live.value
        if (s.onCharger) return false
        val t = s.chipTemp
        val tempFresh = t != null && nowUtc() - s.chipTempAtUtc <= NUDGE_TEMP_FRESH_S
        if (s.notWornAtUtc > 0 && (!tempFresh || s.notWornAtUtc >= s.chipTempAtUtc)) return false
        if (tempFresh && t!! * 100 < panko.core.OffFinger.WORN_MIN_CENTI) return false
        return true
    }

    // ---- housekeeping --------------------------------------------------------------------------------

    /**
     * Runs timeouts and periodic work. Returns how long until it wants to run again. Each piece of work is guarded on
     * its own, so one that fails (a full disk, a bug) is logged and the rest still run: a failed sync write must not
     * stop the keep-alive, and a failed reminder check must not stop the heart-rate schedule.
     */
    fun tick(): Long {
        val t = now()
        guarded("sync") {
            if (pager.running) pager.tick(t)?.let { tx(it) }
            if (scheduler.syncing && !pager.running) onSyncFinished()
        }
        guarded("rest blocks") { if (restFetching() && t - restFetchAtMs >= REST_FETCH_QUIET_MS) endRestFetch() } // no answer: the next pass picks it up
        guarded("clock change") {
            if (clockChangePending && !scheduler.syncing && !settling && link.state == RingTransport.State.READY) applyClockChange()
        }
        guarded("readings") { readingsTick(t) }
        if (link.state == RingTransport.State.READY) {
            // the history stream itself keeps the link busy; a keep-alive in the middle could cut it short
            guarded("keep-alive") { if (t - lastTx > KEEPALIVE_MS && !pager.running) tx(Commands.keepAlive()) }
            guarded("periodic sync") { if (t - lastSyncStart > SYNC_EVERY_MS && !scheduler.syncing) startSync(plannedDays()) }
            if (t - lastMinuteCheck > 60_000) {
                lastMinuteCheck = t
                guarded("step totals") { flushTotals() }
                guarded("heart-rate schedule") { checkHrSchedule() }
                guarded("move reminders") { checkInactivity() }
                guarded("clock check") { checkPhoneClock() }
                guarded("sensors") { sensors.everyMinute() }
                guarded("temperature") { checkTemperature(t) }
            }
            if (t - lastHourCheck > 3_600_000L) {
                lastHourCheck = t
                guarded("battery guard") { checkBatteryGuard() }
                guarded("log pruning") { store.prune(keepDays = 30) }
            }
        }
        return if (busy) FAST_TICK_MS else IDLE_TICK_MS
    }

    /** Live readings on every tick: a reading on hold, a workout, a pulse recording, and the spot check's timeouts. */
    private fun readingsTick(t: Long) {
        holdTick(t)
        listenTick(t)
        continuousTick(t)
        workoutTick(t)
        if (pulseRecording) {
            // the recording's own clock ends it; nothing else is guaranteed to
            if (t >= pulseUntilMs) finishSpot()
            // The firmware ends a live reading 22 s after its request was last posted (0x07fc3b90). Posting it again
            // re-stamps that time without restarting the sensor (0x07fc18f0 skips an unchanged request), so the
            // signal runs on unbroken. Found by the 24 Nov firmware review; no new firmware needed.
            else if (t - pulseKeepMs >= PULSE_KEEP_MS) { tx(Commands.heartRateStart()); pulseKeepMs = t }
        }
        if (scheduler.spotTimedOut(t) && !continuePulse()) finishSpot()
        // Firmware V125 lets a live reading run for minutes, for pulse recordings. An ordinary one ends here, where
        // the stock firmware ended it (22 s in, once there is a value); older firmware gets there first by itself.
        else if (scheduler.spot == SessionScheduler.Spot.HEART_RATE && !pulseRecording && spotBest != null &&
            t - spotStartMs >= ORDINARY_SPOT_MS) finishSpot()
    }

    /** Daylight saving or travel: read history on the old clock first, then move the ring's clock. */
    private fun checkPhoneClock() {
        if (clockChangePending || sentOffset == Int.MIN_VALUE) return
        if (zone.rules.getOffset(Instant.ofEpochSecond(nowUtc())).totalSeconds == sentOffset && prefs.ringZoneId == zone.id) return
        clockChangePending = true
        store.log("Phone clock moved: fetching history on the ring's old clock first")
        if (!scheduler.syncing) startSync(plannedDays())
    }

    /**
     * A temperature reading now (Body's "Measure now" and calibration). Not below firmware V120 (no answer) and not on
     * the charger, which warms the chip and would read as a fever.
     */
    fun readTemperature() {
        val version = live.value.firmwareNumber ?: return
        if (version >= 120 && !live.value.onCharger) tx(Commands.chipTemperature())
    }

    /**
     * Every [TEMPERATURE_EVERY_MS] while the ring is worn (not on the charger) and quiet: one chip-temperature read.
     * Only firmware V120 and later answer A0 10; older builds ignore it, so nothing is sent to them.
     */
    private fun checkTemperature(t: Long) {
        val version = live.value.firmwareNumber ?: return
        if (version < 120 || live.value.onCharger || pager.running || scheduler.syncing || pulseRecording) return
        if (t - lastTemperatureAt < TEMPERATURE_EVERY_MS) return
        lastTemperatureAt = t
        tx(Commands.chipTemperature())
    }

    /** The while-idle alarm: the timers may have slept, so re-check the link as well as the periodic work. */
    fun heartbeat(): Long {
        if (link.state == RingTransport.State.DISCONNECTED || link.state == RingTransport.State.IDLE) guarded("heartbeat") { connectIfWanted() }
        return tick()
    }

    // ---- status ----------------------------------------------------------------------------------------

    /** The notification's one line; the host is told only when it actually changes. */
    fun statusText(): String {
        val s = live.value
        val state = when (s.link) {
            RingTransport.State.READY -> "Connected"
            RingTransport.State.CONNECTING, RingTransport.State.DISCOVERING -> "Connecting"
            else -> if (prefs.ringAddress == null && !prefs.demoRing) "No ring chosen" else "Waiting for the ring"
        }
        return state + (s.battery?.let { " · $it%" } ?: "") + (if (s.syncing) " · syncing" else "")
    }

    private fun statusChanged() {
        val text = statusText()
        if (text != lastStatus) { lastStatus = text; host.statusChanged() }
    }
}
