package panko.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.app.data.DailyTotals
import panko.app.data.MinuteKind
import panko.app.data.Reading
import panko.app.data.ReadingKind
import panko.app.data.Tag
import panko.app.ring.LiveRing
import panko.app.ring.RingTransport
import panko.app.ring.SensorController
import panko.app.ring.SensorPrefs
import panko.app.ring.SessionStore
import panko.core.Bytes
import panko.core.PoseEngine
import panko.core.RingEvent
import java.time.LocalDate

/** The accelerometer side on its own: when the stream runs, resting and waking gestures, and the overnight score. */
class SensorControllerTest {
    private class Prefs : SensorPrefs {
        override var gesturesOn = false
        override var knockOn = false
        override var doubleKnockOn = false
        override var palmKnockToggle = false
        override var knockToConfirm = false
        override var overnightMotion = false
        override val streamRate = 1
        override val gestureIdleOffMin = 15
        override val vibrateOnWake = true
        override fun action(cmd: PoseEngine.Command) = "media_play_pause"
        /** A simple calibration: rest is palm down, palm up is upside down, the rest point sideways. */
        override fun applyTo(engine: PoseEngine) {
            engine.calibration = mapOf(
                PoseEngine.Pose.NEUTRAL to panko.core.Vec3(0.0, 0.0, 1.0), PoseEngine.Pose.START to panko.core.Vec3(0.0, 0.0, -1.0),
                PoseEngine.Pose.LEFT to panko.core.Vec3(-1.0, 0.0, 0.0), PoseEngine.Pose.RIGHT to panko.core.Vec3(1.0, 0.0, 0.0),
                PoseEngine.Pose.UP to panko.core.Vec3(0.0, 1.0, 0.0), PoseEngine.Pose.DOWN to panko.core.Vec3(0.0, -1.0, 0.0))
        }
    }

