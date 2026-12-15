package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FlickTunerTest {
    private val rnd = Random(7)

    /** How this synthetic ring sits on the finger: which axis and sign each flick label moves along. */
    private val axisOf = mapOf(
        MotionLabel.FLICK_UP to (2 to 1), MotionLabel.FLICK_DOWN to (2 to -1), MotionLabel.FLICK_LEFT to (1 to -1),
        MotionLabel.FLICK_RIGHT to (1 to 1), MotionLabel.FLICK_FORWARD to (0 to 1), MotionLabel.FLICK_BACK to (0 to -1),
    )

    private fun takes(n: Int, strength: Double = 1.0): List<MotionTake> = buildList {
        for ((label, ax) in axisOf) repeat(n) {
            val k = strength * rnd.nextDouble(0.85, 1.15)
            add(MotionTake(label, 50, Signals50.move(ax.first, Signals50.flick(ax.second, k), rnd)))
        }
        repeat(n) { add(MotionTake(MotionLabel.SNAP, 50, Signals50.move(1, Signals50.snap(1), rnd))) }
        repeat(n) { add(MotionTake(MotionLabel.SHAKE, 50, Signals50.move(0, Signals50.shake(), rnd))) }
        repeat(n) { add(MotionTake(MotionLabel.KNOCK, 50, Signals50.move(2, Signals50.knock(), rnd))) }
        repeat(n) { add(MotionTake(MotionLabel.TILT_RIGHT, 50, Signals50.tilt(40.0 + rnd.nextDouble(0.0, 20.0)))) }
    }

    @Test fun learnsDirectionsAndScoresEveryMove() {
        val fit = FlickTuner.fit(takes(10))!!
        for ((label, ax) in axisOf) assertEquals(label.title, ax.first * 2 + (if (ax.second < 0) 1 else 0), fit.dirOf[label])
        for (l in listOf(MotionLabel.FLICK_UP, MotionLabel.SNAP, MotionLabel.SHAKE, MotionLabel.KNOCK, MotionLabel.TILT_RIGHT)) {
            assertEquals(l.title, 1.0, fit.stats[l]!!.accuracy, 1e-9)
            assertTrue(fit.ready(l))
        }
        assertEquals(MotionLabel.FLICK_RIGHT, fit.flickLabel(2))
    }

    @Test fun softFlicksPullTheThresholdDown() {
        val fit = FlickTuner.fit(takes(10, strength = 0.5))!!
        assertTrue(fit.config.aMin < 1.2)
        assertTrue(fit.ready(MotionLabel.FLICK_LEFT))
    }

    @Test fun confusionIsCounted() {
        // "flick up" takes that are really shakes
        val list = takes(10) + List(3) { MotionTake(MotionLabel.FLICK_UP, 50, Signals50.move(2, Signals50.shake(), rnd)) }
        val f = FlickTuner.evaluate(list, FlickDetector.Config())
        val up = f.stats[MotionLabel.FLICK_UP]!!
        assertEquals(13, up.takes)
        assertEquals(3, up.outcomes[MotionLabel.SHAKE.id])
        assertFalse(f.ready(MotionLabel.FLICK_UP))   // 10/13 < 90 %
        assertTrue(up.summary().contains("3 → shake"))
    }

    @Test fun tooFewTakesAreNotReady() {
        val f = FlickTuner.fit(takes(4))!!
        assertFalse(f.ready(MotionLabel.SNAP))
    }

    @Test fun nothingToFitWithoutMoves() {
        assertNull(FlickTuner.fit(listOf(MotionTake(MotionLabel.KNOCK, 50, Signals50.move(2, Signals50.knock())))))
    }

    @Test fun fitRoundTrip() {
        val f = FlickTuner.fit(takes(10))!!
        val back = FlickTuner.Fit.decode(f.encode())
        assertNotNull(back)
        assertEquals(f.config, back!!.config)
        assertEquals(f.dirOf, back.dirOf)
        assertEquals(f.stats, back.stats)
    }

    @Test fun clipWindowAndCsv() {
        val long = Signals50.move(0, Signals50.flick(1), pre = 60, post = 80)
        val w = MotionClip.window(long, goIndex = 40, hz = 50)
        assertEquals(75, w.size)
        // the move starts 25 readings (0.5 s) into the window
        val start = w.indexOfFirst { (it - Signals50.REST).norm() > MotionClip.TRIGGER_G }
        assertEquals(25, start)
        val takes = listOf(MotionTake(MotionLabel.SNAP, 50, w, 123L, 9))
        val back = MotionClip.parseCsv(MotionClip.csv(takes)).single()
        assertEquals(MotionLabel.SNAP, back.label)
        assertEquals(75, back.samples.size)
        assertEquals(9, back.id)
        assertTrue((back.samples[30] - w[30]).norm() < 0.002)
        assertEquals(w.size, MotionTake.decodeSamples(MotionTake.encodeSamples(w)).size)
    }
}
