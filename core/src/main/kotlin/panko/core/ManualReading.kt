package panko.core

/**
 * A measurement you took with another device (an ear thermometer, a cuff, a scale, a fingertip oximeter) and typed
 * into Panko, with what was going on at the time. These are the reference points Panko calibrates the ring against
 * ([BodyTemperature], [RingAgreement]); they also go to backups and, where a record type exists, Health Connect.
 *
 * [value] is in the kind's unit (°C, bpm, %, mmHg systolic, kg); [value2] is the diastolic pressure. [ringChip] is
 * the ring's chip temperature at that moment (°C), filled in by the app when the ring had one; it is what
 * [BodyTemperature] pairs your temperature with.
 */
data class ManualReading(
    val id: Long = 0,
    val utc: Long,
    val kind: Kind,
    val value: Double,
    val value2: Double? = null,
    val site: Site? = null,
    val posture: Posture? = null,
    val context: Set<Context> = emptySet(),
    val note: String = "",
    val ringChip: Double? = null,
    val enteredUtc: Long = utc,
) {
    enum class Kind(val key: String, val label: String, val unit: String, val range: ClosedFloatingPointRange<Double>, val decimals: Int) {
        TEMPERATURE("temperature", "Temperature", "°C", 34.0..43.0, 1),
        HEART_RATE("heart_rate", "Heart rate", "bpm", 25.0..250.0, 0),
        SPO2("spo2", "Blood oxygen", "%", 70.0..100.0, 0),
        /** [value] systolic, [value2] diastolic. */
        BLOOD_PRESSURE("blood_pressure", "Blood pressure", "mmHg", 60.0..260.0, 0),
        WEIGHT("weight", "Weight", "kg", 20.0..300.0, 1);

        companion object { fun of(key: String?): Kind? = values().firstOrNull { it.key == key } }
    }

    /** Where a temperature was taken. Ear is the default: it follows core temperature closely and quickly. */
    enum class Site(val key: String, val label: String) {
        EAR("ear", "Ear"), FOREHEAD("forehead", "Forehead"), MOUTH("mouth", "Mouth"), ARMPIT("armpit", "Armpit");
        companion object { fun of(key: String?): Site? = values().firstOrNull { it.key == key } }
    }

    enum class Posture(val key: String, val label: String) {
        LYING("lying", "Lying down"), SITTING("sitting", "Sitting"), STANDING("standing", "Standing"), MOVING("moving", "Walking about");
        companion object { fun of(key: String?): Posture? = values().firstOrNull { it.key == key } }
    }

    /** What might have moved the numbers. Each label says the time it covers, so entries stay comparable. */
    enum class Context(val key: String, val label: String) {
        ATE_DRANK("ate", "Ate or drank (30 min)"),
        EXERCISED("exercise", "Exercised (1 h)"),
        ALCOHOL("alcohol", "Alcohol (12 h)"),
        UNWELL("unwell", "Feeling unwell"),
        JUST_WOKE("woke", "Just woke up"),
        COLD_HANDS("cold_hands", "Cold hands"),
        HOT_ROOM("hot", "Hot room or shower");
        companion object { fun of(key: String?): Context? = values().firstOrNull { it.key == key } }
    }

    /** The context as stored: keys joined by commas, in a fixed order. */
    val contextKeys: String get() = Context.values().filter { it in context }.joinToString(",") { it.key }

    /** Null when the entry can be saved, otherwise what to fix, in plain words. */
    fun problem(nowUtc: Long): String? = when {
        value.isNaN() -> "Enter a ${kind.label.lowercase()}"
        value !in kind.range -> "${kind.label} should be between ${fmt(kind.range.start)} and ${fmt(kind.range.endInclusive)} ${kind.unit}"
        kind == Kind.BLOOD_PRESSURE && (value2 == null || value2.isNaN()) -> "Enter both numbers: the top one and the bottom one"
        kind == Kind.BLOOD_PRESSURE && value2!! !in 30.0..160.0 -> "The bottom number should be between 30 and 160 mmHg"
        kind == Kind.BLOOD_PRESSURE && value2!! >= value -> "The top number should be the larger one"
        utc > nowUtc + 120 -> "That time is in the future"
        utc < nowUtc - MAX_BACK_S -> "Readings can go back up to 30 days"
        else -> null
    }

    /** "36.8 °C", "118/76 mmHg". */
    val display: String get() = when (kind) {
        Kind.BLOOD_PRESSURE -> "${value.toInt()}/${value2?.toInt() ?: "–"} ${kind.unit}"
        Kind.SPO2 -> "${value.toInt()}%"
        else -> "%.${kind.decimals}f ${kind.unit}".format(value)
    }

    companion object {
        const val MAX_BACK_S = 30 * 86_400L
        fun contextOf(keys: String?): Set<Context> = keys.orEmpty().split(",").mapNotNull { Context.of(it.trim()) }.toSet()
        private fun fmt(v: Double) = if (v == Math.floor(v)) v.toInt().toString() else v.toString()
    }
}