    private class Store : SessionStore {
        val logs = mutableListOf<String>()
        val minutes = HashMap<Long, Int>()
        override fun log(msg: String) { logs += msg }
        override fun raw(dir: String, hex: String, tMs: Long) {}
        override fun putMinutes(kind: MinuteKind, values: List<Pair<Long, Int>>) { if (kind == MinuteKind.MOTION) minutes.putAll(values) }
        override fun putReading(kind: ReadingKind, tUtc: Long, v1: Int, v2: Int?, v3: Int?, note: String?) {}
        override fun putDaily(day: LocalDate, tUtc: Long, totals: DailyTotals) {}
        override fun prune(keepDays: Int) {}
        override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long) = emptyMap<Long, Int>()
        override fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int) = emptyList<Reading>()
        override fun latest(kind: ReadingKind): Reading? = null
        override fun dailyTotals(day: LocalDate): DailyTotals? = null
        override fun tags(from: LocalDate, toInclusive: LocalDate) = emptyList<Tag>()
        override val historyCompleteUtc = 0L
    }

    private inner class Rig(night: Boolean = false) {
        var elapsed = 0L
        var wall = 1_793_000_000_000L
        val prefs = Prefs()
        val store = Store()
        val sent = mutableListOf<ByteArray>()
        var taps = 0
        val ran = mutableListOf<PoseEngine.Command>()
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        /** Runs every delayed block that's due by now. */
        fun tick() { val due = timers.filter { it.first <= elapsed }; timers.removeAll(due); due.forEach { it.second() } }
        val live = MutableStateFlow(LiveRing(link = RingTransport.State.READY))
        val sensors = SensorController(prefs, store, { sent += it }, { live.value }, { f -> live.update(f) }, { night },
            onSample = {}, onCommand = {}, runAction = { c, _ -> ran += c }, feedback = { taps++ }, now = { elapsed }, wallMs = { wall },
            later = { ms, f -> timers += (elapsed + ms) to f })
        fun cmds() = sent.map { Bytes.u8(it, 0) to Bytes.u8(it, 1) }
        fun sample(x: Double, y: Double, z: Double, charging: Boolean = false) = sensors.onSensor(
            RingEvent.Sensor(x.toFloat(), y.toFloat(), z.toFloat(), 0, 80, 0, charging), elapsed)
    }

    @Test fun knocksDoNothingWhileTheirSwitchesAreOff() {
        val r = Rig()
        r.sensors.knockReportsOn() // the ring reports every knock; the app ignores the ones nobody listens for
        r.sensors.update()
        r.sensors.onClench(r.elapsed)
        r.elapsed += 1_000; r.tick()
        assertTrue(r.ran.isEmpty())
    }

    @Test fun aKnockRunsAtOnceWhenDoubleKnockIsOff() {
        val r = Rig()
        r.prefs.knockOn = true
        r.sensors.knockReportsOn()
        r.sensors.update()
        assertTrue(r.cmds().contains(0x07 to 1))
        r.sensors.onClench(r.elapsed)
        assertEquals(listOf(PoseEngine.Command.CLICK), r.ran)
    }

    @Test fun knockReportsAreNeverSwitchedOff() {
        // 07 00 then 07 01 can leave the firmware's knock switch at a value other than 1, and knocks die until the
        // ring restarts (knock_matrix.py, 20 Nov): Panko turns them on once and filters knocks itself.
        val r = Rig()
        r.sensors.knockReportsOn()
        r.prefs.knockOn = true; r.sensors.update()
        r.prefs.knockOn = false; r.prefs.gesturesOn = false; r.prefs.palmKnockToggle = false; r.sensors.update()
        r.prefs.knockOn = true; r.sensors.update()
        assertFalse(r.cmds().contains(0x07 to 0))
        assertEquals(1, r.cmds().count { it == (0x07 to 1) })
    }

    @Test fun aDoubleKnockRunsOnlyItsOwnAction() {
        val r = Rig()
        r.prefs.knockOn = true; r.prefs.doubleKnockOn = true
        r.sensors.onClench(r.elapsed)
        r.elapsed += 300
        r.sensors.onClench(r.elapsed)
        r.elapsed += 1_000; r.tick()
        assertEquals(listOf(PoseEngine.Command.DOUBLE_KNOCK), r.ran)
    }

    @Test fun aLoneKnockWaitsForTheDoubleKnockWindowThenRuns() {
        val r = Rig()
        r.prefs.knockOn = true; r.prefs.doubleKnockOn = true
        r.sensors.onClench(r.elapsed)
        assertTrue(r.ran.isEmpty())
        r.elapsed += 700; r.tick()
        assertEquals(listOf(PoseEngine.Command.CLICK), r.ran)
    }

    @Test fun knocksTooFarApartAreTwoSingles() {
        val r = Rig()
        r.prefs.knockOn = true; r.prefs.doubleKnockOn = true
        r.sensors.onClench(r.elapsed); r.elapsed += 700; r.tick()
        r.sensors.onClench(r.elapsed); r.elapsed += 700; r.tick()
        assertEquals(listOf(PoseEngine.Command.CLICK, PoseEngine.Command.CLICK), r.ran)
    }

    @Test fun palmUpAndAKnockTurnsGesturesOnThenOff() {
        val r = Rig()
        r.prefs.palmKnockToggle = true
        r.sensors.knockReportsOn()
        r.sensors.update()
        assertTrue("knock reports on, so the combo can be heard", r.cmds().contains(0x07 to 1))
        r.sensors.onClench(r.elapsed)
        assertTrue("a short stream to see the hand", r.cmds().contains(0x50 to 1))
        r.sample(0.0, 0.0, -1.0) // palm up
        assertTrue(r.prefs.gesturesOn)
        r.elapsed += 2_000
        r.sample(0.0, 0.0, -1.0)
        r.sensors.onClench(r.elapsed)
        assertFalse(r.prefs.gesturesOn)
        assertEquals(2, r.taps)
    }

    @Test fun aKnockWithThePalmDownIsAnOrdinaryKnock() {
        val r = Rig()
        r.prefs.palmKnockToggle = true; r.prefs.knockOn = true
        r.sensors.onClench(r.elapsed)
        r.sample(0.0, 0.0, 1.0) // palm down, at rest
        assertFalse(r.prefs.gesturesOn)
        assertEquals(listOf(PoseEngine.Command.CLICK), r.ran)
        assertTrue("the short stream stops again", r.cmds().contains(0x50 to 0))
    }

    @Test fun aimAndFireATiltOnlyRunsOnAKnock() {
        val r = Rig()
        r.prefs.knockToConfirm = true
        r.sensors.setGestures(true)
        // live straight away: no knock needed to start
        repeat(4) { r.sample(0.0, 0.0, 1.0); r.elapsed += 100 }
        assertTrue(r.sensors.engine.inputOn)
        // tilt right and hold: aimed, nothing runs
        repeat(6) { r.sample(1.0, 0.0, 0.0); r.elapsed += 100 }
        assertTrue(r.ran.none { it == PoseEngine.Command.RIGHT })
        r.sensors.onClench(r.elapsed)
        assertEquals(PoseEngine.Command.RIGHT, r.ran.last())
    }

    @Test fun aDoubleKnockDuringTheHandCheckIsStillADoubleKnock() {
        val r = Rig()
        r.prefs.palmKnockToggle = true; r.prefs.knockOn = true; r.prefs.doubleKnockOn = true
        r.sensors.onClench(r.elapsed)
        r.elapsed += 300
        r.sensors.onClench(r.elapsed)       // still waiting for the first reading
        r.sample(0.0, 0.0, 1.0)             // palm down
        r.elapsed += 1_000; r.tick()
        assertEquals(listOf(PoseEngine.Command.DOUBLE_KNOCK), r.ran)
        assertFalse(r.prefs.gesturesOn)
    }

    @Test fun palmUpAndAKnockIsIgnoredOnTheCharger() {
        val r = Rig()
        r.prefs.palmKnockToggle = true
        r.live.value = r.live.value.copy(charging = true)
        r.sensors.onClench(r.elapsed)
        r.sample(0.0, 0.0, -1.0, charging = true)
        assertFalse(r.prefs.gesturesOn)
    }

    @Test fun gesturesOnStartsTheStreamAndOffStopsIt() {
        val r = Rig()
        r.sensors.setGestures(true)
        assertTrue(r.cmds().contains(0x50 to 1))
        assertTrue(r.live.value.streaming)
        r.sent.clear()
        r.sensors.setGestures(false)
        assertTrue(r.cmds().contains(0x50 to 0))
        assertFalse(r.live.value.streaming)
    }



    @Test fun palmUpAloneDoesNothing() {
        val r = Rig()
        r.sensors.setGestures(true)
        repeat(20) { r.sample(0.0, 0.0, -1.0); r.elapsed += 100 }
        assertTrue(r.ran.isEmpty())
        assertTrue(r.prefs.gesturesOn)
    }

    /** Aim + knock is the lock: a knock with the hand at rest is play/pause, not a start/stop switch. */
    @Test fun aKnockAtRestRunsTheKnockActionAndStaysOn() {
        val r = Rig()
        r.sensors.setGestures(true)   // the Knock switch is off: with gesture control on, a knock at rest still runs
        repeat(4) { r.sample(0.0, 0.0, 1.0); r.elapsed += 100 }
        r.sensors.onClench(r.elapsed)
        r.elapsed += 2_000
        r.sensors.onClench(r.elapsed)
        assertEquals(listOf(PoseEngine.Command.CLICK, PoseEngine.Command.CLICK), r.ran)
        assertTrue(r.sensors.engine.inputOn)
    }

    @Test fun aKnockWhileTiltedButNotAimedIsIgnored() {
        val r = Rig()
        r.prefs.knockToConfirm = true
        r.sensors.setGestures(true)
        repeat(4) { r.sample(0.0, 0.0, 1.0); r.elapsed += 100 }
        r.sample(1.0, 0.0, 0.0)          // tilting, not settled yet: nothing aimed
        r.sensors.onClench(r.elapsed)
        r.elapsed += 1_000; r.tick()
        assertTrue(r.ran.isEmpty())
    }

    @Test fun aDoubleKnockAtRestRunsItsActionAndStaysOn() {
        val r = Rig()
        r.prefs.doubleKnockOn = true
        r.sensors.setGestures(true)
        repeat(4) { r.sample(0.0, 0.0, 1.0); r.elapsed += 100 }
        r.sensors.onClench(r.elapsed); r.elapsed += 300
        r.sensors.onClench(r.elapsed); r.elapsed += 1_000; r.tick()
        assertEquals(listOf(PoseEngine.Command.DOUBLE_KNOCK), r.ran)
        assertTrue(r.sensors.engine.inputOn)
    }

    /** The first knock jolts the hand: a tilted or palm-up reading between the two knocks must not lose the second (found by review). */
    @Test fun aDoubleKnockAtRestSurvivesTheJoltOfTheFirst() {
        for (jolt in listOf(Triple(1.0, 0.0, 0.0), Triple(0.0, 0.0, -1.0), Triple(0.0, 1.0, 0.0))) {
            val r = Rig()
            r.prefs.doubleKnockOn = true; r.prefs.knockToConfirm = true; r.prefs.palmKnockToggle = true
            r.sensors.setGestures(true)
            repeat(4) { r.sample(0.0, 0.0, 1.0); r.elapsed += 100 }
            r.sensors.onClench(r.elapsed); r.elapsed += 150
            r.sample(jolt.first, jolt.second, jolt.third); r.elapsed += 150
            r.sensors.onClench(r.elapsed); r.elapsed += 1_000; r.tick()
            assertEquals("jolt $jolt", listOf(PoseEngine.Command.DOUBLE_KNOCK), r.ran)
            assertTrue("gesture control stays on after jolt $jolt", r.prefs.gesturesOn)
        }
    }

    /** The minute in progress when the link drops is kept, not lost. */
    @Test fun overnightMotionIsScoredAndFlushedWhenTheLinkDrops() {
        val r = Rig(night = true)
        r.prefs.overnightMotion = true
        r.sensors.update()
        assertTrue(r.live.value.streaming)
        for (i in 0 until 20) { r.wall += 1000; r.elapsed += 1000; r.sample(if (i % 2 == 0) 0.0 else 0.2, 0.0, 1.0) }
        r.sensors.onDisconnected()
        assertEquals(1, r.store.minutes.size)
        assertTrue("moved most seconds: ${r.store.minutes.values}", r.store.minutes.values.single() >= 15)
    }

    /** On the charger nobody wears the ring: overnight motion doesn't start, and stops when charging begins. */
    @Test fun overnightMotionPausesOnTheCharger() {
        val r = Rig(night = true)
        r.prefs.overnightMotion = true
        r.live.update { it.copy(charging = true) }
        r.sensors.update()
        assertFalse("no stream while charging", r.live.value.streaming)
        assertTrue(r.cmds().none { it == (0x50 to 1) })
        r.live.update { it.copy(charging = false) }
        r.sensors.update()
        assertTrue("off the charger: stream back on", r.live.value.streaming)
        r.sent.clear()
        // the frame's charge bit doesn't decide: trusting it flipped the flag and the stream twice a second (22 Nov)
        r.sample(0.0, 0.0, 1.0, charging = true)
        assertFalse(r.live.value.charging)
        assertTrue(r.live.value.streaming)
        assertTrue(r.sent.isEmpty())
    }

    /** V124: the raw pulse bit rides on the stream flag, and a recording turns the accelerometer on beside it at 20 a second. */
    @Test fun pulseBitRidesOnTheStreamFlag() {
        val r = Rig()
        fun flags() = r.sent.filter { (it[0].toInt() and 0xff) == 0x50 }.map { it[1].toInt() }
        fun rates() = r.sent.filter { (it[0].toInt() and 0xff) == 0xa0 }.map { it[1].toInt() }
        r.sensors.pulse = true; r.sensors.update()
        assertTrue("stock firmware: no pulse bit, no stream", flags().isEmpty())
        r.live.update { it.copy(firmware = "000A002BV124") }
        r.sent.clear(); r.sensors.update()
        assertEquals("both bits", listOf(3), flags()); assertEquals(listOf(1), rates())
        r.sensors.pulse = false; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(0), flags())
        // gestures already streaming: the bit is added and taken away without touching the stream
        r.prefs.gesturesOn = true; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(1), flags())
        r.sensors.pulse = true; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(3), flags())
        r.sensors.pulse = false; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(1), flags())
    }

    /** The live line of a manual reading: the pulse bit alone, no accelerometer stream and no rate change with it. */
    @Test fun pulseLineAsksForThePulseBitAlone() {
        val r = Rig()
        fun flags() = r.sent.filter { (it[0].toInt() and 0xff) == 0x50 }.map { it[1].toInt() }
        fun rates() = r.sent.filter { (it[0].toInt() and 0xff) == 0xa0 }.map { it[1].toInt() }
        r.sensors.pulseLine = true; r.sensors.update()
        assertTrue("stock firmware: nothing sent", flags().isEmpty())
        r.live.update { it.copy(firmware = "00010058V205") }
        r.sent.clear(); r.sensors.update()
        assertEquals("pulse bit only", listOf(2), flags()); assertTrue("no rate change: ${rates()}", rates().isEmpty())
        r.sensors.pulseLine = false; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(0), flags())
        // gestures already streaming: the bit rides along and leaves the stream as it was
        r.prefs.gesturesOn = true; r.sent.clear(); r.sensors.update()
        r.sensors.pulseLine = true; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(3), flags())
        r.sensors.pulseLine = false; r.sent.clear(); r.sensors.update()
        assertEquals(listOf(1), flags())
    }

    /** Charged and in the case: every couple of minutes a 5-second look at the accelerometer, then the stream stops. */
    @Test fun aDockedRingIsLookedAtNowAndThen() {
        val r = Rig()
        val looks = mutableListOf<List<panko.core.Vec3>>()
        var handled = ""
        val sensors = SensorController(r.prefs, r.store, { r.sent += it }, { r.live.value }, { f -> r.live.update(f) }, { false },
            onSample = {}, onCommand = {}, runAction = { _, _ -> }, now = { r.elapsed },
            later = { ms, f -> r.timers += (r.elapsed + ms) to f }, onHandled = { handled = it }, onDockProbe = { looks += it })
        r.live.update { it.copy(docked = true, battery = 100, firmware = "V123") }
        sensors.update()
        assertFalse(r.live.value.streaming)
        sensors.everyMinute()
        assertTrue("look started", r.live.value.streaming)
        repeat(5) { r.elapsed += 900; sensors.onSensor(RingEvent.Sensor(0f, 0f, 1f, 0, 100, 0), r.elapsed) }
        r.elapsed += 800; r.tick()
        assertEquals(5, looks.single().size)
        assertFalse("look over", r.live.value.streaming)
        r.elapsed += 60_000; sensors.everyMinute()
        assertFalse("not again for two minutes", r.live.value.streaming)
        r.elapsed += 60_000; sensors.everyMinute()
        assertTrue(r.live.value.streaming)
        sensors.onClench(r.elapsed)
        assertEquals("knock", handled)
    }


    /** Gestures switched on palm up: the poses line up as soon as the hand settles at rest. */
    @Test fun gesturesLineUpOnceTheHandRests() {
        val r = Rig()
        r.sensors.setGestures(true)
        repeat(3) { r.sample(0.0, 0.0, -1.0); r.elapsed += 100 }   // palm up: nothing to line up with yet
        assertTrue(r.sensors.engine.inputOn)
        assertEquals("", r.live.value.alignInfo)
        r.elapsed += 1_100
        repeat(5) { r.sample(0.02, 0.0, 1.0); r.elapsed += 100 }
        assertTrue(r.live.value.alignInfo, r.live.value.alignInfo.startsWith("Aligned"))
    }

    @Test fun calibratingRunsNothing() {
        val r = Rig()
        r.prefs.knockToConfirm = false
        r.sensors.setGestures(true)
        r.sensors.setCalibrating(true)
        repeat(10) { r.sample(1.0, 0.0, 0.0); r.elapsed += 100 }
        r.sensors.onClench(r.elapsed); r.elapsed += 1_000; r.tick()
        assertTrue(r.ran.isEmpty())
    }

    /** No automatic sleep: gestures stay live (and streaming) however long they sit unused. */
    @Test fun gesturesNeverFallAsleep() {
        val r = Rig()
        r.sensors.setGestures(true)
        repeat(60) { r.elapsed += 60_000L; r.sensors.everyMinute() }
        assertFalse(r.live.value.gestureStandby)
        assertTrue(r.live.value.streaming)
    }

    /** V123+: palm up + knock flashes the ring's light once for on and twice for off; older firmware is left alone. */
    @Test fun palmToggleBlinksOnceForOnTwiceForOff() {
        val r = Rig()
        r.live.value = r.live.value.copy(firmware = "000A002BV123")
        r.prefs.palmKnockToggle = true
        r.sensors.knockReportsOn(); r.sensors.update()
        r.sensors.onClench(r.elapsed)
        r.sample(0.0, 0.0, -1.0)            // palm up: on
        r.elapsed += 2_000; r.tick()
        assertEquals(1, r.cmds().count { it == (0xa0 to 0x31) })
        assertEquals(1, r.cmds().count { it == (0xa0 to 0x30) })
        r.sample(0.0, 0.0, -1.0)
        r.sensors.onClench(r.elapsed)       // palm up again: off
        r.elapsed += 2_000; r.tick()
        assertEquals(3, r.cmds().count { it == (0xa0 to 0x31) })
        assertEquals(3, r.cmds().count { it == (0xa0 to 0x30) })
    }

    @Test fun olderFirmwareNeverGetsTheLightCommand() {
        val r = Rig()
        r.live.value = r.live.value.copy(firmware = "000A002BV122")
        r.prefs.palmKnockToggle = true
        r.sensors.onClench(r.elapsed)
        r.sample(0.0, 0.0, -1.0)
        r.elapsed += 2_000; r.tick()
        assertTrue(r.prefs.gesturesOn)
        assertTrue(r.cmds().none { it.first == 0xa0 && it.second >= 0x30 })
    }
}
