package panko.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.app.data.HealthStore
import panko.app.data.MinuteKind
import panko.app.data.ScreenEngine
import panko.app.data.ScreenInputs
import panko.app.data.SyntheticStore
import panko.core.SyntheticLife

/** What the view model relies on: the night cache stays honest and "today" moves with the clock. */
class ScreenEngineTest {
    private val f = Fixtures
    private fun engine() = ScreenEngine(SyntheticStore(SyntheticLife(f.zone), f.evening), f.zone)

    @Test fun changingSleepNeedRescoresNights() {
        val e = engine()
        val before = e.compute(ScreenInputs(f.settings), f.evening).sleep!!.night!!.score.value
        val after = e.compute(ScreenInputs(f.settings.copy(sleepNeedMin = 9 * 60)), f.evening).sleep!!.night!!.score.value
        assertTrue("needing more sleep lowers the score ($before → $after)", after < before)
    }

    @Test fun aSyncRescoresOnlyTheDaysTheRingStillHas() {
        var queries = 0
        val inner = SyntheticStore(SyntheticLife(f.zone), f.evening)
        val counting = object : HealthStore by inner {
            override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> { queries++; return inner.minutes(kind, fromUtc, toUtc) }
        }
        val e = ScreenEngine(counting, f.zone)
        fun cost(version: Long, store: Long = 0): Int { val q = queries; e.compute(ScreenInputs(f.settings, dataVersion = version, storeVersion = store), f.evening); return queries - q }
        val cold = cost(1)
        val warm = cost(1)
        val afterSync = cost(2)
        val afterRestore = cost(2, store = 1)
        assertTrue("cached pass is cheaper ($warm vs $cold)", warm < cold)
        assertTrue("a sync rescored only the recent week ($warm < $afterSync < $cold)", afterSync in (warm + 1) until cold)
        assertEquals("a restore rescored everything", cold, afterRestore)
    }

    @Test fun followingTodayMovesPastMidnight() {
        val e = engine()
        val tonight = e.compute(ScreenInputs(f.settings), f.evening)
        val nextMorning = e.compute(ScreenInputs(f.settings), f.evening + 12 * 3600)
        assertEquals(f.today, tonight.sleep!!.date)
        assertEquals(f.today.plusDays(1), nextMorning.sleep!!.date)
        // a day picked explicitly stays put
        val picked = e.compute(ScreenInputs(f.settings, sleepDate = f.today.minusDays(2)), f.evening + 12 * 3600)
        assertEquals(f.today.minusDays(2), picked.sleep!!.date)
        assertNotEquals(picked.sleep!!.date, nextMorning.sleep!!.date)
    }
}
