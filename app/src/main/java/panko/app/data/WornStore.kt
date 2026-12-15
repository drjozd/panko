package panko.app.data

import panko.core.OffFinger

/**
 * [inner] as the analysis should see it: heart rates, sleep codes and rest-window values from when the ring lay off
 * the finger (chip under 30 °C, see [OffFinger]) are left out. Nothing stored is changed, so a better rule later
 * applies to the old data too.
 */
class WornStore(private val inner: HealthStore) : HealthStore by inner {
    override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> {
        val values = inner.minutes(kind, fromUtc, toUtc)
        if (kind !in WORN_ONLY || values.isEmpty()) return values
        val temps = inner.minutes(MinuteKind.TEMPERATURE, fromUtc - OffFinger.WARMING_S, toUtc + OffFinger.COOLING_S)
        val off = OffFinger.spans(temps)
        if (off.isEmpty()) return values
        return values.filterKeys { !OffFinger.covers(off, it) }
    }

    companion object {
        val WORN_ONLY = setOf(
            MinuteKind.HEART_RATE, MinuteKind.SLEEP_CODE,
            MinuteKind.REST_WINDOW, MinuteKind.REST_HRV, MinuteKind.REST_HEART_RATE,
            MinuteKind.BREATHS_X4, MinuteKind.IRREGULAR_PCT, MinuteKind.OXYGEN,
        )
    }
}
