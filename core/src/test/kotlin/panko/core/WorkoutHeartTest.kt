package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Made-up signals: a pulse of a known rate, a hand swinging at a known rhythm. They test the reasoning, not a real finger. */
class WorkoutHeartTest {
    private val fs = 24.2

    /**
     * Runs [seconds] of signal. [hr] and [steps] give beats and steps a minute at time t (steps 0 = a still hand).
     * The swing reaches the pulse signal at the step rhythm, half of it (the arm) and twice it, [shake] times the pulse.
     * Returns second → (estimate, true heart rate).
     */
    private fun run(seconds: Int, hr: (Double) -> Double, steps: (Double) -> Double, pulse: Double = 500.0, shake: Double = 3.0,
                    noise: Double = 30.0, h: WorkoutHeart = WorkoutHeart(fs)): List<Pair<WorkoutHeart.Estimate, Double>> {
        val rnd = Random(7)
        val out = ArrayList<Pair<WorkoutHeart.Estimate, Double>>()
        var beat = 0.0; var step = 0.0
        for (i in 0 until (seconds * fs).toInt()) {
            val t = i / fs
            beat += 2 * PI * hr(t) / 60 / fs
            val s = steps(t)
            step += 2 * PI * s / 60 / fs
            val on = if (s > 0) 1.0 else 0.0
            h.accel((on * (0.35 * sin(step) + 0.05 * sin(2 * step))).toFloat(), (on * 0.25 * sin(step / 2 + 1)).toFloat(), 1f + (on * 0.1 * sin(step + 0.5)).toFloat())
            val v = -80_000 + 300 * sin(t / 7) - pulse * (sin(beat) + 0.3 * sin(2 * beat + 0.8)) +
                on * shake * pulse * (sin(step + 0.4) + 0.6 * sin(step / 2 + 2) + 0.4 * sin(2 * step + 1)) + noise * rnd.nextGaussian()
            h.pulse(v.toInt())?.let { out += it to hr(t) }
        }
        return out
    }

    private fun errors(r: List<Pair<WorkoutHeart.Estimate, Double>>, skip: Int) = r.drop(skip).mapNotNull { (e, truth) -> e.bpm?.let { abs(it - truth) } }

    @Test fun stillHand() {
        val r = run(40, { 72.0 }, { 0.0 })
        val e = errors(r, 5)
        assertEquals(r.size - 5, e.size)
        assertTrue("worst ${e.max()}", e.max() <= 3)
        assertTrue(r.none { it.first.moving })
    }

    @Test fun walkingWithTheSwingThreeTimesThePulse() {
        val r = run(120, { 128.0 }, { 110.0 })
        val e = errors(r, 10)
        assertTrue("values ${e.size} of ${r.size - 10}", e.size >= (r.size - 10) * 0.9)
        assertTrue("median ${e.sorted()[e.size / 2]}", e.sorted()[e.size / 2] <= 3)
        assertTrue("within 6: ${e.count { it <= 6 }} of ${e.size}", e.count { it <= 6 } >= e.size * 0.9)
        assertTrue(r.drop(10).all { it.first.moving })
        // the hand's rhythm is the steps or the arm: never given as the heart rate
        assertTrue(r.drop(10).none { it.first.bpm != null && (abs(it.first.bpm!! - 110) <= 3 || abs(it.first.bpm!! - 55) <= 3) })
    }

    @Test fun startedWhileAlreadyRunning() {
        val r = run(60, { 150.0 }, { 164.0 })
        val e = errors(r, 15)
        assertTrue("values ${e.size}", e.size >= 30)
        assertTrue("median ${e.sorted()[e.size / 2]}", e.sorted()[e.size / 2] <= 4)
    }

    @Test fun climbsThroughTheStepRhythmWithoutLockingOnIt() {
        // 100 -> 175 over three minutes while the feet stay at 150: the heart crosses the rhythm of the steps
        val r = run(240, { t -> minOf(175.0, 100 + t * 75 / 180) }, { 150.0 })
        val e = errors(r, 15)
        assertTrue("values ${e.size} of ${r.size - 15}", e.size >= (r.size - 15) * 0.8)
        assertTrue("mean ${e.average()}", e.average() <= 6)
        // at the end it reads the heart (175), not the feet (150)
        val end = r.takeLast(20).mapNotNull { it.first.bpm }
        assertTrue("end $end", end.isNotEmpty() && end.all { abs(it - 175) <= 6 })
    }

