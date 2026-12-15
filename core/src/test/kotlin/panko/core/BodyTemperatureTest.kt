package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.core.ManualReading.Context
import panko.core.ManualReading.Kind
import panko.core.ManualReading.Site
import kotlin.random.Random

class BodyTemperatureTest {
    private fun ear(i: Int, chip: Double?, body: Double, vararg ctx: Context) =
        ManualReading(i.toLong(), 1_800_000_000L + i * 3600L, Kind.TEMPERATURE, body, site = Site.EAR, context = ctx.toSet(), ringChip = chip)

    @Test fun nothingToLearnFromWithoutPairs() {
        assertNull(BodyTemperature.fit(emptyList()))
        // no chip reading (ring off or not connected) and a ring off the finger don't pair
        assertNull(BodyTemperature.fit(listOf(ear(0, null, 36.6), ear(1, 24.0, 36.6))))
    }

    @Test fun oneReadingGivesAnEstimateMarkedLearningWithAWideRange() {
        val m = BodyTemperature.fit(listOf(ear(0, 37.6, 36.7)))!!
        val e = m.estimate(37.6)!!
        assertEquals(36.7, e.value, 1e-9)
        assertEquals(BodyTemperature.Confidence.LEARNING, e.confidence)
        assertTrue("a single reading can't be trusted closely: ±${e.plusMinus}", e.plusMinus > 0.5)
        assertFalse(m.estimate(39.5)!!.fever)
        assertNull(m.estimate(25.0))
    }

    /**
     * The real situation: the chip swings over several degrees while the ear barely moves. An offset model would put
     * them at 34 °C on a cool finger; the line stays near their real temperature.
     */
    @Test fun aSwingingChipAndASteadyEarLearnAShallowLine() {
        val rnd = Random(4)
        val chips = listOf(31.5, 33.0, 34.2, 35.5, 36.4, 37.2, 37.8, 38.1, 32.4, 36.9)
        val readings = chips.mapIndexed { i, c -> ear(i, c, 36.4 + 0.08 * (c - 35) + rnd.nextDouble(-0.1, 0.1)) }
        val m = BodyTemperature.fit(readings)!!
        assertTrue("slope ${m.slope}", m.slope in 0.0..0.2)
        val cool = m.estimate(31.5)!!
        assertTrue("on a cool finger ${cool.value}", cool.value in 35.9..36.4)
        val e = m.estimate(36.0)!!
        assertEquals(36.48, e.value, 0.15)
        assertEquals(BodyTemperature.Confidence.GOOD, e.confidence)
        assertTrue(m.typicalMiss!! < 0.2)
        assertNotNull(m.ringShare)
    }

    @Test fun moreReadingsNarrowTheRange() {
        val rnd = Random(9)
        val all = (0 until 12).map { i -> val c = 33.0 + rnd.nextDouble() * 5; ear(i, c, 36.2 + 0.3 * (c - 35) + rnd.nextDouble(-0.15, 0.15)) }
        val few = BodyTemperature.fit(all.take(3))!!.estimate(35.5)!!.plusMinus
        val many = BodyTemperature.fit(all)!!.estimate(35.5)!!.plusMinus
        assertTrue("$few → $many", many < few)
    }

    @Test fun theRangeWidensAwayFromWhereYouCalibrated() {
        val readings = (0 until 6).map { ear(it, 37.0 + it * 0.1, 36.6 + (it % 2) * 0.1) }
        val m = BodyTemperature.fit(readings)!!
        val near = m.estimate(37.2)!!; val far = m.estimate(32.0)!!
        assertTrue(far.plusMinus > near.plusMinus)
        assertTrue(far.outside); assertFalse(near.outside)
    }

    @Test fun aFeverIsCalledOnlyWhenTheWholeRangeIsWarm() {
        // calibrated on a fever day: chip and ear both high
        val readings = (0 until 5).map { ear(it, 37.0 + it * 0.3, 38.3 + it * 0.05) }
        val m = BodyTemperature.fit(readings)!!
        assertTrue(m.estimate(37.6)!!.fever)
        // a single warm reading is not enough
        assertFalse(BodyTemperature.fit(readings.take(1))!!.estimate(37.0)!!.fever)
    }

    @Test fun readingsTakenInAPoorStateCountLess() {
        val good = (0 until 4).map { ear(it, 35.0 + it, 36.5) }
        val bad = ear(9, 38.0, 38.5, Context.EXERCISED, Context.HOT_ROOM)
        val withBad = BodyTemperature.fit(good + bad)!!.estimate(38.0)!!.value
        val asIfGood = BodyTemperature.fit(good + bad.copy(context = emptySet()))!!.estimate(38.0)!!.value
        assertTrue("$withBad < $asIfGood", withBad < asIfGood)
    }

    @Test fun theMainSiteIsUsedAndOthersAreLeftOut() {
        val readings = (0 until 3).map { ear(it, 36.0, 36.6) } + ear(5, 36.0, 37.4).copy(site = Site.MOUTH)
        val m = BodyTemperature.fit(readings)!!
        assertEquals(3, m.n); assertEquals(Site.EAR, m.site)
    }

    @Test fun chipAtTakesTheMedianOfWornReadingsNearby() {
        val t = 1_800_000_000L
        val mins = mapOf(t - 900 to 30_00, t - 300 to 37_20, t to 37_40, t + 300 to 38_00, t + 600 to 25_00)
        assertEquals(37.4, BodyTemperature.chipAt(mins, t)!!, 1e-9)
        assertNull(BodyTemperature.chipAt(mapOf(t + 3600 to 37_00), t))
    }

    @Test fun ringAgreementIsRingMinusYours() {
        val r = RingAgreement.of(listOf(72.0 to 70.0, 65.0 to 64.0, 80.0 to 77.0))!!
        assertEquals(2.0, r.meanDiff, 1e-9); assertEquals(3, r.n); assertNotNull(r.sd)
        assertEquals(71, RingAgreement.nearest(mapOf(100L to 70, 160L to 71, 900L to 99), 170, 180))
    }

    @Test fun entriesAreCheckedInPlainWords() {
        val now = 1_800_000_000L
        assertNull(ear(0, null, 36.6).copy(utc = now).problem(now))
        assertNotNull(ear(0, null, 46.0).copy(utc = now).problem(now))
        assertNotNull(ManualReading(utc = now, kind = Kind.BLOOD_PRESSURE, value = 120.0).problem(now))
        assertNotNull(ManualReading(utc = now, kind = Kind.BLOOD_PRESSURE, value = 80.0, value2 = 120.0).problem(now))
        assertNull(ManualReading(utc = now, kind = Kind.BLOOD_PRESSURE, value = 120.0, value2 = 80.0).problem(now))
        assertNotNull(ear(0, null, 36.6).copy(utc = now + 3600).problem(now))
        assertEquals("118/76 mmHg", ManualReading(utc = now, kind = Kind.BLOOD_PRESSURE, value = 118.0, value2 = 76.0).display)
        assertEquals(setOf(Context.ALCOHOL, Context.UNWELL), ManualReading.contextOf(ear(0, null, 36.0, Context.UNWELL, Context.ALCOHOL).contextKeys))
    }
}
