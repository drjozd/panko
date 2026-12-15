package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class ProximityTest {
    /** Feeds readings every 200 ms with ±[noise] dB of jitter from [from] to [to] dBm over [ms]. */
    private fun Proximity.walk(t0: Long, from: Int, to: Int, ms: Long, noise: Int = 4, rnd: Random = Random(7)): Long {
        var t = t0
        while (t - t0 <= ms) {
            val base = from + (to - from) * (t - t0).toDouble() / ms
            add((base + rnd.nextInt(-noise, noise + 1)).toInt(), t)
            t += 200
        }
        return t
    }

    @Test fun searchingUntilTheRingIsHeard() {
        val p = Proximity()
        val r = p.read(1_000)
        assertEquals(Proximity.Trend.SEARCHING, r.trend)
        assertNull(r.dbm)
        assertEquals(Proximity.Zone.NONE, r.zone)
    }

    @Test fun walkingTowardsTheRingIsWarmer() {
        val p = Proximity()
        val t = p.walk(0, -90, -60, 8_000)
        val r = p.read(t)
        assertEquals(Proximity.Trend.WARMER, r.trend)
        assertTrue("level ${r.dbm}", r.dbm!! > -68)
        assertTrue(r.strength > 0.5f)
    }

    @Test fun walkingAwayIsColder() {
        val p = Proximity()
        val t = p.walk(0, -58, -88, 8_000)
        assertEquals(Proximity.Trend.COLDER, p.read(t).trend)
        assertTrue("the best level is remembered", p.read(t).bestDbm!! >= -62)
    }

    @Test fun standingStillWithNoiseNeverFlipsBackAndForth() {
        val p = Proximity()
        val seen = mutableSetOf<Proximity.Trend>()
        var t = 0L
        val rnd = Random(3)
        while (t < 30_000) { p.add(-75 + rnd.nextInt(-5, 6), t); seen += p.read(t).trend; t += 200 }
        // the median of ±5 dB jitter stays within the step: no false warmer/colder
        assertEquals(setOf(Proximity.Trend.STEADY), seen)
    }

    @Test fun aDirectionFadesToSteadyThenTheRingIsLost() {
        val p = Proximity(holdMs = 4_000, lostMs = 8_000)
        var t = p.walk(0, -90, -65, 5_000, noise = 0)
        assertEquals(Proximity.Trend.WARMER, p.read(t).trend)
        while (t < 15_000) { p.add(-65, t); t += 200 }
        assertEquals(Proximity.Trend.STEADY, p.read(t).trend)
        val r = p.read(t + 9_000)
        assertEquals(Proximity.Trend.LOST, r.trend)
        assertNull(r.dbm)
        assertTrue(r.sinceHeardMs >= 9_000)
    }

    @Test fun androidsUnknownValueIsIgnored() {
        val p = Proximity()
        p.add(127, 0)
        assertEquals(Proximity.Trend.SEARCHING, p.read(0).trend)
    }

    @Test fun zonesAndBeepsFollowTheSignal() {
        assertEquals(Proximity.Zone.HERE, Proximity.zone(-50.0))
        assertEquals(Proximity.Zone.CLOSE, Proximity.zone(-70.0))
        assertEquals(Proximity.Zone.ROOM, Proximity.zone(-80.0))
        assertEquals(Proximity.Zone.FAR, Proximity.zone(-95.0))
        assertTrue(Proximity.beepEveryMs(1f) < Proximity.beepEveryMs(0.5f))
        assertEquals(150L, Proximity.beepEveryMs(1f))
    }
}
