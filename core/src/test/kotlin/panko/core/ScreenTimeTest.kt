package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTimeTest {
    private val m = 60L
    private fun on(t: Long) = ScreenTime.Event(t, true)
    private fun off(t: Long) = ScreenTime.Event(t, false)

    @Test fun countsOnlyInsideTheWindow() {
        // on 10–25, on 40–50, on from 55 past the end at 60
        val ev = listOf(on(10 * m), off(25 * m), on(40 * m), off(50 * m), on(55 * m))
        assertEquals((15 + 10 + 5) * m, ScreenTime.onSeconds(ev, 0, 60 * m))
        assertEquals((5 + 10) * m, ScreenTime.onSeconds(ev, 20 * m, 50 * m))
    }

    @Test fun aScreenAlreadyOnAtTheStartCounts() {
        val ev = listOf(on(-30 * m), off(20 * m))
        assertEquals(20 * m, ScreenTime.onSeconds(ev, 0, 60 * m))
        // and one already off doesn't
        assertEquals(0L, ScreenTime.onSeconds(listOf(on(-30 * m), off(-10 * m)), 0, 60 * m))
    }

    @Test fun repeatedEventsDoNotDoubleCount() {
        val ev = listOf(on(0), on(5 * m), off(10 * m), off(12 * m))
        assertEquals(10 * m, ScreenTime.onSeconds(ev, 0, 60 * m))
    }

    @Test fun nightBeforeSleepAndAfterWaking() {
        val onset = 1_000_000L
        val wake = onset + 8 * 3600
        // scrolling from 45 min before sleep until 5 min before; phone again 10 min after waking for 10 min
        val ev = listOf(on(onset - 45 * m), off(onset - 5 * m), on(wake + 10 * m), off(wake + 20 * m))
        val n = ScreenTime.night(ev, onset, wake)
        assertEquals(40, n.beforeMin)
        assertEquals(10, n.afterMin)
        assertTrue(n.late)
        assertFalse(ScreenTime.night(listOf(on(onset - 20 * m), off(onset - 5 * m)), onset, wake).late)
    }
}
