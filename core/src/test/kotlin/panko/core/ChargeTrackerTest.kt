package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChargeTrackerTest {
    private val MIN = 60_000L
    private val flat = Vec3(0.02, -0.01, 0.99)
    private fun still(v: Vec3 = flat) = List(5) { v }

    /** The flag goes off about half an hour after 100% (charger done); the ring is still in the case. */
    @Test fun aFullRingStaysDockedWhenTheFlagDrops() {
        val c = ChargeTracker()
        assertTrue(c.onBattery(41, true, 0)); assertEquals(ChargeTracker.State.CHARGING, c.state)
        assertFalse(c.onBattery(100, true, 30 * MIN))
        assertTrue(c.onBattery(100, false, 60 * MIN)); assertEquals(ChargeTracker.State.DOCKED, c.state)
        // a top-up and back, however quick
        c.onBattery(99, true, 200 * MIN); c.onBattery(100, false, 201 * MIN)
        assertEquals(ChargeTracker.State.DOCKED, c.state)
        assertEquals(ChargeTracker.State.DOCKED, ChargeTracker.decode(c.encode()).state)
    }

    /** "Ring charged" and you take it out straight away: the flag drops minutes after 100%, not half an hour. */
    @Test fun takenOutRightAfterFullIsOff() {
        val c = ChargeTracker()
        c.onBattery(60, true, 0); c.onBattery(100, true, 20 * MIN)
        c.onBattery(100, false, 23 * MIN)
        assertEquals(ChargeTracker.State.OFF, c.state)
    }

    @Test fun theFlagDroppingMidChargeMeansTakenOff() {
        val c = ChargeTracker()
        c.onBattery(60, true); c.onBattery(72, false)
        assertEquals(ChargeTracker.State.OFF, c.state)
    }

    @Test fun pickedUpByStepsKnocksDrainOrMovement() {
        fun docked() = ChargeTracker().also { it.onBattery(100, true, 0); it.onBattery(100, false, 40 * MIN) }
        assertTrue(docked().pickedUp())
        assertEquals(ChargeTracker.State.OFF, docked().also { it.onBattery(96, false) }.state)
        assertEquals(ChargeTracker.State.DOCKED, docked().also { it.onBattery(97, false) }.state)
        val c = docked()
        assertFalse("first still look sets the case position", c.onProbe(still()))
        assertFalse("same position", c.onProbe(still(Vec3(0.03, -0.01, 0.99))))
        assertEquals(c.state, ChargeTracker.decode(c.encode()).state)
        assertEquals(c.ref, ChargeTracker.decode(c.encode()).ref)
        assertTrue("turned over", c.onProbe(still(Vec3(0.7, 0.0, 0.7))))
        val d = docked()
        assertTrue("jiggling on a finger", d.onProbe(listOf(flat, Vec3(0.2, 0.1, 0.95), flat, flat)))
        assertNull(d.ref)
        assertFalse("too few samples say nothing", docked().onProbe(listOf(flat)))
    }

    @Test fun decodesGarbageAsOff() {
        assertEquals(ChargeTracker.State.OFF, ChargeTracker.decode("x").state)
        assertEquals(ChargeTracker.State.DOCKED, ChargeTracker.decode("D").state)
        assertNull(ChargeTracker.decode("D:1,2").ref)
    }
}
