package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DayShapeTest {
    private fun night(min: Int, vararg up: IntRange) = IntArray(min) { m -> if (up.any { m in it }) SleepScorer.AWAKE else SleepScorer.LIGHT }

    @Test fun aFullNightIsFullAndEven() {
        for (v in DayShape.sleep(480, 480, night(480))) assertEquals(1f, v, 0.001f)
        for (v in DayShape.sleep(240, 480, night(240))) assertEquals(0.5f, v, 0.001f)
        assertEquals(DayShape.MOST, DayShape.sleep(700, 480, night(700))[7], 0.001f)
    }

    @Test fun aLongWakeUpCutsANotchWhereItHappened() {
        val v = DayShape.sleep(460, 460, night(480, 240..259))
        assertEquals(0.45f, v[20], 0.05f)
        assertEquals(1f, v[10], 0.001f); assertEquals(1f, v[30], 0.001f)
        assertTrue("four minutes up is not a notch", DayShape.sleep(476, 476, night(480, 240..243)).all { it > 0.999f })
    }

    @Test fun theHeartIsHeldAgainstYourOwnUsual() {
        val usual = List(8) { List<Double?>(48) { 60.0 } }
        fun at(bpm: Double) = DayShape.heart(List(48) { bpm }, usual)
        assertEquals(1f, at(60.0).first[5], 0.001f); assertEquals(0, at(60.0).second)
        assertEquals(0.7f, at(65.0).first[5], 0.001f); assertEquals(5, at(65.0).second)
        assertTrue(at(50.0).first[5] in 1.05f..DayShape.MOST)
        assertEquals(0.22f, at(95.0).first[5], 0.001f)
    }

    @Test fun withoutAUsualOrReadingsTheHeartIsOpen() {
        val (cells, delta) = DayShape.heart(List(48) { 60.0 }, List(4) { List(48) { 60.0 } })
        assertTrue(cells.all { it.isNaN() }); assertNull(delta)
        // the ring came off for the second half
        val half = DayShape.heart(List(48) { if (it < 24) 60.0 else null }, List(8) { List(48) { 60.0 } }).first
        assertEquals(1f, half[5], 0.001f); assertTrue(half[35].isNaN())
    }

    @Test fun theCurveIsTheMedianAroundEachMoment() {
        val hr = (0L until 240).associate { it * 60 to if (it == 100L) 170 else 58 }
        val c = DayShape.curve(0, 240 * 60, hr)
        assertEquals(24, c.size); assertTrue(c.all { it == 58.0 })
        assertTrue(DayShape.curve(0, 240 * 60, mapOf(0L to 58)).all { it == null })
    }

    @Test fun stepsSpreadOutAreEvenAndSittingDips() {
        val spread = DayShape.steps(10_000, 10_000, IntArray(24) { if (it >= 6) 556 else 0 }, 24f)
        for (v in spread) assertEquals(1f, v, 0.001f)
        val once = DayShape.steps(10_000, 10_000, IntArray(24) { if (it == 12) 10_000 else 0 }, 24f)
        assertTrue(once.max() > 0.7f && once.min() < 0.51f)
    }

    @Test fun hoursToComeAreEmpty() {
        val v = DayShape.steps(5_000, 10_000, IntArray(24) { 500 }, 15f)
        assertTrue(v[19] > 0.4f); assertEquals(0f, v[21], 0f); assertEquals(0f, v[39], 0f)
        assertTrue("before six", DayShape.steps(300, 10_000, IntArray(24), 3f).all { it == 0f })
        assertTrue("a rest day asks for nothing", DayShape.steps(0, null, IntArray(24), 15f)[5] == 1f)
        assertEquals(0.5f, DayShape.steps(5_000, 10_000, null, 15f)[5], 0.001f)
        // just into an hour, the front doesn't sag
        assertTrue(DayShape.steps(5_000, 10_000, IntArray(24) { if (it == 14) 120 else 500 }, 14.25f)[17] > 0.45f)
    }
}