    @Test fun recoveryAfterStopping() {
        val r = run(120, { t -> if (t < 60) 160.0 else maxOf(110.0, 160 - (t - 60) * 1.2) }, { t -> if (t < 60) 170.0 else 0.0 })
        val e = errors(r, 15)
        assertTrue("mean ${e.average()}", e.average() <= 5)
    }

    @Test fun noFingerGivesNothing() {
        val r = run(40, { 150.0 }, { 0.0 }, pulse = 0.0, noise = 60.0)
        assertTrue(r.isNotEmpty())
        r.forEach { assertNull(it.first.bpm) }
    }

    @Test fun shakingWithoutAPulseDoesNotInventOne() {
        // a ring swung in the hand, no finger in it: only the swing reaches the sensor
        val h = WorkoutHeart(fs)
        val rnd = Random(3)
        var step = 0.0; var given = 0; var all = 0
        for (i in 0 until (60 * fs).toInt()) {
            step += 2 * PI * 120 / 60 / fs
            h.accel((0.35 * sin(step)).toFloat(), (0.25 * sin(step / 2)).toFloat(), 1f)
            h.pulse((-80_000 + 1500 * sin(step + 0.4) + 900 * sin(step / 2 + 2) + 40 * rnd.nextGaussian()).toInt())?.let { all++; if (it.bpm != null) given++ }
        }
        assertTrue("$given of $all", given <= all / 10)
    }

    /** As on a treadmill on 27 Dec 2026: while the hand moves, a third of the samples never arrive, in bursts. */
    @Test fun samplesLostOnTheWayDoNotChangeTheRhythm() {
        val h = WorkoutHeart(fs); val rnd = Random(11)
        var beat = 0.0; var lost = 0; var burst = 0
        val got = ArrayList<Int>()
        for (i in 0 until (90 * fs).toInt()) {
            beat += 2 * PI * 150 / 60 / fs
            val v = (-80_000 - 500 * (sin(beat) + 0.3 * sin(2 * beat + 0.8)) + 30 * rnd.nextGaussian()).toInt()
            if (burst == 0 && rnd.nextInt(30) == 0) burst = 6 + rnd.nextInt(10)   // 0.25-0.65 s gone at a time
            if (burst > 0) { burst--; lost++; continue }
            h.accel(0f, 0f, 1f)
            h.pulse(v, (i * 1000 / fs).toLong())?.let { e -> if (i > 20 * fs) e.bpm?.let { got += it } }
        }
        assertTrue("lost $lost", lost > 90 * fs / 5)
        assertTrue("filled ${h.filled} of $lost lost", abs(h.filled - lost) <= lost / 10)
        assertTrue("values ${got.size}", got.size >= 50)
        assertTrue("$got", got.count { abs(it - 150) <= 4 } >= got.size * 0.9)
    }

    /** 27 Dec 2026: it followed a wrong low value while a still hand showed the real one, far above. */
    @Test fun aStillHandCorrectsAWrongValue() {
        val h = WorkoutHeart(fs)
        // a swing with a weak pulse under it leaves the tracker somewhere low...
        run(40, { 160.0 }, { 160.0 }, pulse = 150.0, shake = 20.0, h = h)
        // ...then the hand stops: the pulse is plain to see
        val after = run(20, { 160.0 }, { 0.0 }, h = h)
        val end = after.takeLast(8).mapNotNull { it.first.bpm }
        assertTrue("end $end", end.size == 8 && end.all { abs(it - 160) <= 4 })
    }

    @Test fun aSensorRestartDoesNotThrowTheValue() {
        val h = WorkoutHeart(fs)
        val before = run(30, { 90.0 }, { 0.0 }, h = h)
        assertTrue(abs(before.last().first.bpm!! - 90) <= 3)
        h.pulse(400_000)   // the restart's bogus sample
        val after = run(30, { 92.0 }, { 0.0 }, h = h)
        assertTrue(errors(after, 3).max() <= 4)
    }
}
