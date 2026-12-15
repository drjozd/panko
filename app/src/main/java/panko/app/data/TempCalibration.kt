package panko.app.data

/**
 * Where the first temperature calibration kept its thermometer readings (in settings, at most ten). Since 11 Dec
 * 2026 they live in the database as your readings ([panko.core.ManualReading]) and [panko.core.BodyTemperature]
 * learns from them; this only reads the old setting so the app can move them over once (PankoApp's repairs).
 */
data class TempCalibration(val pairs: List<Pair> = emptyList()) {
    data class Pair(val atUtc: Long, val chip: Double, val body: Double)

    fun encode(): String = pairs.joinToString(";") { "${it.atUtc},${it.chip},${it.body}" }

    companion object {
        fun decode(s: String?): TempCalibration = TempCalibration(s.orEmpty().split(";").mapNotNull { e ->
            val f = e.split(",").takeIf { it.size == 3 } ?: return@mapNotNull null
            Pair(f[0].toLongOrNull() ?: return@mapNotNull null, f[1].toDoubleOrNull() ?: return@mapNotNull null, f[2].toDoubleOrNull() ?: return@mapNotNull null)
        })
    }
}
