package panko.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeliefHeartTest {
    private fun golden() = checkNotNull(javaClass.getResourceAsStream("/belief-golden.txt")).bufferedReader().readLines().map { l -> l.trim().split(' ').map { it.toDouble() } }

    /** The window, features and belief worked out by the training code (numpy) for one made-up window. */
    @Test fun featuresAndBeliefMatchTheTrainingCode() {
        val (pulse, accFlat, wantX, wantP) = golden()
        val acc = Array(3) { k -> DoubleArray(BeliefHeart.N) { accFlat[it * 3 + k] } }
        val x = BeliefHeart.features(pulse.toDoubleArray(), acc)
        assertEquals(wantX.size, x.size)
        for (i in x.indices) assertTrue("feature $i: ${x[i]} against ${wantX[i]}", abs(x[i] - wantX[i]) < 2e-4)
        val p = BeliefHeart.Model.bundled.belief(x)
        assertEquals(wantP.size, p.size)
        for (i in p.indices) assertTrue("belief $i: ${p[i]} against ${wantP[i]}", abs(p[i] - wantP[i]) < 2e-3)
    }

    private fun run(h: BeliefHeart, seconds: Int, bpm: Double, light: (Int) -> Int = { 15900 }): BeliefHeart.Estimate? {
        var last: BeliefHeart.Estimate? = null
        var t = 0.0
        for (i in 0 until (seconds * BeliefHeart.FS).toInt()) {
            val s = i / BeliefHeart.FS
            val v = 700 * sin(2 * PI * bpm / 60 * s) + 250 * sin(2 * PI * 2 * bpm / 60 * s + 0.6)
            h.accel(0.01f, -0.7f, 0.7f)
            h.frame(v.toInt(), light(i), t.toLong())?.let { last = it }
            t += 1000.0 / BeliefHeart.FS
        }
        return last
    }

    @Test fun aSteadyPulseOnAStillHandIsFoundAndSure() {
        val e = run(BeliefHeart(), 30, 72.0)!!
        assertTrue("found ${e.bpm}", abs(e.bpm!! - 72) <= 3)
        assertTrue("confidence ${e.confidence}", e.sure)
    }

    @Test fun lightJumpingAboutIsNeverSure() {
        val e = run(BeliefHeart(), 30, 72.0) { if (it % 7 < 3) 2000 else 14000 }!!
        assertTrue(e.sun)
        assertTrue(!e.sure)
    }

    @Test fun samplesLostOnTheWayAreFilledIn() {
        val h = BeliefHeart()
        var last: BeliefHeart.Estimate? = null
        for (i in 0 until (40 * BeliefHeart.FS).toInt()) {
            val s = i / BeliefHeart.FS
            if (i % 3 == 1) continue // a third never arrive
            h.accel(0.01f, -0.7f, 0.7f)
            h.frame((700 * sin(2 * PI * 96 / 60.0 * s)).toInt(), 15900, (s * 1000).toLong())?.let { last = it }
        }
        assertTrue("found ${last?.bpm}", abs(last!!.bpm!! - 96) <= 4)
    }
}
