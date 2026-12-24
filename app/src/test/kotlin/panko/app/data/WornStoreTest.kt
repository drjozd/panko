package panko.app.data

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class WornStoreTest {
    private val t0 = 1_796_000_000L - 1_796_000_000L % 300

    private class MapStore(val m: Map<MinuteKind, Map<Long, Int>>, var marks: List<NotWorn> = emptyList(), val spots: List<Reading> = emptyList()) : HealthStore {
        override fun notWorn(fromUtc: Long, toUtc: Long) = marks.filter { it.toUtc > fromUtc && it.fromUtc < toUtc }
        override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long) = m[kind].orEmpty().filterKeys { it in fromUtc until toUtc }
        override fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int) = spots.filter { it.kind == kind.key && it.utc in fromUtc until toUtc }
        override fun latest(kind: ReadingKind): Reading? = null
        override fun dailyTotals(day: LocalDate): DailyTotals? = null
        override fun tags(from: LocalDate, toInclusive: LocalDate) = emptyList<Tag>()
        override val historyCompleteUtc = 0L
    }

    /** Two hours: worn for the first hour (35 °C), on the bedside table for the second (22 °C, 157 bpm). */
    private val store = MapStore(mapOf(
        MinuteKind.TEMPERATURE to (0 until 24).associate { i -> (t0 + i * 300L) to if (i < 12) 35_00 else 22_00 },
        MinuteKind.HEART_RATE to (0 until 120).associate { i -> (t0 + i * 60L) to if (i < 60) 64 else 157 },
        MinuteKind.STEPS to (0 until 120).associate { i -> (t0 + i * 60L) to 0 },
    ))

    @Test fun heartRatesOffTheFingerAreLeftOut() {
        val hr = WornStore(store).minutes(MinuteKind.HEART_RATE, t0, t0 + 7200)
        assertEquals(setOf(64), hr.values.toSet())
        // the 15 minutes before the first cold reading count as cooling down
        assertEquals(60 - 15, hr.size)
    }

    @Test fun otherKindsPassUntouched() {
        assertEquals(120, WornStore(store).minutes(MinuteKind.STEPS, t0, t0 + 7200).size)
        assertEquals(24, WornStore(store).minutes(MinuteKind.TEMPERATURE, t0, t0 + 7200).size)
    }

    @Test fun aColdReadingJustOutsideTheRangeStillCounts() {
        // asking only for the last worn minutes: the cold reading at +60 min lies after the range but covers them
        val hr = WornStore(store).minutes(MinuteKind.HEART_RATE, t0 + 50 * 60, t0 + 60 * 60)
        assertEquals(0, hr.size)
    }

    /** A warm ring that was not on a finger (in a pocket): only the wearer can say so. */
    private val warm = mapOf(
        MinuteKind.TEMPERATURE to (0 until 24).associate { i -> (t0 + i * 300L) to 35_00 },
        MinuteKind.HEART_RATE to (0 until 120).associate { i -> (t0 + i * 60L) to if (i < 60) 64 else 157 },
        MinuteKind.STEPS to (0 until 120).associate { i -> (t0 + i * 60L) to 3 },
    )

    @Test fun aStretchMarkedNotWornIsLeftOutAndComesBack() {
        val s = MapStore(warm, listOf(NotWorn(t0 + 3600, t0 + 7200, 1)))
        val hr = WornStore(s).minutes(MinuteKind.HEART_RATE, t0, t0 + 7200)
        assertEquals(60, hr.size); assertEquals(setOf(64), hr.values.toSet())
        assertEquals(120, WornStore(s).minutes(MinuteKind.STEPS, t0, t0 + 7200).size)   // steps are not readings of the finger
        s.marks = emptyList()                                                          // undo
        assertEquals(120, WornStore(s).minutes(MinuteKind.HEART_RATE, t0, t0 + 7200).size)
    }

    @Test fun readingsYouStartedInAMarkedStretchGoToo() {
        val spots = listOf(t0 + 600, t0 + 4000).map { Reading(it, ReadingKind.HEART_RATE_SPOT.key, 70, null, null, null) } + Reading(t0 + 4000, ReadingKind.BATTERY.key, 80, null, null, null)
        val s = WornStore(MapStore(warm, listOf(NotWorn(t0 + 3600, t0 + 7200, 1)), spots))
        assertEquals(listOf(t0 + 600), s.readings(ReadingKind.HEART_RATE_SPOT, t0, t0 + 7200).map { it.utc })
        assertEquals(1, s.readings(ReadingKind.BATTERY, t0, t0 + 7200).size)
    }
}
