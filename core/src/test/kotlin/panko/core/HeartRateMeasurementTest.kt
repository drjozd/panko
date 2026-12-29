package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeartRateMeasurementTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test fun oneByteValue() = assertEquals(148, HeartRateMeasurement.parse(b(0x00, 148)))
    @Test fun oneByteValueWithBeatIntervalsAfterIt() = assertEquals(72, HeartRateMeasurement.parse(b(0x10, 72, 0x40, 0x03)))
    @Test fun twoByteValue() = assertEquals(180, HeartRateMeasurement.parse(b(0x01, 180, 0)))
    @Test fun noValueYet() { assertNull(HeartRateMeasurement.parse(b(0x00, 0))); assertNull(HeartRateMeasurement.parse(b(0x01, 0x2c, 0x01))) }
    @Test fun tooShort() { assertNull(HeartRateMeasurement.parse(b(0x00))); assertNull(HeartRateMeasurement.parse(b(0x01, 80))); assertNull(HeartRateMeasurement.parse(b())) }
}
