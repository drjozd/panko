package panko.core

/**
 * Warmer / colder from Bluetooth signal strength (RSSI, in dBm) while you look for the ring.
 *
 * RSSI is noisy: a hand, a body or a cushion between phone and ring moves it by 5–10 dB. So the level is the median of
 * the last [windowMs] of readings, and a direction is only announced once the level has moved [stepDb] from where the
 * last announcement left it, for at least [confirmMs]. The direction is shown for [holdMs], then it settles back to [Trend.STEADY].
 * Times are monotonic milliseconds.
 */
class Proximity(
    private val windowMs: Long = 3_000,
    private val stepDb: Double = 4.0,
    /** The move must last this long before it's announced, so one lucky reading can't flip it. */
    private val confirmMs: Long = 600,
    private val holdMs: Long = 4_000,
    private val lostMs: Long = 8_000,
) {
    enum class Trend { SEARCHING, WARMER, COLDER, STEADY, LOST }

    /** Rough bands. Only a guide: the ring's tiny antenna and whatever is around it matter more than metres. */
    enum class Zone(val label: String) {
        NONE("Not heard yet"),
        HERE("Within arm's reach"),
        CLOSE("A couple of metres"),
        ROOM("In this room or the next"),
        FAR("Far, or behind walls"),
    }

    data class Reading(
        val trend: Trend,
        /** Smoothed signal, dBm; null until the ring has been heard. */
        val dbm: Int?,
        val zone: Zone,
        /** 0 (faint) … 1 (right next to it), for a meter and the beep rate. */
        val strength: Float,
        /** The strongest level heard so far, dBm. */
        val bestDbm: Int?,
        /** Milliseconds since the ring was last heard; -1 if never. */
        val sinceHeardMs: Long,
    )

    private val samples = ArrayDeque<Pair<Long, Int>>()
    private var ref: Double? = null
    private var trend = Trend.STEADY
    private var trendAt = 0L
    private var lastHeard = -1L
    private var best: Double? = null
    private var pending = Trend.STEADY
    private var pendingSince = 0L

    fun reset() { samples.clear(); ref = null; trend = Trend.STEADY; trendAt = 0; lastHeard = -1; best = null; pending = Trend.STEADY }

    fun add(dbm: Int, tMs: Long) {
        // 127 means "unknown" on Android; anything above 0 is not a real reading
        if (dbm >= 0 || dbm < -127) return
        samples.addLast(tMs to dbm)
        lastHeard = tMs
        while (samples.isNotEmpty() && tMs - samples.first().first > windowMs) samples.removeFirst()
        val level = level() ?: return
        best = maxOf(best ?: level, level)
        val r = ref
        // the first reference needs a few readings: one sample alone is as likely 5 dB off as not
        if (r == null) { if (samples.size >= MIN_SAMPLES) ref = level; return }
        val move = when {
            level - r >= stepDb -> Trend.WARMER
            r - level >= stepDb -> Trend.COLDER
            else -> Trend.STEADY
        }
        if (move != pending) { pending = move; pendingSince = tMs }
        if (move != Trend.STEADY && tMs - pendingSince >= confirmMs) {
            trend = move; trendAt = tMs; ref = level; pending = Trend.STEADY
        }
    }

    fun read(tMs: Long): Reading {
        if (lastHeard < 0) return Reading(Trend.SEARCHING, null, Zone.NONE, 0f, null, -1)
        val since = tMs - lastHeard
        val level = if (since > lostMs) null else level()
        val t = when {
            level == null -> Trend.LOST
            trend != Trend.STEADY && tMs - trendAt <= holdMs -> trend
            else -> Trend.STEADY
        }
        return Reading(t, level?.let { Math.round(it).toInt() }, level?.let(::zone) ?: Zone.NONE,
            level?.let(::strength) ?: 0f, best?.let { Math.round(it).toInt() }, since)
    }

    private fun level(): Double? {
        if (samples.isEmpty()) return null
        val v = samples.map { it.second }.sorted()
        val n = v.size
        return if (n % 2 == 1) v[n / 2].toDouble() else (v[n / 2 - 1] + v[n / 2]) / 2.0
    }

    companion object {
        private const val MIN_SAMPLES = 5

        fun zone(dbm: Double) = when {
            dbm >= -60 -> Zone.HERE
            dbm >= -72 -> Zone.CLOSE
            dbm >= -85 -> Zone.ROOM
            else -> Zone.FAR
        }

        /** -100 dBm → 0, -45 dBm → 1. */
        fun strength(dbm: Double) = ((dbm + 100) / 55.0).coerceIn(0.0, 1.0).toFloat()

        /** Geiger-counter pacing: a beep every 1.6 s when faint, every 0.15 s when right next to it. */
        fun beepEveryMs(strength: Float) = (1_600 - 1_450 * strength.coerceIn(0f, 1f)).toLong()
    }
}
