package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Synthetic 50 Hz signals: the hand at rest (gravity +z) with movements added on one axis. */
object Signals50 {
    val REST = Vec3(0.0, 0.0, 1.0)
    private fun axis(k: Int, v: Double) = when (k) { 0 -> Vec3(v, 0.0, 0.0); 1 -> Vec3(0.0, v, 0.0); else -> Vec3(0.0, 0.0, v) }

    /** Rest, then [profile] (g, one value per reading) on [axis], then rest; a little noise if [rnd] is given. */
    fun move(axis: Int, profile: List<Double>, rnd: Random? = null, pre: Int = 25, post: Int = 50, rest: Vec3 = REST): List<Vec3> {
        fun noise() = if (rnd == null) Vec3(0.0, 0.0, 0.0) else Vec3(rnd.nextDouble(-0.03, 0.03), rnd.nextDouble(-0.03, 0.03), rnd.nextDouble(-0.03, 0.03))
        return List(pre) { rest + noise() } + profile.map { rest + axis(axis, it) + noise() } + List(post) { rest + noise() }
    }

    /** A flick: a hard push of three readings, then a softer stop. [sign] +1 or −1. */
    fun flick(sign: Int, k: Double = 1.0) = listOf(1.6, 2.2, 1.4, 0.2, -0.7, -0.5, -0.2).map { it * sign * k }
    fun snap(sign: Int) = listOf(2.5, 3.0, -2.8, -2.6, 0.3).map { it * sign }
    fun shake() = listOf(2.0, 2.2, -2.1, -2.0, 2.2, 2.0, -2.1, -1.9, 0.0)
    fun knock() = listOf(1.5, 0.0)

    /** Gravity turning from rest by [deg] towards +x over [ms], then held. */
    fun tilt(deg: Double, ms: Int = 500): List<Vec3> {
        val n = ms / 20
        val turn = List(n) { i -> Math.toRadians(deg * (i + 1) / n).let { Vec3(sin(it), 0.0, cos(it)) } }
        return List(25) { REST } + turn + List(40) { turn.last() }
    }
}

class FlickDetectorTest {
    private fun prims(s: List<Vec3>, cfg: FlickDetector.Config = FlickDetector.Config()) = FlickDetector.run(s, cfg).map { it.prim }

    @Test fun flickOnEachAxisAndSign() {
        for (axis in 0..2) for (sign in listOf(1, -1)) {
            val ev = FlickDetector.run(Signals50.move(axis, Signals50.flick(sign)))
            assertEquals("axis $axis sign $sign", 1, ev.size)
            assertEquals(FlickDetector.Prim.FLICK, ev[0].prim)
            assertEquals(axis * 2 + (if (sign < 0) 1 else 0), ev[0].dir)
            assertTrue(ev[0].durMs in 30..150)
        }
    }

    @Test fun snapShakeAndKnock() {
        assertEquals(listOf(FlickDetector.Prim.SNAP), prims(Signals50.move(1, Signals50.snap(1))))
        assertEquals(listOf(FlickDetector.Prim.SHAKE), prims(Signals50.move(0, Signals50.shake())))
        assertEquals(listOf(FlickDetector.Prim.KNOCK), prims(Signals50.move(2, Signals50.knock())))
    }

    @Test fun restAndSlowTiltsAreNothing() {
        assertTrue(prims(List(200) { Signals50.REST }).isEmpty())
        assertTrue(prims(Signals50.tilt(60.0)).isEmpty())
        assertTrue(prims(Signals50.tilt(-170.0, 800)).isEmpty())
    }

    @Test fun weakFlickNeedsALowerThreshold() {
        val soft = Signals50.move(0, Signals50.flick(1, 0.5))   // peaks at 1.1 g
        assertTrue(prims(soft).isEmpty())
        assertEquals(listOf(FlickDetector.Prim.FLICK), prims(soft, FlickDetector.Config(aMin = 0.8, jMin = 0.25)))
    }

    @Test fun messyFlickIsRejectedByDominance() {
        // the same push on x and y at once: no clear direction
        val s = Signals50.move(0, Signals50.flick(1)).zip(Signals50.move(1, Signals50.flick(1))) { a, b -> a + b - Signals50.REST }
        assertTrue(prims(s).none { it == FlickDetector.Prim.FLICK })
    }

    @Test fun cooldownStopsADoubleCount() {
        // two flicks 100 ms apart are one move; 1 s apart, two
        val close = Signals50.move(0, Signals50.flick(1) + Signals50.flick(1), post = 10) + List(40) { Signals50.REST }
        assertEquals(1, FlickDetector.run(close).size)
        val apart = Signals50.move(0, Signals50.flick(1), post = 50) + Signals50.move(0, Signals50.flick(1), pre = 0)
        assertEquals(2, FlickDetector.run(apart).size)
    }

    @Test fun motionNearTellsAKnockThatIsPartOfAMove() {
        val d = FlickDetector()
        val s = Signals50.move(0, Signals50.flick(1))
        s.forEachIndexed { i, a -> d.feed(a, 1_000L + i * 20) }
        assertTrue(d.motionNear(1_000L + 25 * 20, 1_000L + 30 * 20))
        assertFalse(d.motionNear(1_000L, 1_000L + 10 * 20))
        assertFalse(d.busy)
    }

    @Test fun gravityIsThePoseBeforeTheMove() {
        val palmUp = Vec3(0.0, 0.0, -1.0)
        val ev = FlickDetector.run(Signals50.move(0, Signals50.flick(1), rest = palmUp)).single()
        assertTrue(ev.gravity.angleDeg(palmUp) < 5)
    }

    @Test fun configRoundTrip() {
        val c = FlickDetector.Config(aMin = 0.8, jMin = 0.25, dom = 2.0, snapG = 2.5, snapRatio = 0.6)
        assertEquals(c, FlickDetector.Config.decode(c.encode()))
        assertNull(FlickDetector.Config.decode("x"))
    }

    /** The firmware twin's rule (pk_flick.c, tests/test_flick.c): a knock's ringing at 100 Hz is a knock, no snap. */
    @Test fun ringingKnockIsNoSnapAt100Hz() {
        val ring = listOf(2.5, -1.6, 0.9, -0.5, 0.2)
        val s = List(40) { Signals50.REST } + ring.map { Signals50.REST + Vec3(0.0, 0.0, it) } + List(40) { Signals50.REST }
        assertEquals(listOf(FlickDetector.Prim.KNOCK), FlickDetector.run(s, hz = 100).map { it.prim })
    }
}
