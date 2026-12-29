package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkDropsTest {
    private val t0 = 1_800_000_000L

    /** A healthy ring: a quick drop about every two and a half hours never adds up. */
    @Test fun aHealthyRingIsNotFlagged() {
        val d = LinkDrops()
        var t = t0
        repeat(40) { d.onLost(t); d.onBack(t + 8); t += 9_000; assertFalse(d.often(t)) }
    }

    /** A ring that drops every five minutes is flagged within the hour. */
    @Test fun aRingThatKeepsDroppingIsFlagged() {
        val d = LinkDrops()
        var t = t0
        repeat(LinkDrops.MANY) { d.onLost(t); assertTrue(d.onBack(t + 5)); t += 300 }
        assertTrue(t - t0 <= 3600)
        assertTrue(d.often(t))
    }

    /** Walking away from the phone and coming back later is range, however often it happens. */
    @Test fun longAbsencesDoNotCount() {
        val d = LinkDrops()
        var t = t0
        repeat(30) { d.onLost(t); assertFalse(d.onBack(t + 600)); t += 700 }
        assertEquals(0, d.recent(t))
    }

    /** A loss the app asked for is not held against the ring. */
    @Test fun anAskedForLossDoesNotCount() {
        val d = LinkDrops()
        d.onLost(t0); d.forgetLoss()
        assertFalse(d.onBack(t0 + 3))
        assertFalse(d.onBack(t0 + 4)) // connecting without a loss before it
    }

    /** The flag goes away by itself once the ring has behaved for a while. */
    @Test fun theFlagClearsWithTime() {
        val d = LinkDrops()
        var t = t0
        repeat(LinkDrops.MANY) { d.onLost(t); d.onBack(t + 5); t += 60 }
        assertTrue(d.often(t))
        assertFalse(d.often(t + LinkDrops.WINDOW_S + 1))
    }

    @Test fun itSurvivesBeingSaved() {
        val d = LinkDrops()
        var t = t0
        repeat(LinkDrops.MANY) { d.onLost(t); d.onBack(t + 5); t += 60 }
        val back = LinkDrops.decode(d.encode())
        assertEquals(d.recent(t), back.recent(t))
        assertTrue(back.often(t))
        assertFalse(LinkDrops.decode(null).often(t))
        assertFalse(LinkDrops.decode("junk,,12x").often(t))
    }
}
