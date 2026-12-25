package panko.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.app.data.HealthExport
import panko.app.data.HealthStore
import panko.app.data.Insights
import panko.app.data.MinuteKind
import panko.app.data.SyntheticStore
import panko.core.HeartRateProfile
import panko.core.SleepScorer
import panko.core.SyntheticLife

/** What goes to Health Connect, on the synthetic person's week. */
class HealthExportTest {
    private val f = Fixtures
    private val now = f.evening
    private val from = f.today.minusDays(3).atStartOfDay(f.zone).toEpochSecond()
    private fun synthetic() = SyntheticStore(SyntheticLife(f.zone), now, HeartRateProfile.DETAILED)

    private fun export(store: HealthStore) =
        HealthExport.items(store, Insights(store, f.zone, f.settings, now), f.zone, from, minOf(store.historyCompleteUtc, now))

    @Test fun everyKindIsThere() {
        val items = export(synthetic())
        val kinds = items.groupingBy { it::class.simpleName }.eachCount()
        for (k in listOf("HeartRate", "RestingHeartRate", "Hrv", "Breathing", "Oxygen", "Sleep", "Steps")) assertTrue("$k in $kinds", (kinds[k] ?: 0) > 0)
        // a key per item: writing again replaces instead of doubling
        assertEquals(items.size, items.map { it.key }.toSet().size)
        val nights = items.filterIsInstance<HealthExport.Sleep>()
        assertTrue(nights.size >= 2)
        for (n in nights) {
            assertEquals(n.startUtc, n.stages.first().first); assertEquals(n.endUtc, n.stages.last().second)
            assertTrue(n.stages.any { it.third == SleepScorer.REM })
        }
        items.filterIsInstance<HealthExport.Hrv>().forEach { assertTrue(it.rmssdMs in 1.0..HealthExport.HRV_MAX_MS) }
        items.filterIsInstance<HealthExport.Steps>().forEach { assertEquals(HealthExport.STEP_BLOCK_S, it.endUtc - it.startUtc); assertTrue(it.count > 0) }
    }

    @Test fun yourReadingsGoOutUnderTheirOwnKeys() {
        val store = SyntheticStore(SyntheticLife(f.zone), now, HeartRateProfile.DETAILED, typedIn = f.typedIn)
        val manual = export(store).filterIsInstance<HealthExport.Manual>()
        assertEquals(f.typedIn.count { it.utc >= from && it.utc < minOf(store.historyCompleteUtc, now) }, manual.size)
        assertEquals(HealthExport.key(manual.first().reading.id), manual.first().key)
    }

    @Test fun notWornStaysOut() {
        val base = synthetic()
        // the chip reads room temperature for six hours on the second day: the ring lay on a table
        val offFrom = f.today.minusDays(2).atTime(9, 0).atZone(f.zone).toEpochSecond()
        val offTo = offFrom + 6 * 3600
        val store = object : HealthStore by base {
            override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> =
                if (kind == MinuteKind.STEPS) base.minutes(kind, fromUtc, toUtc).filterKeys { it !in offFrom until offTo }   // a ring on a table takes no steps
                else if (kind != MinuteKind.TEMPERATURE) base.minutes(kind, fromUtc, toUtc)
                else base.minutes(kind, fromUtc, toUtc).filterKeys { it !in offFrom until offTo } +
                    (offFrom until offTo step 300).filter { it in fromUtc until toUtc }.associateWith { 24_00 }
        }
        val before = export(base).filterIsInstance<HealthExport.HeartRate>().flatMap { it.samples }.count { it.first in offFrom until offTo }
        assertTrue("the synthetic day has heart rate there ($before)", before > 10)
        val items = export(store)
        val inside = items.filterIsInstance<HealthExport.HeartRate>().flatMap { it.samples }.count { it.first in offFrom until offTo } +
            items.filterIsInstance<HealthExport.Hrv>().count { it.utc in offFrom until offTo } +
            items.filterIsInstance<HealthExport.Breathing>().count { it.utc in offFrom until offTo }
        assertEquals(0, inside)
    }

    @Test fun startsTwoDaysBackAtMostThirty() {
        assertEquals(now - 30 * 86_400L, HealthExport.from(0, now))
        assertEquals(now - 2 * 86_400L, HealthExport.from(now, now))
    }
}
