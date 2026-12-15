package panko.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** The old calibration setting still reads back, so its pairs can be moved into the database. */
class TempCalibrationTest {
    @Test fun survivesTheRoundTripAndSkipsDamagedEntries() {
        val c = TempCalibration(listOf(TempCalibration.Pair(1, 32.2, 36.6), TempCalibration.Pair(2, 37.4, 36.8)))
        assertEquals(c, TempCalibration.decode(c.encode()))
        assertEquals(1, TempCalibration.decode("1,32.0,36.5;broken;2,x,36").pairs.size)
        assertEquals(0, TempCalibration.decode(null).pairs.size)
    }
}
