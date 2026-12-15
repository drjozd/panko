package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepStagerTest {
    // A made-up 6-hour night (no real person's data): heart rate every 10 minutes drifting down with a 90-minute swing,
    // awake for minutes 100-104. Expected values from the Python fit the coefficients came from (scratch script final.py).
    private val readings = mapOf(0 to 62, 10 to 65, 20 to 63, 30 to 63, 40 to 63, 50 to 61, 60 to 58, 70 to 58, 80 to 57,
        90 to 60, 100 to 62, 110 to 65, 120 to 64, 130 to 60, 140 to 60, 150 to 55, 160 to 54, 170 to 55, 180 to 58,
        190 to 59, 200 to 61, 210 to 62, 220 to 59, 230 to 57, 240 to 54, 250 to 49, 260 to 55, 270 to 57, 280 to 60,
        290 to 58, 300 to 63, 310 to 58, 320 to 54, 330 to 53, 340 to 53, 350 to 52)
    private val asleep = BooleanArray(360) { it !in 100 until 105 }

    @Test fun matchesTheFit() {
        val s = SleepStager.stage(asleep, readings)
        val sleeping = s.filterIndexed { i, _ -> asleep[i] }
        val expected = "DDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDDLDDDDDDDDDDDDDDLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLLRRRRRRRRRRRRRRRRRRRRLLLRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRRLLRRRRRRRRRRRRRRRRRRRRRRRRRRRRRR"
        assertEquals(expected, sleeping.joinToString("") { when (it) { SleepScorer.DEEP -> "D"; SleepScorer.REM -> "R"; else -> "L" } })
        assertTrue((100 until 105).all { s[it] == SleepScorer.AWAKE })
    }

    @Test fun sharesHoldWithoutHeartRate() {
        val s = SleepStager.stage(asleep, emptyMap())
        val m = asleep.count { it }
        assertEquals(Math.round(SleepStager.DEEP_SHARE * m).toInt(), s.count { it == SleepScorer.DEEP })
        assertEquals(Math.round(SleepStager.REM_SHARE * m).toInt(), s.count { it == SleepScorer.REM })
        // deep early, REM late: the usual shape of a night
        assertTrue(s.indexOfFirst { it == SleepScorer.DEEP } < s.indexOfFirst { it == SleepScorer.REM })
    }

    @Test fun allAwakeStaysAwake() {
        assertTrue(SleepStager.stage(BooleanArray(30), mapOf(0 to 60)).all { it == SleepScorer.AWAKE })
    }
}
