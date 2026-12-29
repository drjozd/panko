package panko.core

/**
 * The Bluetooth standard's Heart Rate Measurement (service 180D, characteristic 2A37), as sports watches and chest
 * straps broadcast it: a flags byte, then the heart rate as one byte, or two (little-endian) when flag bit 0 is set.
 * What follows (energy, beat intervals) is not read.
 */
object HeartRateMeasurement {
    /** Beats a minute, or null when the packet is too short or the value is not a heart rate (0 = the sensor has none yet). */
    fun parse(p: ByteArray): Int? {
        if (p.size < 2) return null
        val wide = p[0].toInt() and 1 != 0
        if (wide && p.size < 3) return null
        val bpm = if (wide) Bytes.u16(p, 1) else Bytes.u8(p, 1)
        return bpm.takeIf { it in 25..250 }
    }
}
