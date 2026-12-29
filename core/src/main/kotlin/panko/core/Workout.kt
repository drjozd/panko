package panko.core

import kotlin.math.roundToInt

/**
 * A workout: a stretch you started and stopped yourself, with the heart rate [WorkoutHeart] worked out every few
 * seconds from the ring's raw pulse.
 */
object Workout {
    enum class Kind(val label: String) { WALK("Walk"), RUN("Run"), RIDE("Ride"), OTHER("Workout"),
        /** A whole day recorded for study, started from the Developer page: not offered as a workout. */
        DAY("All day"),
        /** Continuous reading (a setting, off by default): the stream kept on through the day and saved in half-hour pieces. Not offered as a workout. */
        CONTINUOUS("Continuous") }

    /** One kept value: seconds since the start, beats a minute, and whether it was carried on rather than measured. */
    data class Point(val s: Int, val bpm: Int, val held: Boolean)

    data class Record(val id: Long = 0, val kind: Kind, val startUtc: Long, val endUtc: Long, val points: List<Point>, val steps: Int = 0) {
        val seconds: Int get() = (endUtc - startUtc).toInt().coerceAtLeast(0)
        val summary: Summary get() = summarise(points, seconds)
    }

    /** [covered]: the share of the workout with a measured (not held) value, 0..1. */
    data class Summary(val avg: Int?, val max: Int?, val min: Int?, val covered: Float)

    /**
     * A record as one value a minute, for a chart of the whole day: the median of each minute's measured (not held)
     * points, at the start of that minute (UTC seconds), in time order. Minutes without a measured point are left out.
     */
    fun perMinute(r: Record): List<Pair<Long, Int>> = r.points.filter { !it.held }
        .groupBy { (r.startUtc + it.s).let { t -> t - Math.floorMod(t, 60L) } }
        .map { (t, ps) -> t to ps.map { it.bpm }.sorted().let { v -> v[v.size / 2] } }.sortedBy { it.first }

    /** A value is kept every this many seconds. */
    const val POINT_EVERY_S = 5

    fun summarise(points: List<Point>, seconds: Int): Summary {
        val real = points.filter { !it.held }
        if (real.isEmpty()) return Summary(null, null, null, 0f)
        val slots = (seconds / POINT_EVERY_S).coerceAtLeast(1)
        return Summary(real.map { it.bpm }.average().roundToInt(), real.maxOf { it.bpm }, real.minOf { it.bpm },
            (real.size.toFloat() / slots).coerceAtMost(1f))
    }

    /** The highest heart rate to expect at [age] (Tanaka 2001: 208 - 0.7 x age). An estimate: people differ by ten or more. */
    fun maxHeartRate(age: Int): Int = (208 - 0.7 * age.coerceIn(10, 100)).roundToInt()

    /** Zone 1-5 by share of [maxHr] (50, 60, 70, 80, 90 %), 0 under half. */
    fun zone(bpm: Int, maxHr: Int): Int = when {
        maxHr <= 0 -> 0
        bpm * 10 >= maxHr * 9 -> 5
        bpm * 10 >= maxHr * 8 -> 4
        bpm * 10 >= maxHr * 7 -> 3
        bpm * 10 >= maxHr * 6 -> 2
        bpm * 10 >= maxHr * 5 -> 1
        else -> 0
    }

    val zoneNames = listOf("Easy", "Warm-up", "Fat burn", "Cardio", "Hard", "Peak")

    /** Seconds in each zone (index 0-5), from the measured points. */
    fun zoneSeconds(points: List<Point>, maxHr: Int): IntArray {
        val out = IntArray(6)
        for (p in points) if (!p.held) out[zone(p.bpm, maxHr)] += POINT_EVERY_S
        return out
    }

    /** Points as text for one database cell: "s:bpm" or "s:bpm~" (held), comma separated. */
    fun encode(points: List<Point>): String = points.joinToString(",") { "${it.s}:${it.bpm}${if (it.held) "~" else ""}" }

    fun decode(text: String?): List<Point> = text.orEmpty().split(',').mapNotNull { part ->
        val held = part.endsWith("~")
        val bits = part.removeSuffix("~").split(':')
        val s = bits.getOrNull(0)?.toIntOrNull(); val bpm = bits.getOrNull(1)?.toIntOrNull()
        if (bits.size == 2 && s != null && bpm != null && s >= 0 && bpm in 30..230) Point(s, bpm, held) else null
    }
}
