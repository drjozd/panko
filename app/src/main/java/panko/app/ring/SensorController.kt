package panko.app.ring

import panko.app.data.MinuteKind
import panko.core.Commands
import panko.core.PoseEngine
import panko.core.RingEvent
import panko.core.Vec3

/**
 * Everything that uses the ring's accelerometer stream: gestures (pose engine, clench, standby), calibration and
 * overnight motion. Decides when the stream runs and how fast, turns samples into commands, and writes the overnight
 * movement score. Runs on the service's ring thread; talks to the ring and the screens through the functions it's given.
 */
/** The settings the accelerometer side reads. [Prefs] in the app, a plain object in tests. */
interface SensorPrefs {
    var gesturesOn: Boolean
    /** A single knock runs its action (Gestures > Knocks), with pose gestures off. */
    val knockOn: Boolean get() = false
    /** Two quick knocks run their own action. */
    val doubleKnockOn: Boolean get() = false
    /** A knock with the palm up turns gesture control on or off. */
    val palmKnockToggle: Boolean get() = false
    /** Aim and fire: a pose only picks its action, and a knock (or a finger snap) runs it. */
    val knockToConfirm: Boolean get() = false
    val overnightMotion: Boolean
    val streamRate: Int
    val gestureIdleOffMin: Int
    val vibrateOnWake: Boolean
    /** Two knocks within this many ms are a double knock (Gestures › Tuning › Practice can fit it to your hand). */
    val doubleKnockMs: Int get() = SensorController.DOUBLE_KNOCK_MS.toInt()
    /** Roll to adjust ([panko.core.RollDial]): a knock at rest grabs a knob that turning the hand turns. Off by default. */
    val rollDial: Boolean get() = false
    /** What one step of the knob sends now, (up, down), from the current preset; null = nothing to turn. */
    fun dialActions(): Pair<String, String>? = null
    fun action(cmd: PoseEngine.Command): String
    fun applyTo(engine: PoseEngine)
    /** Spells (Gestures › Spells): off by default. With it on, the stream runs at 50 a second while gestures are live. */
    val spellsOn: Boolean get() = false
    fun spellBook(): List<panko.core.SpellEngine.Spell> = emptyList()
    fun flickFitNow(): panko.core.FlickTuner.Fit? = null
}

