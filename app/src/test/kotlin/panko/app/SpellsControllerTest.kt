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
import panko.core.FlickDetector
import panko.core.FlickTuner
import panko.core.MotionLabel
import panko.core.PoseEngine
import panko.core.RingEvent
import panko.core.SpellEngine
import panko.core.Vec3
import java.time.LocalDate

/** Spells inside the sensor controller: off changes nothing; armed, a snap casts and its jolt runs no knock. */
class SpellsControllerTest {
    private class Prefs : SensorPrefs {
        override var gesturesOn = true
        override var overnightMotion = false
        override val streamRate = 1
        override val gestureIdleOffMin = 15
        override val vibrateOnWake = false
        override var spellsOn = false
        var book = listOf(SpellEngine.Spell("snap", "Play or pause", listOf(SpellEngine.Step.SNAP), "media_play_pause", enabled = true))
        var fit: FlickTuner.Fit? = FlickTuner.Fit(FlickDetector.Config(), emptyMap(),
            mapOf(MotionLabel.SNAP to FlickTuner.LabelStats(MotionLabel.SNAP, 20, 20, mapOf("snap" to 20))))
        override fun spellBook() = book
        override fun flickFitNow() = fit
        override fun action(cmd: PoseEngine.Command) = "media_play_pause"
        override fun applyTo(engine: PoseEngine) {
            engine.calibration = mapOf(
                PoseEngine.Pose.NEUTRAL to Vec3(0.0, 0.0, 1.0), PoseEngine.Pose.START to Vec3(0.0, 0.0, -1.0),
                PoseEngine.Pose.LEFT to Vec3(-1.0, 0.0, 0.0), PoseEngine.Pose.RIGHT to Vec3(1.0, 0.0, 0.0),
                PoseEngine.Pose.UP to Vec3(0.0, 1.0, 0.0), PoseEngine.Pose.DOWN to Vec3(0.0, -1.0, 0.0))
        }
    }

    private class Store : SessionStore {
        override fun log(msg: String) {}
        override fun raw(dir: String, hex: String, tMs: Long) {}
        override fun putMinutes(kind: MinuteKind, values: List<Pair<Long, Int>>) {}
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

    private class Rig(spellsOn: Boolean, firmware: String = "1.213") {
        var elapsed = 10_000L
        val prefs = Prefs().also { it.spellsOn = spellsOn }
        val sent = mutableListOf<ByteArray>()
        val ran = mutableListOf<PoseEngine.Command>()
        val cast = mutableListOf<String>()
        val timers = mutableListOf<Pair<Long, () -> Unit>>()
        fun tick() { val due = timers.filter { it.first <= elapsed }; timers.removeAll(due); due.forEach { it.second() } }
        val live = MutableStateFlow(LiveRing(link = RingTransport.State.READY, firmware = firmware))
        val sensors = SensorController(prefs, Store(), { sent += it }, { live.value }, { f -> live.update(f) }, { false },
            onSample = {}, onCommand = {}, runAction = { c, _ -> ran += c }, now = { elapsed },
            later = { ms, f -> timers += (elapsed + ms) to f }, runSpell = { cast += it.id })
        fun rates() = sent.filter { Bytes.u8(it, 0) == 0xa0 }.map { Bytes.u8(it, 1) }
        fun sample(v: Vec3) { sensors.onSensor(RingEvent.Sensor(v.x.toFloat(), v.y.toFloat(), v.z.toFloat(), 0, 80, 0, false), elapsed); elapsed += 20; tick() }
        fun rest(n: Int) = repeat(n) { sample(Vec3(0.0, 0.0, 1.0)) }
    }

    @Test fun offTheStreamAndKnocksAreAsBefore() {
        val r = Rig(spellsOn = false)
        r.sensors.update()
        assertEquals(listOf(1), r.rates())
        r.rest(30)
        r.sensors.onClench(r.elapsed)
        assertEquals(listOf(PoseEngine.Command.CLICK), r.ran)   // at once, no hold
    }

