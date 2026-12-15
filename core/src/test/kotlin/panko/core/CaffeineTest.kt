package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaffeineTest {
    private val h = 3600L

    @Test fun halvesEveryHalfLife() {
        val d = listOf(Caffeine.Dose(0, 100))
        assertEquals(100.0, Caffeine.level(d, 0), 0.01)
        assertEquals(50.0, Caffeine.level(d, 5 * h), 0.01)
        assertEquals(25.0, Caffeine.level(d, 10 * h), 0.01)
        assertEquals(50.0, Caffeine.level(d, 3 * h, 3), 0.01)
        // not yet drunk
        assertEquals(0.0, Caffeine.level(d, -60), 0.01)
    }

    @Test fun cutoffLeavesTheBedtimeLevelUnderTheLimit() {
        val bed = 22 * h
        // a 95 mg coffee at 08:00
        val doses = listOf(Caffeine.Dose(8 * h, 95))
        val p = Caffeine.plan(doses, 10 * h, bed, 95)
        val cut = p.cutoffUtc!!
        assertTrue(cut < bed)
        // one more coffee at the cut-off lands at or under the limit; 15 minutes later lands over it
        assertTrue(Caffeine.level(doses + Caffeine.Dose(cut, 95), bed) <= Caffeine.BEDTIME_LIMIT_MG + 0.01)
        assertTrue(Caffeine.level(doses + Caffeine.Dose(cut + 900, 95), bed) > Caffeine.BEDTIME_LIMIT_MG)
        assertEquals(0L, cut % 300)
        assertEquals(Math.round(95 * Math.pow(0.5, 14 / 5.0)).toInt(), p.bedtimeMg)
    }

    @Test fun nothingMoreFitsWhenAlreadyOver() {
        val p = Caffeine.plan(listOf(Caffeine.Dose(20 * h, 200)), 20 * h, 22 * h, 95)
        assertNull(p.cutoffUtc)
        assertTrue(p.overAlready)
        assertEquals(200, p.nowMg)
    }

    @Test fun aSmallDrinkFitsRightUpToBedtime() {
        val p = Caffeine.plan(emptyList(), 10 * h, 22 * h, 40)
        assertEquals(22 * h, p.cutoffUtc)
    }

    @Test fun drinksByName() {
        assertEquals(Caffeine.Drink.ENERGY, Caffeine.Drink.byLabel("energy drink"))
        assertNull(Caffeine.Drink.byLabel("Late coffee"))
    }
}
