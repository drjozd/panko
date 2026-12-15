package panko.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.app.data.HealthStore
import panko.app.data.Insights
import panko.app.data.MinuteKind
import panko.app.data.ReadyCard
import panko.app.data.SleepCard
import panko.app.data.SyntheticStore
import panko.core.ActivityAnalysis
import panko.core.HeartRateProfile
import panko.core.SleepScorer
import panko.core.SyntheticLife

/** The screen state the app computes, checked against the synthetic person's known life. */
class InsightsTest {
    private val f = Fixtures

    @Test fun aNormalEveningHasEverything() {
        val t = f.insights().todayState(null, null, null)
        assertTrue("ready ${t.ready}", t.ready is ReadyCard.Ready)
        assertTrue(t.sleep is SleepCard.Night)
        assertTrue(t.activity.steps > 3000)
        assertNotNull(t.activity.hourly)
        assertNotNull(t.heart.restingHr)
        assertNotNull(t.heart.restingRange)
        assertNotNull(t.bedtime)
        // suggestions never repeat a tag already added today
        assertTrue(t.tagSuggestions.none { s -> t.tagsToday.any { it.name == s } })
    }

    @Test fun yourReadingsTeachTheTemperatureLineAndPairWithStoredChipMinutes() {
        val y = f.insights(typedIn = f.typedIn).heartState(f.today, 76, false).yours
        val m = y.temperature!!
        assertEquals(7, m.n)
        assertTrue("shallow: the ear hardly follows the chip (${m.slope})", m.slope < 0.3)
        assertEquals(36.6, m.estimate(36.0)!!.value, 0.2)
        assertEquals(f.typedIn.size, y.recent.size)
        assertTrue(y.recent.first().utc >= y.recent.last().utc)
        // a reading without its own chip value is paired with what the ring stored around it
        val noChip = f.typedIn.filter { it.kind == panko.core.ManualReading.Kind.TEMPERATURE }.map { it.copy(ringChip = null) }
        val paired = f.insights(typedIn = noChip).yourReadings()
        assertEquals(noChip.size, (paired.temperature?.n ?: 0) + paired.unpairedTemperatures)
        // no readings, nothing learnt
        assertNull(f.insights().yourReadings().temperature)
    }

    @Test fun missingStepHistorySaysWhyInsteadOfInventingANight() {
        val t = f.insights(noStepHistory = setOf(f.today, f.today.minusDays(1))).todayState(5000, 3600, 200)
        val none = t.sleep as SleepCard.None
        assertEquals(SleepScorer.NoNight.NO_STEP_HISTORY.message, none.reason)
        assertTrue(t.activity.steps >= 5000) // the live total and day totals still count
        assertNull(t.activity.hourly)
        assertTrue(t.ready is ReadyCard.Unavailable)
    }

    @Test fun ringInItsCaseIsNotANight() {
        val life = SyntheticLife(f.zone, caseNights = setOf(f.today))
        val i = Insights(SyntheticStore(life, f.evening), f.zone, f.settings, f.evening)
        assertEquals(SleepScorer.NoNight.NOT_WORN, i.sleepState(f.today).reason)
    }

    @Test fun sleepStateMatchesTheSyntheticNight() {
        val s = f.insights().sleepState(f.today)
        val truth = SyntheticLife(f.zone).plan(f.today)
        val n = s.night!!.night
        assertTrue(kotlin.math.abs(n.onsetUtc - truth.sleepStartUtc) <= 15 * 60)
        assertTrue(kotlin.math.abs(n.wakeUtc - truth.sleepEndUtc) <= 15 * 60)
        assertEquals(7, s.week.size)
        assertTrue(s.week.count { it.asleepMin != null } >= 6)
        assertNotNull(s.regularity)
        // deep sleep stays a believable share of the night, not most of it
        val deepShare = n.deepMin.toDouble() / n.asleepMin
        assertTrue("deep share $deepShare", deepShare in 0.08..0.35)
    }

    @Test fun heartStateHasThirtyNightsAndABand() {
        val h = f.insights().heartState(f.today, 76, false)
        assertEquals(30, h.restingTrend.size)
        assertTrue(h.restingTrend.count { it.second != null } >= 25)
        val band = h.restingRange!!
        assertTrue(band.low <= band.typical && band.typical <= band.high)
        assertEquals(HeartRateProfile.DETAILED, h.profile)
        assertNotNull(h.battery.fullChargeHours)
    }

    @Test fun commuteWalksAreFound() {
        val a = f.insights().activityState(f.today, null, null, null)
        val walks = a.day!!.bouts.filter { it.kind == ActivityAnalysis.Kind.WALK }
        assertTrue("walks ${a.day!!.bouts}", walks.size >= 2)
        assertEquals(7, a.week.size)
    }

    @Test fun settledNightsAreScoredOnce() {
        var queries = 0
        val inner = SyntheticStore(SyntheticLife(f.zone), f.evening)
        val counting = object : HealthStore by inner {
            override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> { queries++; return inner.minutes(kind, fromUtc, toUtc) }
        }
        val cache = HashMap<java.time.LocalDate, SleepScorer.Result>()
        Insights(counting, f.zone, f.settings, f.evening, cache).night(f.today.minusDays(3))
        val first = queries
        Insights(counting, f.zone, f.settings, f.evening, cache).night(f.today.minusDays(3))
        assertEquals("second look comes from the cache", first, queries)
    }
}