    @Test fun armedTheStreamRunsAtFiftyAndASnapCasts() {
        val r = Rig(spellsOn = true)
        r.sensors.update()
        assertEquals(listOf(2), r.rates())
        r.rest(30)
        // a snap along y; the ring reports its jolt as a knock in the middle of it
        for ((i, v) in listOf(2.5, 3.0, -2.8, -2.6, 0.3).withIndex()) {
            r.sample(Vec3(0.0, v, 1.0))
            if (i == 1) r.sensors.onClench(r.elapsed)
        }
        r.rest(20)
        r.elapsed += 1_000; r.tick()
        assertEquals(listOf("snap"), r.cast)
        assertTrue("the snap's jolt ran a knock", r.ran.isEmpty())
    }

    @Test fun armedAKnockAtRestStillRunsAfterAShortHold() {
        val r = Rig(spellsOn = true)
        r.sensors.update()
        r.rest(30)
        r.sensors.onClench(r.elapsed)
        assertTrue(r.ran.isEmpty())
        r.rest(15)   // 300 ms
        assertEquals(listOf(PoseEngine.Command.CLICK), r.ran)
        assertTrue(r.cast.isEmpty())
    }

    @Test fun notReadyMeansNotArmed() {
        val r = Rig(spellsOn = true)
        r.prefs.fit = null
        r.sensors.reload()
        r.sensors.update()
        assertFalse(r.rates().contains(2))
    }

    @Test fun firmware214ArmsTheRingAndCastsItsMoves() {
        val r = Rig(spellsOn = true, firmware = "1.214")
        r.sensors.update()
        fun ba() = r.sent.filter { Bytes.u8(it, 0) == 0xba }.map { Bytes.u8(it, 1) to Bytes.u8(it, 2) }
        // the fitted thresholds (BA 02, a_min 1200 mg = b0 04), then BA 01 01; the stream stays at the usual rate
        assertEquals(listOf(2 to 0xb0, 1 to 1), ba())
        assertEquals(listOf(1), r.rates())
        r.rest(30)
        // the readings alone cast nothing now: the ring finds the moves
        for (v in listOf(2.5, 3.0, -2.8, -2.6, 0.3)) r.sample(Vec3(0.0, v, 1.0))
        r.rest(20)
        assertTrue(r.cast.isEmpty())
        // a snap from the ring (06 03)
        r.sensors.onPrimitive(RingEvent.Primitive(2, 2, 48, 4, 40, 1), r.elapsed)
        r.rest(5)
        assertEquals(listOf("snap"), r.cast)
        // spells off: the ring is disarmed
        r.prefs.spellsOn = false
        r.sensors.update()
        assertEquals(1 to 0, ba().last())
    }
    @Test fun firmware214ArmsAgainWhenTheRingSaysItIsNot() {
        val r = Rig(spellsOn = true, firmware = "1.214")
        r.sensors.update()
        fun arms() = r.sent.count { Bytes.u8(it, 0) == 0xba && Bytes.u8(it, 1) == 1 && Bytes.u8(it, 2) == 1 }
        fun state(armed: Boolean) = RingEvent.SpellState(if (armed) 1 else 0, 50, 1200, 500, 20, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(1, arms())
        // BA 02's reply comes before BA 01 01 is applied: not armed yet, and not a reason to arm again
        r.sensors.onSpellState(state(false), r.elapsed)
        assertEquals(1, arms())
        r.elapsed += 5_000
        r.sensors.onSpellState(state(false), r.elapsed)
        assertEquals(2, arms())
        // refused again at once: it waits before the next try
        r.elapsed += 5_000
        r.sensors.onSpellState(state(false), r.elapsed)
        assertEquals(2, arms())
        r.elapsed += 60_000
        r.sensors.onSpellState(state(false), r.elapsed)
        assertEquals(3, arms())
    }

    @Test fun closingTheRecorderKeepsACalibrationGoing() {
        val r = Rig(spellsOn = false)
        r.sensors.setCalibrating(true)
        r.sensors.setRecordingMoves(true)
        r.sensors.setRecordingMoves(false)
        assertTrue(r.sensors.calibrating)
        assertFalse(r.sensors.fastStream)
        r.sensors.setCalibrating(false)
        assertFalse(r.sensors.calibrating)
    }
}