class SensorController(
    private val prefs: SensorPrefs,
    private val db: SessionStore,
    private val tx: (ByteArray) -> Unit,
    private val live: () -> LiveRing,
    private val publish: ((LiveRing) -> LiveRing) -> Unit,
    private val inNight: () -> Boolean,
    private val onSample: (Vec3) -> Unit,
    private val onCommand: (PoseEngine.Command) -> Unit,
    /** Runs a gesture's action on the main thread (media keys, accessibility). */
    private val runAction: (PoseEngine.Command, String) -> Unit,
    /** A short tap of feedback (gestures started, stopped or resumed). The ring has no motor, so it's the phone's. */
    private val feedback: () -> Unit = {},
    /** Monotonic milliseconds, for intervals (the same clock as the `t` the session passes in). */
    private val now: () -> Long,
    /** Wall-clock milliseconds, only to timestamp the overnight movement score. */
    private val wallMs: () -> Long = System::currentTimeMillis,
    /** Runs a block on the ring thread after a delay (a single knock waits to see if a second one follows). */
    private val later: (Long, () -> Unit) -> Unit = { _, _ -> },
    /** A knock while the ring looked docked: someone has it. */
    private val onHandled: (String) -> Unit = {},
    /** Accelerometer samples (g) from a short look while docked. */
    private val onDockProbe: (List<Vec3>) -> Unit = {},
    /** Runs a spell's action ([SpellCaster]); null = no spells (tests). */
    private val runSpell: ((panko.core.SpellEngine.Spell) -> Unit)? = null,
) : SensorHooks {
    companion object {
        /** Two knocks within this are a double knock. V122 lets knocks through 250 ms apart; older firmware 1 s. */
        const val DOUBLE_KNOCK_MS = 600L
        /** While the ring looks docked, a short look at the accelerometer this often, this long. */
        const val DOCK_PROBE_EVERY_MS = 2 * 60_000L
        const val DOCK_PROBE_MS = 5_000L
        /** A blink: light on this long, and a new one starts this often. */
        const val BLINK_ON_MS = 180L
        const val BLINK_EVERY_MS = 450L
        /** While the knob is held, its timer looks this often (idle and max-hold releases). */
        private const val DIAL_TICK_MS = 500L
        /** The commands a pose aims at in aim-and-fire mode. */
        private val AIM_OF = mapOf(PoseEngine.Pose.LEFT to PoseEngine.Command.LEFT, PoseEngine.Pose.RIGHT to PoseEngine.Command.RIGHT,
            PoseEngine.Pose.UP to PoseEngine.Command.SELECT, PoseEngine.Pose.DOWN to PoseEngine.Command.BACK)
        private val AIMED = AIM_OF.values.toSet()
        /** With gestures off there's no stream, so a knock briefly starts one to see the hand; this long at most. */
        private const val PROBE_MS = 700L
        /** Calibration keeps the stream on while you capture; it stops on its own only if forgotten for this long. */
        private const val CALIBRATION_MAX_MS = 10 * 60_000L
        /** The ring's spell arming is renewed this often while listening (it disarms itself after 10 minutes). */
        private const val RING_REARM_MS = 4 * 60_000L
        /** The ring said it isn't armed though it should be: arm it again after this, doubling up to [RING_REARM_MS]. */
        private const val RING_RETRY_MS = 30_000L
        /** BA replies this soon after arming can still be the ones from before it (BA 02 answers before BA 01 01). */
        private const val RING_REPLY_SETTLE_MS = 3_000L
        /** A second counts as "moving" when the gravity vector moved more than this (g). */
        private const val MOTION_THRESHOLD_G = 0.03
    }

    val engine = PoseEngine()
    /** Grab and dial: held from a knock at rest until the hand comes back level or knocks again. */
    private val dial = panko.core.RollDial()
    private var dialKnockAt = -1L
    /** Counts grabs, so a timer from an earlier grab does nothing. */
    private var dialSeq = 0
    /** Written on the ring thread, read by the screens. */
    /** Calibration or the motion recorder holds the hand: gestures and knocks run nothing. */
    val calibrating: Boolean get() = calibrationOn || recordingMoves
    /** Gestures › Calibrate (or Practice) is capturing. */
    @Volatile private var calibrationOn = false
    private var calibratingSince = 0L
    /** The motion recorder is open; its own flag, so closing it doesn't end a calibration in progress. */
    @Volatile private var recordingMoves = false
    private var recordingSince = 0L
    private var streamOn = false
    override var pulse = false
    override var pulseLine = false
    private var sentPulse = false
    private fun firmwareVersion() = live().firmware?.filter(Char::isDigit)?.takeLast(3)?.toIntOrNull() ?: 0
    /** A docked look in progress until this time, and what it has seen. */
    private var dockProbeUntil = 0L
    private var lastDockProbe = Long.MIN_VALUE / 2
    private val dockSamples = mutableListOf<Vec3>()
    private var sentRate = -1
    private var lastCommandAt = now()
    private var lastClenchAt = 0L
    private var pendingKnockAt = -1L
    /** Reading the hand after a knock (gestures off): the knocks that arrived meanwhile wait here. */
    private var probing = false
    private var probeSeq = 0
    private val probeKnocks = mutableListOf<Long>()
    private var lastAccel: Vec3? = null
    /** The last second of steady readings (0.7–1.35 g), for lining poses up with the hand at rest. */
    private val recent = ArrayDeque<Pair<Long, Vec3>>()
    private var knockSeq = 0
    private var sensorCount = 0
    private var sensorWindowStart = 0L
    private var lastMotionSampleSec = 0L
    private var motionMinute = 0L
    private var motionScore = 0
    private var prevAccel: Vec3? = null

    /** Spells: the flick detector and the sequence matcher, armed only when [spellsArmed]. */
    private val spells: SpellCaster? = runSpell?.let { SpellCaster(it, ::spellLight, db::log) }

    init { prefs.applyTo(engine); engine.startHoldToggles = false; configureSpells() }

    /** Panko firmware 1.214+: the ring finds the moves itself (BA 01 arms it, 06 03 brings them). */
    private fun ringSpells() = firmwareVersion() >= Commands.RING_SPELLS_FROM
    private var ringArmed = false
    private var ringArmedAt = 0L
    /** The thresholds last sent with BA 02 (resent when the fit changes while armed). */
    private var ringFlickCfg: panko.core.FlickDetector.Config? = null
    /** Re-arming after a "not armed" reply waits this long (doubles each time, back to [RING_RETRY_MS] once armed). */
    private var ringRetryMs = RING_RETRY_MS
    private var ringRetryAt = Long.MIN_VALUE / 2

    /** Arms the ring's detector while spells listen (and re-arms it: the ring gives up 10 minutes after the last BA), disarms it after. */
    private fun syncRingSpells(armed: Boolean) {
        val want = armed && ringSpells()
        val t = now()
        if (want && (!ringArmed || t - ringArmedAt >= RING_REARM_MS)) {
            if (!ringArmed) prefs.flickFitNow()?.config?.let { tx(Commands.flickThresholds(it)); ringFlickCfg = it }
            tx(Commands.spellArm(true)); ringArmed = true; ringArmedAt = t
        } else if (!want && ringArmed) {
            tx(Commands.spellArm(false)); ringArmed = false
        }
    }

    private fun configureSpells() {
        val fit = prefs.flickFitNow()
        spells?.configure(prefs.spellBook(), fit, prefs.doubleKnockMs); spells?.reset()
        // a new fit while the ring is armed: its detector takes the new thresholds now, not at the next arming
        val cfg = fit?.config
        if (ringArmed && cfg != null && cfg != ringFlickCfg) { tx(Commands.flickThresholds(cfg)); ringFlickCfg = cfg }
    }

    /**
     * The ring's spell state (BA reply). Armed here but not there (it couldn't read 100 a second, or forgot): arm it
     * again, with a growing pause between tries so a ring that keeps refusing isn't asked in a loop.
     */
    override fun onSpellState(ev: RingEvent.SpellState, t: Long) {
        if (!ringArmed) return
        if (ev.armed) { ringRetryMs = RING_RETRY_MS; return }
        if (t - ringArmedAt < RING_REPLY_SETTLE_MS || t - ringRetryAt < ringRetryMs) return
        db.log("Ring spells: the ring isn't armed, arming again")
        ringRetryAt = t
        ringRetryMs = (ringRetryMs * 2).coerceAtMost(RING_REARM_MS)
        ringArmed = false
        update()
    }

    /**
     * Spells listen only while gesture control is live and nothing else owns the hand: not asleep, calibrating or
     * recording, not on the charger, not at night, not while an override (alarm, call, camera) takes knocks, and only on
     * firmware that streams 50 a second (V117+). Off, the controller works exactly as without spells.
     */
    private fun spellsArmed(): Boolean {
        val sp = spells ?: return false
        return prefs.spellsOn && sp.hasSpells && prefs.gesturesOn && !live().gestureStandby && !calibrating && !live().onCharger &&
            !inNight() && !GestureOverride.active() && engine.calibrated && !knocksLost() && firmwareVersion() >= 117
    }

    /**
     * The smart alarm's window ([panko.app.alarm.WakeAlarm]): stream the accelerometer slowly and keep the minute
     * movement score, as overnight motion does, whatever the night window and that setting say.
     */
    @Volatile var wakeWatch = false
    /** The last knock an override ([GestureOverride]) saw, for telling a double knock. */
    private var lastOverrideKnockAt = -10_000L

    // ---- requests from the service --------------------------------------------------------

    fun setGestures(on: Boolean) {
        dial.release()
        prefs.gesturesOn = on
        reload()
        publish { it.copy(inputOn = false, gestureStandby = false) }
        lastCommandAt = now()
        update()
    }

    fun reload() { configureSpells(); dial.release(); prefs.applyTo(engine); engine.startHoldToggles = knocksLost(); engine.reset(); alignPending = false; publish { it.copy(inputOn = false, alignInfo = "", dialHeld = false) } }

    /**
     * The motion recorder (Gestures › Spells › Record moves): streams at 50 a second like calibration, gestures and
     * knocks run nothing meanwhile. Each call restarts calibration's forget-me timer.
     */
    @Volatile var fastStream = false
        private set
    fun setRecordingMoves(on: Boolean) { fastStream = on; recordingMoves = on; recordingSince = now(); update() }

    /** Calibration streams even with gestures off. Each call (every capture) restarts its forget-me timer. */
    fun setCalibrating(on: Boolean) { calibrationOn = on; calibratingSince = now(); update() }

    /** The first command on every connect: knock reports on, before other commands change the register that
     *  stock firmware stores for 07 01. V122 stores the command's own byte, so there it is always 1. */
    override fun knockReportsOn() { tx(Commands.gestureMode(true)) }

    /** The link dropped: whatever was sent before is gone. */
    override fun onDisconnected() { ringArmed = false; dial.release(); endDial(now()); flushMotion(); probing = false; standbyProbe = false; probeKnocks.clear(); lastAccel = null; recent.clear(); streamOn = false; sentRate = -1; sentPulse = false; pulse = false; pulseLine = false; alignPending = false; engine.setInput(false) }

    /** Starts or stops the stream (and its rate) to match what's wanted right now. */
    override fun update() {
        if (!live().connected) return
        val standby = live().gestureStandby
        val charging = live().onCharger
        // 07 01 is the ring's knock switch. It stays on for the whole connection and Panko ignores knocks nobody
        // listens for: the firmware's 07 handler stores a register that other commands (heart-rate schedule, stream
        // rate…) leave changed, so a 07 00 followed later by 07 01 can store a value that isn't 1, and the ring then
        // never reports a knock again until it restarts (found 20 Nov with knock_matrix.py, phase G). 07 01 is
        // sent first thing on connect, before any other command, by [knockReportsOn].
        engine.startHoldToggles = knocksLost()
        val live = (prefs.gesturesOn && !standby) || calibrating || probing
        // resting gestures need no stream at all: a knock (reported by the ring itself) wakes them
        val background = (prefs.overnightMotion && inNight()) || wakeWatch
        // an override (alarm ringing, a call, the camera) wants to tell palm up from a plain knock: a slow look at the hand
        val overrideLook = GestureOverride.active() && engine.calibrated && !charging
        // On the charger nobody wears the ring, so the background streams pause. Before V119, 50 01 also started the
        // firmware's optical test mode: every LED flashing on each tick until 50 00 or a disconnect, and the
        // scheduled heart-rate readings blocked while it ran. That showed up as LEDs flashing on the charger all night.
        val dockLook = live().docked && now() < dockProbeUntil
        // raw pulse frames ride on the same 0x50 flag (bit 1, firmware V124+); a recording wants movement beside it
        val recording = pulse && firmwareVersion() >= 124
        // the live line of a manual reading wants the pulse frames alone
        val wantPulse = recording || (pulseLine && firmwareVersion() >= 124)
        val want = live || (background && !charging) || dockLook || recording || overrideLook
        // the fast rate only while gestures are live; a pulse recording takes 20 a second; overnight motion about one
        // the motion recorder and armed spells want every reading the ring has: 50 a second (a0 02)
        val armed = spellsArmed()
        if (!armed) spells?.reset()
        // firmware 1.214+ finds the moves on the ring: the stream only needs the hand's pose, at the usual rate
        spells?.ringMoves = ringSpells()
        syncRingSpells(armed)
        val rate = if (live) (if (fastStream || (armed && !ringSpells())) 2 else prefs.streamRate) else if (recording) 1 else 0
        if (want && !streamOn) {
            tx(Commands.sensorStream(true, wantPulse)); sentPulse = wantPulse
            streamOn = true; sensorWindowStart = now(); sensorCount = 0; prevAccel = null
        } else if (!want && streamOn) stop()
        if (wantPulse != sentPulse) { tx(Commands.sensorStream(streamOn, wantPulse)); sentPulse = wantPulse }
        if (streamOn && rate != sentRate) { tx(Commands.streamRate(rate)); sentRate = rate }
        publish { it.copy(streaming = streamOn) }
    }

    override fun stop() {
        lastAccel = null; recent.clear()
        flushMotion()
        if (!streamOn) return
        tx(Commands.streamRate(0)); tx(Commands.sensorStream(false))
        streamOn = false; sentRate = -1; sentPulse = false // 50 00 clears the pulse bit too; update() re-sends it if wanted
        publish { it.copy(streaming = false, sensorHz = 0.0) }
    }

    /** Once a minute: end a forgotten calibration, re-check the stream. Gestures don't fall asleep on their own. */
    override fun everyMinute() {
        val t = now()
        if (calibrationOn && t - calibratingSince > CALIBRATION_MAX_MS) calibrationOn = false
        if (recordingMoves && t - recordingSince > CALIBRATION_MAX_MS) { recordingMoves = false; fastStream = false }
        // before V119, 50 01 also started the optical test mode (every LED flashing): no looks there
        val fw = firmwareVersion()
        if (live().docked && live().connected && fw >= 119 && t - lastDockProbe >= DOCK_PROBE_EVERY_MS) startDockProbe(t)
        update()
    }

    // ---- events from the ring ---------------------------------------------------------------

    override fun onSensor(ev: RingEvent.Sensor, t: Long) {
        // The frame's status byte has a charge bit too, but it doesn't track the 0b flag: trusting both flipped the
        // flag (and the stream) twice a second on the charger (22 Nov). The ring pushes 0b whenever charging changes.
        if (!streamOn) return
        val a = Vec3(ev.ax.toDouble(), ev.ay.toDouble(), ev.az.toDouble())
        if (now() < dockProbeUntil) dockSamples += a
        lastAccel = a
        val g = a.norm()
        if (g in 0.7..1.35) { recent.addLast(t to a); while (recent.isNotEmpty() && t - recent.first().first > 1_000) recent.removeFirst() }
        if (probing) { finishProbe(a); return }
        sensorCount++
        if (t - sensorWindowStart >= 2000) {
            val hz = sensorCount * 1000.0 / (t - sensorWindowStart); sensorCount = 0; sensorWindowStart = t
            publish { it.copy(sensorHz = hz, battery = if (ev.battery in 1..100) ev.battery else it.battery) }
        }
        if (now() >= dockProbeUntil) recordMotion(a, wallMs()) // a look in the case isn't a night's movement
        if (prefs.gesturesOn && live().gestureStandby) { onSample(a); return }
        if (dial.held) { turnDial(a, t); onSample(a); return }
        // while calibrating, the poses you hold (and taps on the phone) mustn't run anything
        if (prefs.gesturesOn && !live().gestureStandby && !calibrating) {
            // gesture control on = live: no separate start step (aim + knock is the lock). Firmware V116/V117 lost
            // knocks: there holding palm up starts and stops.
            if (!engine.inputOn && engine.calibrated && !knocksLost()) { engine.startFromRest(null); alignPending = true }
            if (alignPending && engine.inputOn) alignAtRest()
            val wasOn = engine.inputOn
            val cmds = engine.onSample(a, t)
            if (engine.current != live().pose || wasOn != engine.inputOn) publish { it.copy(pose = engine.current, inputOn = engine.inputOn) }
            // spells: while one is under way (or a quick move is), tilts are its, not the grid's
            val spellBusy = spellsArmed() && spells!!.onSample(a, t, if (g in 0.7..1.35) engine.classify(a) else null)
            // aim and fire: tilting only picks (the grid highlights it); the knock in onClench runs it
            for (c in cmds) if (!(aimAndFire() && c in AIMED) && !spellBusy) dispatch(c, t)
        }
        onSample(a)
    }

    /** Overnight movement score: seconds (one sample each) that moved more than the threshold, per minute (0–60). */
    private fun recordMotion(a: Vec3, t: Long) {
        val sec = t / 1000
        if ((!inNight() && !wakeWatch) || sec == lastMotionSampleSec) return
        lastMotionSampleSec = sec
        val minute = sec / 60 * 60
        if (minute != motionMinute) {
            if (motionMinute != 0L) db.putMinutes(MinuteKind.MOTION, listOf(motionMinute to motionScore))
            motionMinute = minute; motionScore = 0
        }
        prevAccel?.let { if ((a - it).norm() > MOTION_THRESHOLD_G) motionScore++ }
        prevAccel = a
    }

    /** The stream stopped or the link dropped: keep the minute in progress rather than lose it. */
    private fun flushMotion() {
        if (motionMinute != 0L) db.putMinutes(MinuteKind.MOTION, listOf(motionMinute to motionScore))
        motionMinute = 0L; motionScore = 0; prevAccel = null
    }


    /** A move the ring's own detector found (06 03, firmware 1.214+, only while armed). */
    override fun onPrimitive(ev: RingEvent.Primitive, t: Long) {
        db.log("Ring move ${ev.prim}: ${panko.core.FlickDetector.DIR_NAMES.getOrElse(ev.dir) { "?" }}, ${ev.strengthG} g, ${ev.durMs} ms, pose ${ev.pose}")
        if (spellsArmed() && !calibrating) spells?.onRingMove(ev.prim, ev.dir, t)
    }

    override fun onClench(t: Long) {
        if (live().docked) onHandled("knock")
        // an alarm, a call or the camera takes knocks first, with gesture control on or off
        if (overrideKnock(t)) return
        if (calibrating) return
        if (!prefs.gesturesOn) {
            if (!palmToggleReady()) { onKnock(t); return }
            // no stream while gestures are off: start one for a moment to see whether the palm is up
            probeKnocks += t
            if (probing) return
            probing = true
            val seq = ++probeSeq
            update()
            later(PROBE_MS) { if (probing && seq == probeSeq) finishProbe(null) }
            return
        }
        lastClenchAt = t
        if (dial.held) { knockWhileDialing(t); return }
        if (live().gestureStandby) {
            // asleep there's no stream: with the palm-up switch on, look at the hand first (palm up + knock = off)
            if (palmToggleReady()) {
                probeKnocks += t
                if (probing) return
                probing = true; standbyProbe = true
                val seq = ++probeSeq
                update()
                later(PROBE_MS) { if (probing && seq == probeSeq) finishProbe(null) }
                return
            }
            wake(t)
            return
        }
        // spells: a knock that belongs to a spell (or to a flick's jolt) runs no gesture; one at rest waits a moment
        if (spellsArmed()) {
            val sp = spells!!
            when (sp.onKnock(t)) {
                SpellCaster.KnockRoute.TAKEN -> { engine.onClench(t); return }
                SpellCaster.KnockRoute.HOLD -> {
                    // aimed at a tile (tilted and settled): that's tilt + knock, not a flick; it runs at once
                    if (aimAndFire() && engine.inputOn && AIM_OF[engine.current] != null) { liveKnock(t); return }
                    later(SpellCaster.KNOCK_HOLD_MS) { if (sp.claimed(t)) engine.onClench(t) else liveKnock(t) }
                    return
                }
                SpellCaster.KnockRoute.PASS -> {}
            }
        }
        liveKnock(t)
    }

    /** A knock with gesture control live, as it has always been handled (spells aside). */
    private fun liveKnock(t: Long) {
        // The second knock of a double at rest: the first one's jolt is still in the readings, so the hand may read as
        // tilted or palm up for a moment. It was at rest a moment ago; this knock finishes the double whatever it reads.
        if (pendingKnockAt >= 0 && t - pendingKnockAt <= prefs.doubleKnockMs) {
            engine.onClench(t); lastCommandAt = t
            onKnock(t, singleOn = true)
            return
        }
        // palm up and a knock (a finger snap will do) turns gesture control off again
        if (palmToggleReady() && lastAccel?.let { engine.classify(it) } == PoseEngine.Pose.START) {
            setGestures(false); feedback(); blink(2); db.log("Gesture control off: palm up and a knock")
            return
        }
        // the second knock of a double that woke it is ignored
        if (t - lastToggleAt <= DOUBLE_KNOCK_MS) { engine.onClench(t); return }
        val aimed = if (aimAndFire() && engine.inputOn) AIM_OF[engine.current] else null
        engine.onClench(t)   // blanks pose changes for a moment: the knock jolts the hand
        if (aimed != null) {
            pendingKnockAt = -1; knockSeq++   // an aimed knock cancels a pending knock at rest
            dispatch(aimed, t); return
        }
        restKnock(t)

    }

    /**
     * Offers a knock to [GestureOverride]: palm up (when calibrated and the hand was seen), a second knock soon after
     * the last one, or a plain knock. Handlers run on the ring thread and post their own work. True if one took it.
     */
    private fun overrideKnock(t: Long): Boolean {
        if (!GestureOverride.active()) return false
        val double = t - lastOverrideKnockAt <= prefs.doubleKnockMs
        lastOverrideKnockAt = t
        // a steady reading from just before the knock (the knock itself jolts the hand), else the last one
        val hand = recent.lastOrNull { it.first < t - 100 }?.second ?: lastAccel
        val palm = engine.calibrated && hand != null && engine.classify(hand) == PoseEngine.Pose.START
        val kind = when { palm -> GestureOverride.Kind.PALM_KNOCK; double -> GestureOverride.Kind.DOUBLE_KNOCK; else -> GestureOverride.Kind.KNOCK }
        val taken = try { GestureOverride.dispatch(kind) } catch (e: Exception) { db.log("Knock override failed: ${e.message}"); false }
        if (taken) { pendingKnockAt = -1; knockSeq++ }
        return taken
    }

    private var lastToggleAt = -10_000L
    private var standbyProbe = false
    /** Gestures went live without a steady reading at rest: line the poses up as soon as one arrives. */
    private var alignPending = false

    /** Asleep: a knock wakes gestures. */
    private fun wake(t: Long) {
        publish { it.copy(gestureStandby = false) }
        engine.forgetPose()   // the pose from before sleeping is stale
        startListening(t); update()   // buzzes when "Vibrate when gestures wake" is on
        db.log("Gestures woken by a knock")
    }

    /**
     * Gesture control on, nothing aimed: a knock with the hand at rest runs the knock action (play/pause out of the
     * box), whatever the Knock switch says; with double knock on, two run the double-knock action. A knock while
     * tilted (too quick to aim) is ignored.
     */
    private fun restKnock(t: Long) {
        val now = lastAccel?.let { engine.classify(it) }
        if (now != null && now != PoseEngine.Pose.NEUTRAL) return
        lastCommandAt = t
        if (grabDial(t)) return
        onKnock(t, singleOn = true)
    }

    /**
     * Roll to adjust: a knock with the hand level grabs the knob at the hand's roll now. The knock's own action
     * waits until it's clear no roll follows ([panko.core.RollDial.decideMs]); a second knock soon after is a double.
     */
    private fun grabDial(t: Long): Boolean {
        if (!prefs.rollDial || !engine.calibrated || knocksLost() || prefs.dialActions() == null) return false
        if (pendingKnockAt >= 0 && t - pendingKnockAt <= prefs.doubleKnockMs) return false
        val hand = recent.lastOrNull { it.first < t - 100 }?.second ?: lastAccel ?: return false
        dial.grab(hand, engine.session[PoseEngine.Pose.RIGHT], t)
        dialKnockAt = t
        blink(1)
        publish { it.copy(dialHeld = true) }
        // the knock's own action runs when the decide window ends, even if samples stall or are all movement
        val seq = ++dialSeq
        later(dial.decideMs) { tickDial(seq) }
        return true
    }

    /** The knob's timer: decide window, idle and max hold, without waiting for a sample. Re-arms while held. */
    private fun tickDial(seq: Int) {
        if (seq != dialSeq || !dial.held) return
        handleDial(dial.tick(now()), now())
        if (dial.held) later(DIAL_TICK_MS) { tickDial(seq) }
    }

    private fun turnDial(a: Vec3, t: Long) = handleDial(dial.onSample(a, t), t)

    private fun handleDial(out: panko.core.RollDial.Out, t: Long) {
        if (out.steps != 0) {
            val (up, down) = prefs.dialActions() ?: (Actions.NONE to Actions.NONE)
            val id = if (out.steps > 0) up else down
            val cmd = if (out.steps > 0) PoseEngine.Command.RIGHT else PoseEngine.Command.LEFT
            if (id != Actions.NONE) repeat(kotlin.math.abs(out.steps)) { runAction(cmd, id) }
            lastCommandAt = t
        }
        when (out.released) {
            null -> {}
            panko.core.RollDial.Release.UNUSED -> { endDial(t); knock(PoseEngine.Command.CLICK) }   // just a knock after all
            else -> { endDial(t); db.log("Roll knob released (${dial.stepsSent} steps)") }
        }
    }

    /** A knock while the knob is held: a quick second knock before any roll is a double; otherwise it lets go. */
    private fun knockWhileDialing(t: Long) {
        val unused = dial.stepsSent == 0
        val first = dialKnockAt
        dial.release(); endDial(t)
        if (!unused) return
        if (prefs.doubleKnockOn && t - first <= prefs.doubleKnockMs) { knock(PoseEngine.Command.DOUBLE_KNOCK); return }
        // not a double: the first knock was a plain knock, and this one is a knock of its own
        knock(PoseEngine.Command.CLICK)
        restKnock(t)
    }

    private fun endDial(t: Long) {
        engine.onClench(t)   // the hand may still be rolled: no tilt fires for a moment
        dialKnockAt = -1L
        publish { it.copy(dialHeld = false) }
    }

    private fun startListening(t: Long) {
        // line the poses up with the hand at rest, from steady readings just before the knock (the knock itself jolts)
        val before = recent.filter { it.first < t - 100 }.map { it.second }.filter { engine.classify(it) == PoseEngine.Pose.NEUTRAL }
        val rest = if (before.isEmpty()) null else before.reduce { acc, v -> acc + v } * (1.0 / before.size)
        engine.startFromRest(rest)
        alignPending = rest == null
        lastToggleAt = t
        dispatch(PoseEngine.Command.INPUT_ON, t)
    }

    /** Not on the charger or at night: a bump with the hand (or the cradle) upturned mustn't switch gestures on. */
    private fun palmToggleReady() = prefs.palmKnockToggle && engine.calibrated && !live().onCharger && !inNight()

    /** Firmware V116/V117 lost knocks: there tilts fire on their own and holding palm up starts and stops, as before. */
    private fun knocksLost(): Boolean = live().firmware?.filter(Char::isDigit)?.takeLast(3)?.toIntOrNull() in 116..117

    /**
     * The ring's red light, [times] short flashes: once for gesture control on, twice for off. Firmware V123 adds
     * A0 31 / A0 30 (the charger light on and off); older firmware has no way to light it without a measurement.
     */
    private fun blink(times: Int) {
        val version = live().firmware?.filter(Char::isDigit)?.takeLast(3)?.toIntOrNull() ?: return
        if (version < 123 || live().onCharger) return
        for (i in 0 until times) {
            later(i * BLINK_EVERY_MS) { tx(Commands.light(true)) }
            later(i * BLINK_EVERY_MS + BLINK_ON_MS) { tx(Commands.light(false)) }
        }
    }

    private fun aimAndFire(): Boolean = prefs.knockToConfirm && !knocksLost()

    /** A spell's steps on the red light (firmware V123+, A0 31/30): a short flash per step, three quick on cast, one long on a miss. */
    private fun spellLight(kind: SpellCaster.Light) {
        if (firmwareVersion() < 123 || live().onCharger) return
        val (times, onMs, everyMs) = when (kind) {
            SpellCaster.Light.STEP -> Triple(1, 120L, 0L)
            SpellCaster.Light.FIRED -> Triple(3, 90L, 200L)
            SpellCaster.Light.FAILED -> Triple(1, 700L, 0L)
        }
        for (i in 0 until times) {
            later(i * everyMs) { tx(Commands.light(true)) }
            later(i * everyMs + onMs) { tx(Commands.light(false)) }
        }
    }

    /**
     * The hand after a knock. Gesture control off: palm up turns it on; anything else is a plain knock. Resting:
     * palm up turns gesture control off; anything else wakes it.
     */
    private fun finishProbe(a: Vec3?) {
        probing = false
        val knocks = probeKnocks.toList(); probeKnocks.clear()
        if (standbyProbe) {
            standbyProbe = false
            if (a != null && engine.classify(a) == PoseEngine.Pose.START) {
                setGestures(false); feedback(); blink(2); db.log("Gesture control off: palm up and a knock")
            } else wake(knocks.firstOrNull() ?: now())
            return
        }
        if (a != null && engine.classify(a) == PoseEngine.Pose.START) {
            setGestures(true); feedback(); blink(1); db.log("Gesture control on: palm up and a knock")
            return
        }
        update()
        for (k in knocks) onKnock(k)
    }

    /**
     * Knocks with pose gestures off, each behind its own toggle. With double knock on, a single knock waits
     * [DOUBLE_KNOCK_MS] to see whether a second follows, so one double knock never also runs the single action.
     */
    private fun startDockProbe(t: Long) {
        lastDockProbe = t; dockProbeUntil = t + DOCK_PROBE_MS; dockSamples.clear()
        later(DOCK_PROBE_MS + 200) {
            dockProbeUntil = 0L
            val seen = dockSamples.toList(); dockSamples.clear()
            onDockProbe(seen)
            update()
        }
    }

    private fun onKnock(t: Long, singleOn: Boolean = prefs.knockOn) {
        if (!singleOn && !prefs.doubleKnockOn) return
        if (!prefs.doubleKnockOn) { knock(PoseEngine.Command.CLICK); return }
        if (pendingKnockAt >= 0 && t - pendingKnockAt <= prefs.doubleKnockMs) {
            pendingKnockAt = -1; knockSeq++
            knock(PoseEngine.Command.DOUBLE_KNOCK)
            return
        }
        pendingKnockAt = t
        val seq = ++knockSeq
        later(prefs.doubleKnockMs.toLong()) {
            if (seq == knockSeq && pendingKnockAt >= 0) {
                pendingKnockAt = -1
                if (singleOn) knock(PoseEngine.Command.CLICK)
            }
        }
    }

    private fun knock(c: PoseEngine.Command) {
        val id = prefs.action(c)
        if (id != panko.app.ring.Actions.NONE) runAction(c, id)
        publish { it.copy(lastCommand = c) }
        db.log(if (c == PoseEngine.Command.DOUBLE_KNOCK) "Ring double knock" else "Ring knock")
    }

    /**
     * Lines the poses up with the hand at rest, from steady readings (the last second, all at rest, all within 0.08 g of
     * their average), so a ring that has turned on the finger still reads the same tilts. Waits until there are some.
     */
    private fun alignAtRest() {
        val readings = recent.map { it.second }
        if (readings.size < (if (prefs.streamRate == 0) 1 else 3)) return
        if (readings.any { engine.classify(it) != PoseEngine.Pose.NEUTRAL }) return
        val avg = readings.reduce { acc, v -> acc + v } * (1.0 / readings.size)
        if (readings.any { (it - avg).norm() > 0.08 }) return
        engine.startFromRest(avg)
        alignPending = false
        publish { it.copy(alignInfo = alignNote()) }
    }

    private fun alignNote(): String = engine.lastAlignDeg?.let { d ->
        if (engine.lastAlignRefused) "Ring rotated ${d.toInt()}° since calibration: too far, recalibrate" else "Aligned by ${d.toInt()}°"
    } ?: ""

    private fun dispatch(c: PoseEngine.Command, t: Long) {
        lastCommandAt = t
        val align = if (c == PoseEngine.Command.INPUT_ON) alignNote() else live().alignInfo
        publish { it.copy(inputOn = engine.inputOn, lastCommand = c, alignInfo = align) }
        when (c) {
            PoseEngine.Command.INPUT_ON, PoseEngine.Command.INPUT_OFF -> if (prefs.vibrateOnWake) feedback()
            else -> runAction(c, prefs.action(c))
        }
        onCommand(c)
    }
}
