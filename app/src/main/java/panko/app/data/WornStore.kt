package panko.app.data

import panko.core.OffFinger

/**
 * [inner] as the analysis should see it: heart rates, sleep codes and rest-window values from when the ring lay off
 * the finger are left out. Off the finger is: chip under 30 °C with no steps just before (see [OffFinger]), or a stretch you marked as not worn
 * ([HealthStore.notWorn]); there the heart-rate and oxygen readings you started go too. Nothing stored is changed, so
 * a better rule later applies to the old data too, and taking a mark away brings its readings back.
 */
class WornStore(private val inner: HealthStore) : HealthStore by inner {
    override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> {
        var values = inner.minutes(kind, fromUtc, toUtc)
        if (kind !in WORN_ONLY || values.isEmpty()) return values
        val marked = marked(fromUtc, toUtc)
        if (marked.isNotEmpty()) values = values.filterKeys { t -> marked.none { t >= it.fromUtc && t < it.toUtc } }
        val temps = inner.minutes(MinuteKind.TEMPERATURE, fromUtc - OffFinger.WARMING_S, toUtc + OffFinger.COOLING_S)
        val off = OffFinger.spans(temps, inner.minutes(MinuteKind.STEPS, fromUtc - OffFinger.WARMING_S - OffFinger.MOVING_S, toUtc + OffFinger.COOLING_S + 60))
        if (off.isEmpty()) return values
        return values.filterKeys { !OffFinger.covers(off, it) }
    }

    override fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int): List<Reading> {
        val all = inner.readings(kind, fromUtc, toUtc, limit)
        if (kind !in WORN_ONLY_READINGS || all.isEmpty()) return all
        val marked = marked(fromUtc, toUtc)
        return if (marked.isEmpty()) all else all.filter { r -> marked.none { r.utc >= it.fromUtc && r.utc < it.toUtc } }
    }

    private fun marked(fromUtc: Long, toUtc: Long) = try { inner.notWorn(fromUtc, toUtc) } catch (_: Exception) { emptyList() }

    companion object {
        val WORN_ONLY = setOf(
            MinuteKind.HEART_RATE, MinuteKind.SLEEP_CODE,
            MinuteKind.REST_WINDOW, MinuteKind.REST_HRV, MinuteKind.REST_HEART_RATE,
            MinuteKind.BREATHS_X4, MinuteKind.IRREGULAR_PCT, MinuteKind.OXYGEN,
        )
        val WORN_ONLY_READINGS = setOf(ReadingKind.HEART_RATE_SPOT, ReadingKind.SPO2)
    }
}
