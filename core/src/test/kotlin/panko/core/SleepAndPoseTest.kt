package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SleepAndPoseTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private val date = LocalDate.of(2026, 10, 12)
    private fun local(day: LocalDate, h: Int, m: Int) = day.atTime(h, m).atZone(zone).toEpochSecond()

    /** Busy evening, in bed 23:00–07:00 with a 6-minute bathroom trip at 03:00, busy morning. */
    private fun syntheticNight(withHr: Boolean, ringWorn: Boolean = true, withMotion: Boolean = false): SleepScorer.Input {
        val steps = HashMap<Long, Int>()
        val hr = HashMap<Long, Int>()
        val motion = HashMap<Long, Int>()
        var t = local(date.minusDays(1), 18, 0)
        val bed = local(date.minusDays(1), 23, 0)
        val loo = local(date, 3, 0)
        val up = local(date, 7, 0)
        val end = local(date, 14, 0)
        while (t < end) {
            val inBed = t in bed until up
            val trip = t in loo until loo + 6 * 60
            if (!inBed && (t / 60) % 3 == 0L) steps[t] = 20
            if (trip) steps[t] = 15
            if (withMotion && t >= local(date.minusDays(1), 22, 0) && t < local(date, 8, 0)) motion[t] = if (inBed && !trip) 0 else 20
            if (withHr && (t / 60) % 10 == 0L && (ringWorn || !inBed)) {
                val midNight = t in local(date, 0, 30) until local(date, 4, 0)
                hr[t] = if (!inBed) 80 else if (midNight) 52 else 60
            }
            t += 60
        }
        return SleepScorer.Input(steps, emptyMap(), hr, motion, stepsKnownUntilUtc = end + 3600)
    }

    @Test fun estimatedNightFindsBedAndWakeTimes() {
        val result = SleepScorer.score(date, zone, syntheticNight(withHr = true))
        assertTrue("$result", result is SleepScorer.Result.Scored)
        val night = result.nightOrNull!!
        assertEquals(SleepScorer.Source.ESTIMATED, night.source)
        // onset/wake within 10 minutes of the truth (edges blur by the 11-minute window)
        assertTrue("onset", kotlin.math.abs(night.onsetUtc - local(date.minusDays(1), 23, 0)) <= 600)
        assertTrue("wake", kotlin.math.abs(night.wakeUtc - local(date, 7, 0)) <= 600)
        assertTrue("awake during trip", night.awakeMin in 6..20)
        assertTrue("some deep", night.deepMin > 30)
        assertEquals(52, night.lowestHr)
        assertTrue("score ${night.score}", night.score in 60..100)
    }

    @Test fun nightWithoutHeartRateIsNotScored() {
        // without heart rate there is no proof the ring was worn, even with a motion stream
        assertEquals(SleepScorer.Result.Rejected(SleepScorer.NoNight.NO_HEART_RATE), SleepScorer.score(date, zone, syntheticNight(withHr = false)))
        assertEquals(SleepScorer.Result.Rejected(SleepScorer.NoNight.NO_HEART_RATE),
            SleepScorer.score(date, zone, syntheticNight(withHr = false, withMotion = true)))
    }

    @Test fun ringInItsCaseOvernight() {
        // 25–26 Oct for real: ring in the case all night. Data Panko had: the ring's all-zero 23:45 block,
        // 15 still motion minutes around 01:00 from the gesture stream, heart rate only from 07:00 when put on.
        val steps = (0 until 15).associate { local(date.minusDays(1), 23, 45) + it * 60L to 0 } +
            mapOf(local(date, 7, 5) to 30, local(date, 7, 6) to 25)
        val motion = (0 until 15).associate { local(date, 0, 53) + it * 60L to 0 }
        val hr = (0 until 16).associate { local(date, 7, 0) + it * 600L to 72 }
        assertNull(SleepScorer.score(date, zone, SleepScorer.Input(steps, emptyMap(), hr, motion, local(date, 9, 40))).nightOrNull)
    }

    @Test fun noStepHistoryMeansNoNight() {
        // 26 Oct on a test phone: no step blocks at all, heart rate only from 07:00 → was shown as 12h59m asleep
        val hr = (0 until 12).associate { local(date, 7, 0) + it * 600L to 70 + it }
        val input = SleepScorer.Input(emptyMap(), emptyMap(), hr, stepsKnownUntilUtc = local(date, 15, 0))
        assertEquals(SleepScorer.Result.Rejected(SleepScorer.NoNight.NO_STEP_HISTORY), SleepScorer.score(date, zone, input))
    }

    @Test fun emptyDayIsNotTwentyHoursOfSleep() {
        val hrOnlyAtNoon = mapOf(local(date.minusDays(1), 18, 30) to 70)
        val input = SleepScorer.Input(emptyMap(), emptyMap(), hrOnlyAtNoon, stepsKnownUntilUtc = local(date, 15, 0))
        assertNull(SleepScorer.score(date, zone, input).nightOrNull)
    }

    @Test fun ringOffTheFingerIsNotSleep() {
        assertEquals(SleepScorer.Result.Rejected(SleepScorer.NoNight.NOT_WORN),
            SleepScorer.score(date, zone, syntheticNight(withHr = true, ringWorn = false)))
    }

    @Test fun ringCodesWithoutProofOfWearAreNotANight() {
        // the ring writes sleep codes all night, but there's no heart rate: it was in its case
        val base = syntheticNight(withHr = true, ringWorn = false)
        val codes = HashMap<Long, Int>()
        var t = local(date.minusDays(1), 23, 15)
        while (t < local(date, 6, 45)) { codes[t] = 40; t += 60 }
        assertTrue(SleepScorer.score(date, zone, base.copy(sleepCodes = codes)) is SleepScorer.Result.Rejected)
        assertTrue(SleepScorer.score(date, zone, base.copy(sleepCodes = codes, heartRate = emptyMap())) is SleepScorer.Result.Rejected)
    }

    @Test fun ringScoredNightUsesRingCodes() {
        val base = syntheticNight(withHr = true)
        val codes = HashMap<Long, Int>()
        var t = local(date.minusDays(1), 23, 15)
        while (t < local(date, 6, 45)) {
            codes[t] = if (t in local(date, 0, 0) until local(date, 2, 0)) 99 else 40
            t += 60
        }
        val night = SleepScorer.score(date, zone, base.copy(sleepCodes = codes)).nightOrNull!!
        assertEquals(SleepScorer.Source.RING, night.source)
        // the codes decide the period; light, deep and REM are the stager's
        assertEquals(450, night.asleepMin)
        assertTrue("rem ${night.remMin}", night.remMin in 100..130)
        assertEquals(local(date.minusDays(1), 23, 15), night.onsetUtc)
    }

    // ---- poses ----

    private val cal = mapOf(
        PoseEngine.Pose.NEUTRAL to Vec3(-0.08, 0.55, 0.83),   // palm down
        PoseEngine.Pose.START to Vec3(0.24, -0.18, -1.0),     // palm up
        PoseEngine.Pose.LEFT to Vec3(-0.85, 0.3, 0.45),
        PoseEngine.Pose.RIGHT to Vec3(0.6, 0.75, 0.3),
        PoseEngine.Pose.UP to Vec3(0.88, 0.28, -0.2),          // fingers up
        PoseEngine.Pose.DOWN to Vec3(-0.1, 0.98, -0.1),
    ).mapValues { it.value.unit() }

    private fun feed(e: PoseEngine, v: Vec3, from: Long, ms: Long, step: Long = 50): List<PoseEngine.Command> {
        val out = mutableListOf<PoseEngine.Command>()
        var t = from
        while (t < from + ms) { out += e.onSample(v, t); t += step }
        return out
    }

    @Test fun poseLatchingAndWake() {
        val e = PoseEngine(cal)
        var t = 0L
        // nothing happens while input is off
        assertTrue(feed(e, cal.getValue(PoseEngine.Pose.LEFT), t, 500).isEmpty()); t += 500
        // hold start 1.2 s → input on
        assertEquals(listOf(PoseEngine.Command.INPUT_ON), feed(e, cal.getValue(PoseEngine.Pose.START), t, 1200)); t += 1200
        feed(e, cal.getValue(PoseEngine.Pose.NEUTRAL), t, 400); t += 400
        // one tilt = one command, however long it is held
        assertEquals(listOf(PoseEngine.Command.LEFT), feed(e, cal.getValue(PoseEngine.Pose.LEFT), t, 2000)); t += 2000
        // a second tilt without returning to neutral does nothing
        assertTrue(feed(e, cal.getValue(PoseEngine.Pose.RIGHT), t, 500).isEmpty()); t += 500
        feed(e, cal.getValue(PoseEngine.Pose.NEUTRAL), t, 400); t += 400
        assertEquals(listOf(PoseEngine.Command.SELECT), feed(e, cal.getValue(PoseEngine.Pose.UP), t, 600)); t += 600
        feed(e, cal.getValue(PoseEngine.Pose.NEUTRAL), t, 400); t += 400
        // clench clicks and blacks out tilts briefly
        assertEquals(listOf(PoseEngine.Command.CLICK), e.onClench(t))
        assertTrue(feed(e, cal.getValue(PoseEngine.Pose.DOWN), t, 600).isEmpty()); t += 600
        feed(e, cal.getValue(PoseEngine.Pose.NEUTRAL), t, 400); t += 400
        assertEquals(listOf(PoseEngine.Command.BACK), feed(e, cal.getValue(PoseEngine.Pose.DOWN), t, 600)); t += 600
        // fast motion (|a| = 2 g) is ignored
        assertTrue(feed(e, cal.getValue(PoseEngine.Pose.NEUTRAL) * 2.0, t, 300).isEmpty())
    }

    @Test fun wakeAlignmentFollowsARolledRing() {
        val e = PoseEngine(cal)
        // the ring has rolled 20° around the finger axis (y) since calibration
        val axis = Vec3(0.0, 1.0, 0.0); val a = Math.toRadians(20.0)
        val rolled = cal.mapValues { it.value.rotate(axis, a) }
        var t = 0L
        assertEquals(listOf(PoseEngine.Command.INPUT_ON), feed(e, rolled.getValue(PoseEngine.Pose.START), t, 1200)); t += 1200
        assertTrue(e.lastAlignDeg!! in 15.0..25.0)
        feed(e, rolled.getValue(PoseEngine.Pose.NEUTRAL), t, 400); t += 400
        assertEquals(listOf(PoseEngine.Command.RIGHT), feed(e, rolled.getValue(PoseEngine.Pose.RIGHT), t, 600))
    }

    @Test fun calibrationRoundTrip() {
        assertEquals(cal.keys, PoseEngine.decode(PoseEngine.encode(cal)).keys)
        assertTrue(PoseEngine.separationProblems(cal).isEmpty())
    }

    /** Two wake-ups a minute apart are one wake-up: counted as the hypnogram draws them. */
    @Test fun wakeUpsCloseTogetherCountOnce() {
        val A = SleepScorer.AWAKE; val L = SleepScorer.LIGHT
        assertEquals(1, SleepScorer.wakeUps(intArrayOf(L, L, A, L, A, L, L, L)))
        assertEquals(2, SleepScorer.wakeUps(intArrayOf(L, A, L, L, L, A, L)))
        assertEquals(1, SleepScorer.wakeUps(intArrayOf(A, A, L, L, L, L)))
    }
}
