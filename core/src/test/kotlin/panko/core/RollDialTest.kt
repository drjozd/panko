package panko.core

import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RollDialTest {
    /** Level hand: gravity straight down the ring's z. Tilt right turns it towards +x. */
    private val rest = Vec3(0.0, 0.0, 1.0)
    private val right = Vec3(sin(Math.toRadians(40.0)), 0.0, cos(Math.toRadians(40.0)))
    private fun rolled(deg: Double) = Vec3(sin(Math.toRadians(deg)), 0.0, cos(Math.toRadians(deg)))

    @Test fun angleFromGravity() {
        val axis = RollDial.rollAxis(rest, right)
        assertEquals(0.0, RollDial.rollDeg(rest, axis, rest), 0.01)
        assertEquals(20.0, RollDial.rollDeg(rest, axis, rolled(20.0)), 0.01)
        assertEquals(-35.0, RollDial.rollDeg(rest, axis, rolled(-35.0)), 0.01)
        // pitch (a turn about the roll axis's partner) doesn't read as roll; the size of the vector doesn't matter
        val pitched = Vec3(0.0, sin(Math.toRadians(30.0)), cos(Math.toRadians(30.0)))
        assertEquals(0.0, RollDial.rollDeg(rest, axis, pitched), 0.01)
        assertEquals(20.0, RollDial.rollDeg(rest, axis, rolled(20.0) * 1.2), 0.01)
    }

    @Test fun axisWithoutCalibrationStillWorks() {
        val axis = RollDial.rollAxis(rest, null)
        assertEquals(1.0, axis.norm(), 1e-9)
        assertEquals(0.0, axis.dot(rest), 1e-9)
    }

    @Test fun oneStepPerZoneThenRepeats() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(0, d.onSample(rolled(10.0), 50).steps)       // within the first 15°
        assertEquals(1, d.onSample(rolled(19.0), 100).steps)      // past 15° + give: one step at once
        assertEquals(0, d.onSample(rolled(19.0), 300).steps)      // held: nothing until 400 ms
        assertEquals(1, d.onSample(rolled(19.0), 500).steps)      // repeat
        assertEquals(1, d.onSample(rolled(34.0), 550).steps)      // further out: another at once
        assertEquals(0, d.onSample(rolled(34.0), 700).steps)
        assertEquals(1, d.onSample(rolled(34.0), 750).steps)      // zone 2 repeats every 200 ms
    }

    @Test fun hysteresisAtTheEdge() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(0, d.onSample(rolled(16.0), 10).steps)       // 15° but not past the give
        assertEquals(1, d.onSample(rolled(18.5), 20).steps)
        assertEquals(1, d.zone)
        d.onSample(rolled(14.0), 30)                             // just under the edge: still zone 1
        assertEquals(1, d.zone)
        d.onSample(rolled(11.0), 40)
        assertEquals(0, d.zone)
    }

    @Test fun negativeRollStepsDown() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(-1, d.onSample(rolled(-20.0), 50).steps)
        // a quick swing across to the other side counts at once
        assertEquals(1, d.onSample(rolled(20.0), 100).steps)
    }

    @Test fun neutralReleasesAfterAStep() {
        val d = RollDial()
        d.grab(rest, right, 0)
        d.onSample(rolled(20.0), 50)
        assertNull(d.onSample(rolled(2.0), 100).released)
        assertNull(d.onSample(rolled(2.0), 600).released)
        assertEquals(RollDial.Release.NEUTRAL, d.onSample(rolled(2.0), 701).released)
        assertFalse(d.held)
    }

    @Test fun noRollMeansTheKnockWasJustAKnock() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertNull(d.onSample(rolled(5.0), 500).released)
        assertEquals(RollDial.Release.UNUSED, d.onSample(rolled(5.0), 700).released)
        assertEquals(0, d.stepsSent)
    }

    @Test fun decideWindowSitsJustPastTheDoubleKnock() {
        assertTrue(RollDial().decideMs <= 600 + 100)
    }

    @Test fun unusedFiresFromTheTimerWithoutSamples() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertNull(d.tick(500).released)
        assertEquals(RollDial.Release.UNUSED, d.tick(700).released)
        assertFalse(d.held)
    }

    @Test fun unusedFiresEvenWhenEverySampleIsMovement() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertNull(d.onSample(rolled(0.0) * 2.0, 300).released)
        assertEquals(RollDial.Release.UNUSED, d.onSample(rolled(0.0) * 2.0, 750).released)
    }

    @Test fun settlingInZoneZeroOffCentreStillReleases() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(1, d.onSample(rolled(20.0), 50).steps)
        assertNull(d.onSample(rolled(10.0), 100).released)        // back in zone 0, 10° off the grab angle
        assertEquals(0, d.zone)
        assertNull(d.onSample(rolled(10.0), 600).released)
        assertEquals(RollDial.Release.NEUTRAL, d.onSample(rolled(10.0), 701).released)
        assertFalse(d.held)
    }

    @Test fun idleAfterStepsReleases() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(1, d.onSample(rolled(20.0), 50).steps)
        // then only movement (or nothing at all) for a while
        assertNull(d.onSample(rolled(20.0) * 2.0, 2_000).released)
        assertNull(d.tick(3_000).released)
        assertEquals(RollDial.Release.IDLE, d.tick(3_050).released)
        assertFalse(d.held)
    }

    @Test fun movementIsSkipped() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(0, d.onSample(rolled(30.0) * 2.0, 50).steps)   // 2 g: a jolt, not a pose
        assertTrue(d.held)
    }

    @Test fun releaseByKnock() {
        val d = RollDial()
        d.grab(rest, right, 0)
        assertEquals(RollDial.Release.KNOCK, d.release().released)
        assertNull(d.release().released)
        assertEquals(0, d.onSample(rolled(30.0), 100).steps)
    }
}
