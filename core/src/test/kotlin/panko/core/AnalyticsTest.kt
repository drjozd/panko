package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class AnalyticsTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private val today = LocalDate.of(2026, 10, 27)
    private fun at(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).atZone(zone).toEpochSecond()

    private fun night(daysAgo: Long, bed: Pair<Int, Int> = 23 to 0, wake: Pair<Int, Int> = 7 to 0, asleep: Int = 450,
                      score: Int = 80, rhr: Int? = 55): NightSummary {
        val d = today.minusDays(daysAgo)
        return NightSummary(d, at(d.minusDays(1), bed.first, bed.second), at(d, wake.first, wake.second), asleep, 80, 20, score, rhr, rhr?.plus(6))
    }

    // ---- stats ---------------------------------------------------------------------------

    @Test fun percentileAndUsualRange() {
        val xs = (1..10).map { it.toDouble() }
        assertEquals(5.5, Stats.median(xs)!!, 1e-9)
        assertEquals(1.9, Stats.percentile(xs, 0.1)!!, 1e-9)
        assertNull(UsualRange.of(xs.take(6)))
        val r = UsualRange.of(xs)!!
        assertTrue(5.0 in r)
        assertTrue(10.0 !in r)
    }

    @Test fun welchTSeparatesClearlyDifferentGroups() {
        val a = listOf(400.0, 410.0, 395.0, 405.0, 402.0)
        val b = listOf(450.0, 445.0, 460.0, 455.0, 448.0)
        assertTrue(Stats.welchT(a, b)!! < -5)
        assertNull(Stats.welchT(listOf(1.0), b))
    }

    @Test fun restingHeartRateIgnoresASingleLowOutlier() {
        val hr = mapOf(0L to 60, 60L to 41, 120L to 61, 180L to 56, 240L to 55, 300L to 57)
        assertEquals(56, NightSummary.restingHeartRate(hr))
        assertEquals(58, NightSummary.restingHeartRate(mapOf(0L to 58, 60L to 70)))
        assertNull(NightSummary.restingHeartRate(emptyMap()))
    }

    // ---- sleep habits ----------------------------------------------------------------------

    @Test fun sleepDebtAccumulatesAndNeedsThreeNights() {
        assertNull(SleepHabits.debtMin(listOf(night(0), night(1)), today))
        val short = (0L..6L).map { night(it, asleep = 420) } // 1 h short each night
        val debt = SleepHabits.debtMin(short, today)!!
        // weights 1.0, 0.9 … 0.4 → 60 × 4.9 = 294
        assertEquals(294, debt)
        assertEquals(0, SleepHabits.debtMin((0L..6L).map { night(it, asleep = 540) }, today))
    }

    @Test fun regularityRewardsSteadyTimesAcrossMidnight() {
        val steady = (0L..9L).map { night(it, bed = (if (it % 2 == 0L) 23 to 50 else 0 to 10), wake = 7 to 0) }
        val r = SleepHabits.regularity(steady, today, zone)!!
        assertTrue("bed spread ${r.bedSpreadMin}", r.bedSpreadMin in 9..12) // ±10 min around midnight, not ±12 h
        assertEquals(100, r.score)
        val messy = (0L..9L).map { night(it, bed = (if (it % 2 == 0L) 22 to 0 else 1 to 30)) }
        assertTrue(SleepHabits.regularity(messy, today, zone)!!.score < 20)
        assertNull(SleepHabits.regularity(steady.take(4), today, zone))
    }

    @Test fun bedtimeWindowCountsBackFromUsualWake() {
        val nights = (0L..6L).map { night(it, wake = 6 to 30, asleep = 480) }
        val w = SleepHabits.bedtimeWindow(nights, today, zone, needMin = 480)!!
        assertEquals(6 * 60 + 30, w.typicalWakeMin)
        // 06:30 − 8 h − 15 min settle = 22:15 → 22:00–22:30
        assertEquals(22 * 60, w.startMin)
        assertEquals(22 * 60 + 30, w.endMin)
    }

    // ---- readiness -----------------------------------------------------------------------

    @Test fun readinessDropsWithRaisedRestingHeartRate() {
        val base = (1L..10L).map { night(it, rhr = 55) }
        val calm = Readiness.compute(today, zone, base + night(0, rhr = 54), emptyMap())!!
        val raised = Readiness.compute(today, zone, base + night(0, rhr = 63), emptyMap())!!
        assertTrue("calm ${calm.score} raised ${raised.score}", calm.score - raised.score >= 15)
        assertTrue(raised.contributors.first { it.part == Readiness.Part.RESTING_HR }.detail.contains("above"))
        assertTrue(!calm.calibrating)
    }

    @Test fun readinessWithoutLastNightIsNothingAndCalibratesEarly() {
        assertNull(Readiness.compute(today, zone, listOf(night(1)), emptyMap()))
        val r = Readiness.compute(today, zone, listOf(night(0), night(1)), emptyMap())!!
        assertTrue(r.calibrating)
        assertEquals(listOf(Readiness.Part.SLEEP), r.contributors.map { it.part }) // only what can be known
    }

    @Test fun aMuchBiggerDayLowersLoadContributor() {
        val active = (2L..15L).associate { today.minusDays(it) to 40 } + mapOf(today.minusDays(1) to 160)
        val r = Readiness.compute(today, zone, listOf(night(0)), active)!!
        val load = r.contributors.first { it.part == Readiness.Part.LOAD }
        assertTrue(load.value < 100)
        assertEquals("a much bigger day than usual", load.detail)
    }

    // ---- activity --------------------------------------------------------------------------

    @Test fun boutsSurviveShortPausesAndSplitWalksFromRuns() {
        val t0 = at(today, 8, 0)
        val steps = HashMap<Long, Int>()
        for (i in 0 until 25) steps[t0 + i * 60L] = if (i == 12) 0 else 100 // one paused minute
        for (i in 0 until 20) steps[at(today, 18, 0) + i * 60L] = 155
        for (i in 0 until 5) steps[at(today, 12, 0) + i * 60L] = 100 // too short
        val bouts = ActivityAnalysis.bouts(steps)
        assertEquals(2, bouts.size)
        assertEquals(ActivityAnalysis.Kind.WALK, bouts[0].kind)
        assertEquals(25, bouts[0].minutes)
        assertEquals(ActivityAnalysis.Kind.RUN, bouts[1].kind)
        assertEquals(3100, bouts[1].steps)
    }

    @Test fun activityScoreAddsUpParts() {
        val steps = HashMap<Long, Int>()
        for (h in 9 until 21) for (m in 5 until 10) steps[at(today, h, m)] = 50 // 250 an hour, below walking cadence
        for (i in 0 until 30) steps[at(today, 7, 0) + i * 60L] = 100
        val day = ActivityAnalysis.day(today, zone, steps, nowUtc = at(today, 23, 0))
        assertEquals(12, day.movedHours)
        assertEquals(12, day.awakeHoursSoFar)
        assertEquals(30, day.activeMin)
        val s = ActivityAnalysis.score(day, stepGoal = 6000)
        assertEquals(100, s.score)
    }

    /** 78% of the goal with no minute history is a 78, not a 39 that counts unknown minutes as idle. */
    @Test fun activityScoreWithoutMinuteHistoryScoresOnlyWhatIsKnown() {
        val day = ActivityAnalysis.day(today, zone, emptyMap(), nowUtc = at(today, 18, 0)).copy(steps = 6240)
        val s = ActivityAnalysis.score(day, stepGoal = 8000, minuteHistory = false)
        assertEquals(78, s.score)
        assertEquals(null, s.activeMinutes)
    }

    @Test fun napNeedsHeartRateBelowTheDay() {
        val steps = HashMap<Long, Int>()
        val hr = HashMap<Long, Int>()
        var t = at(today, 10, 0)
        val napFrom = at(today, 14, 0); val napTo = at(today, 14, 40)
        while (t < at(today, 20, 0)) {
            val napping = t in napFrom until napTo
            if (!napping && (t / 60) % 2 == 0L) steps[t] = 30
            if ((t / 60) % 5 == 0L) hr[t] = if (napping) 60 else 75
            t += 60
        }
        val naps = Naps.find(today, zone, steps, hr)
        assertEquals(1, naps.size)
        assertTrue(naps[0].minutes in 39..41)
        // same stillness with an ordinary heart rate is just sitting
        assertTrue(Naps.find(today, zone, steps, hr.mapValues { 75 }).isEmpty())
    }

    // ---- tags --------------------------------------------------------------------------------

    @Test fun discoveriesNeedEnoughNightsAndAClearDifference() {
        val nights = (0L..11L).map { d -> night(d, asleep = if (d % 2 == 0L) 400 + (d % 3).toInt() else 460 + (d % 3).toInt()) }
        // tag "late coffee" on the day before each short night
        val tags = nights.filter { it.asleepMin < 430 }.associate { it.date.minusDays(1) to setOf("late coffee") }
        val found = Discoveries.find(tags, nights)
        val f = found.first { it.metric == Discoveries.Metric.ASLEEP }
        assertEquals("late coffee", f.tag)
        assertTrue(f.headline, f.headline.startsWith("−60 min"))
        assertTrue(!f.better)
        assertTrue(Discoveries.find(tags, nights.take(5)).isEmpty())
        assertEquals(0, Discoveries.nightsStillNeeded("late coffee", tags, nights))
    }

    // ---- power -------------------------------------------------------------------------------

    @Test fun batteryDrainFromTheLatestStretchOffTheCharger() {
        val h = 3600L
        val samples = listOf(
            BatterySample(0, 40, true), BatterySample(h, 100, true),
            BatterySample(2 * h, 100, false), BatterySample(4 * h, 96, false), BatterySample(5 * h, 95, false),
            BatterySample(6 * h, 96, false), // a wobble, not a charge
            BatterySample(8 * h, 92, false),
        )
        val d = BatteryModel.recentDrain(samples)!!
        assertEquals(1.33, d.percentPerHour, 0.2)
        assertEquals(2 * h, d.fromUtc)
        assertTrue(d.fullChargeHours in 60.0..90.0)
        assertNull(BatteryModel.recentDrain(samples.take(3))) // one reading off the charger says nothing yet
    }

    @Test fun guardStepsDownOnlyWhenADayIsAtRisk() {
        val fast = BatteryModel.Drain(5.0, 0, 3600)   // 20 h per charge
        val slow = BatteryModel.Drain(2.0, 0, 3600)   // 50 h per charge
        assertEquals(HeartRateProfile.DETAILED, BatteryGuard.advise(HeartRateProfile.CONTINUOUS, fast))
        assertNull(BatteryGuard.advise(HeartRateProfile.CONTINUOUS, slow))
        assertNull(BatteryGuard.advise(HeartRateProfile.SAVER, fast)) // nothing lighter
        assertNull(BatteryGuard.advise(HeartRateProfile.CONTINUOUS, null))
    }

    @Test fun inactivityNudgeAfterAStillHourButNotTwiceInARow() {
        val tr = InactivityTracker(stillMinutes = 50, moveSteps = 50)
        val t0 = 1_000_000L
        tr.onTotal(t0, 1000)
        assertTrue(!tr.shouldNudge(t0 + 30 * 60, inWindow = true)) // watched for too short
        tr.onTotal(t0 + 40 * 60, 1010)
        assertTrue(tr.shouldNudge(t0 + 51 * 60, inWindow = true))
        assertTrue(!tr.shouldNudge(t0 + 60 * 60, inWindow = true)) // just nudged
        tr.onTotal(t0 + 70 * 60, 1400) // walked
        assertTrue(!tr.shouldNudge(t0 + 105 * 60, inWindow = true))
        assertTrue(!tr.shouldNudge(t0 + 200 * 60, inWindow = false))
    }

    /** Off the finger the ring lies still, but that's not you: the still minutes start again once it's back on. */
    @Test fun stillMinutesStartAgainAfterTheRingWasOff() {
        val tr = InactivityTracker(stillMinutes = 50, moveSteps = 50)
        val t0 = 1_000_000L
        tr.onTotal(t0, 1000)
        tr.notWorn(t0 + 45 * 60) // on the desk until now
        assertTrue(!tr.shouldNudge(t0 + 55 * 60, inWindow = true))
        assertTrue(tr.shouldNudge(t0 + 96 * 60, inWindow = true)) // 51 still minutes back on the finger
    }
}
