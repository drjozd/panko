package panko.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VitalsTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private val today = LocalDate.of(2026, 11, 27)
    private val onset = today.minusDays(1).atTime(23, 30).atZone(zone).toEpochSecond()
    private val wake = onset + 7 * 3600 + 1800

    private fun night(date: LocalDate, rhr: Int? = 52, score: Int = 80, hrv: Int? = null, breaths: Double? = null, avg: Int? = rhr?.plus(6)): NightSummary {
        val on = date.minusDays(1).atTime(23, 30).atZone(zone).toEpochSecond()
        return NightSummary(date, on, on + 27_000, 430, 80, 20, score, rhr, avg, hrv, breaths)
    }

    private fun window(minute: Int, rmssd: Int? = 50, breaths: Double? = 14.0, odd: Int = 0, ox: Int? = null, steady: Boolean = true) =
        RestWindow(onset + minute * 60L, steady, rmssd.takeIf { steady }, 56.takeIf { steady }, breaths.takeIf { steady }, odd.takeIf { steady }, ox)

    // ---- the night's figures ---------------------------------------------------------------

    @Test fun aNightTakesTheMiddleOfItsSteadyWindows() {
        val w = listOf(window(10, 48), window(20, 52), window(30, 50), window(40, 180), window(50, steady = false), window(60, 51),
            window(-30, 5), window(600, 5)) // before sleep and after waking: not the night's
        val n = NightVitals.of(w, onset, wake)!!
        assertEquals(6, n.windows); assertEquals(5, n.steady)
        assertEquals(51, n.hrvMs) // one window spoilt by a turn (180) doesn't move it
        assertEquals(14.0, n.breaths!!, 0.001)
        assertNull(n.oxygen); assertEquals(0, n.oxygenDips); assertFalse(n.irregular)
    }

    @Test fun tooFewWindowsGiveNoFigure() {
        val n = NightVitals.of(listOf(window(10), window(20), window(30)), onset, wake)!!
        assertNull(n.hrvMs); assertNull(n.breaths)
        assertNull(NightVitals.of(emptyList(), onset, wake))
        assertNull(NightVitals.of(listOf(window(-60)), onset, wake))
    }

    @Test fun oxygenDipsAreCountedAgainstTheNightsOwnMiddle() {
        val w = listOf(95, 94, 95, 96, 90, 95, 91, 60).mapIndexed { i, v -> window(10 + i * 10, ox = v) }
        val n = NightVitals.of(w, onset, wake)!!
        assertEquals(95, n.oxygen); assertEquals(90, n.oxygenLow) // 60 is outside what the ring can report: ignored
        assertEquals(2, n.oxygenDips); assertEquals(7, n.oxygenReadings)
        val few = NightVitals.of(listOf(window(10, ox = 95), window(20, ox = 88)), onset, wake)!!
        assertNull(few.oxygen); assertNull(few.oxygenLow); assertEquals(0, few.oxygenDips)
    }

    @Test fun anIrregularNightNeedsAThirdOfSixWindows() {
        val regular = (0 until 9).map { window(10 + it * 10, odd = if (it == 0) 40 else 3) }
        assertFalse(NightVitals.of(regular, onset, wake)!!.irregular)
        val irregular = (0 until 9).map { window(10 + it * 10, odd = if (it < 3) 30 else 3) }
        val n = NightVitals.of(irregular, onset, wake)!!
        assertTrue(n.irregular); assertEquals(3, n.irregularWindows)
        // five windows, all irregular: too few to say
        assertFalse(NightVitals.of((0 until 5).map { window(10 + it * 10, odd = 50) }, onset, wake)!!.irregular)
    }

    // ---- body signals and readiness with variability ---------------------------------------

    private fun usual(n: Int = 14) = (1..n).map { night(today.minusDays(it.toLong()), rhr = 51 + it % 3, hrv = 50 + it % 5, breaths = 14.0 + (it % 3) * 0.2) }
    private val temps = listOf(33.0, 33.1, 32.9, 33.0, 33.2, 33.0, 32.8)

    @Test fun signalsWithoutRestWindowsAreAsBefore() {
        val nights = (1..14).map { night(today.minusDays(it.toLong()), rhr = 51 + it % 3) } + night(today, rhr = 53)
        val r = BodySignals.assess(today, nights, 33.1, temps)!!
        assertEquals(listOf(BodySignals.Kind.RESTING_HR, BodySignals.Kind.TEMPERATURE, BodySignals.Kind.SLEEP), r.signals.map { it.kind })
    }

    @Test fun aDropInVariabilityAndFasterBreathingAreSignsOfStrain() {
        val ordinary = BodySignals.assess(today, usual() + night(today, rhr = 52, hrv = 51, breaths = 14.2), 33.0, temps)!!
        assertEquals(BodySignals.Level.CLEAR, ordinary.level)
        assertEquals(5, ordinary.signals.size); assertTrue(ordinary.raised.isEmpty())
        // variability 20 % down alone: one mild oddity, still clear
        val mild = BodySignals.assess(today, usual() + night(today, rhr = 52, hrv = 42, breaths = 14.2), 33.0, temps)!!
        assertEquals(listOf(BodySignals.Kind.HRV), mild.raised.map { it.kind }); assertEquals(BodySignals.Level.CLEAR, mild.level)
        assertTrue(mild.raised[0].detail, mild.raised[0].detail.startsWith("42 ms, 10 below your usual 52"))
        // variability well down and breathing two a minute up: strong, with nothing else raised
        val strong = BodySignals.assess(today, usual() + night(today, rhr = 53, hrv = 34, breaths = 16.5), 33.0, temps)!!
        assertEquals(BodySignals.Level.MAJOR, strong.level)
        assertEquals(setOf(BodySignals.Kind.HRV, BodySignals.Kind.BREATHING), strong.raised.map { it.kind }.toSet())
        // higher variability and slower breathing are never strain
        val good = BodySignals.assess(today, usual() + night(today, rhr = 50, hrv = 70, breaths = 12.5), 33.0, temps)!!
        assertTrue(good.raised.isEmpty())
    }

    @Test fun variabilityNeedsFiveNightsBeforeItIsCompared() {
        val nights = (1..14).map { night(today.minusDays(it.toLong()), rhr = 51 + it % 3, hrv = if (it <= 4) 50 else null) } + night(today, hrv = 20)
        assertFalse(BodySignals.assess(today, nights, 33.0, temps)!!.signals.any { it.kind == BodySignals.Kind.HRV })
    }

    @Test fun readinessWeighsVariabilityWhenTheNightHasIt() {
        val without = Readiness.compute(today, zone, (1..14).map { night(today.minusDays(it.toLong())) } + night(today), emptyMap())!!
        assertFalse(without.contributors.any { it.part == Readiness.Part.HRV })
        val same = Readiness.compute(today, zone, usual() + night(today, hrv = 52, breaths = 14.0), emptyMap())!!
        assertEquals(100, same.contributors.first { it.part == Readiness.Part.HRV }.value)
        val low = Readiness.compute(today, zone, usual() + night(today, hrv = 36, breaths = 14.0), emptyMap())!!
        val part = low.contributors.first { it.part == Readiness.Part.HRV }
        assertTrue("${part.value}", part.value in 0..30); assertTrue(part.detail, part.detail.contains("% below your usual"))
        assertTrue(low.score < same.score - 10)
    }

    // ---- calm and tension from variability -------------------------------------------------

    @Test fun tensionFromVariabilityUsesYourOwnSpread() {
        assertNull(HrvTension.baseline(List(39) { 50 }))
        val base = HrvTension.baseline((1..100).toList())!!
        val at = { h: Int, m: Int -> today.atTime(h, m).atZone(zone).toEpochSecond() }
        val day = HrvTension.day(mapOf(at(10, 0) to 10, at(10, 10) to 12, at(10, 20) to 15, at(14, 0) to 90, at(14, 10) to 85,
            at(16, 0) to 50, at(16, 10) to 45, at(17, 0) to 50), base, zone)
        assertEquals(3, day.tenseMin); assertEquals(2, day.calmMin); assertEquals(3, day.steadyMin)
        assertEquals(DayTension.State.TENSE, day.hourly[10]); assertEquals(DayTension.State.CALM, day.hourly[14])
        assertEquals(DayTension.State.STEADY, day.hourly[16]); assertNull(day.hourly[17]) // one window isn't an hour
        assertNull(day.baseline); assertNotNull(day.hrv)
    }

    // ---- cardio fitness --------------------------------------------------------------------

    @Test fun cardioFitnessFollowsRestingHeartRate() {
        assertEquals(47.2, CardioFitness.vo2max(60.0, 185), 0.05) // 15.3 x 185 / 60
        assertNull(CardioFitness.assess(today, (0..3).map { night(today.minusDays(it.toLong())) }, 33))
        // six weeks ago the heart rested at 62 on average, now at 58: fitter
        val nights = (0..55).map { night(today.minusDays(it.toLong()), rhr = 50, avg = if (it < 14) 58 else 62) }
        val r = CardioFitness.assess(today, nights, 33)!!
        assertEquals(185, r.maxHr); assertEquals(58, r.restingHr); assertEquals(14, r.nights)
        assertEquals(48.8, r.vo2, 0.05)
        assertEquals(48.8 - 45.7, r.change!!, 0.11)
        assertEquals(8, r.weekly.size); assertTrue(r.weekly.last().second > r.weekly.first().second)
        // no nights from four to six weeks back: a value, no change
        assertNull(CardioFitness.assess(today, nights.filter { it.date > today.minusDays(20) }, 33)!!.change)
    }

    // ---- the step goal ---------------------------------------------------------------------

    @Test fun theStepGoalSitsALittleAboveYourUsualAndFollowsReadiness() {
        val days = listOf(7000, 8000, 9000, 6500, 8200, 7900, 8100, 300, 0, 8050) // two days the ring wasn't worn
        assertEquals(StepGoal.Goal(8750, 8025, StepGoal.Why.USUAL), StepGoal.adaptive(days, 72, 10_000))
        assertEquals(StepGoal.Goal(7000, 8025, StepGoal.Why.EASY), StepGoal.adaptive(days, 50, 10_000))
        assertEquals(StepGoal.Goal(10_250, 8025, StepGoal.Why.PUSH), StepGoal.adaptive(days, 90, 10_000))
        assertEquals(StepGoal.Why.USUAL, StepGoal.adaptive(days, null, 10_000).why)
        assertEquals(StepGoal.Goal(10_000, null, StepGoal.Why.LEARNING), StepGoal.adaptive(days.take(5), 90, 10_000))
        assertEquals(StepGoal.MIN, StepGoal.adaptive(List(10) { 1200 }, 40, 10_000).steps)
        assertEquals(StepGoal.MAX, StepGoal.adaptive(List(10) { 30_000 }, 95, 10_000).steps)
    }

    // ---- falling asleep --------------------------------------------------------------------

    @Test fun timeToFallAsleepRunsFromTheLastStepsToTheHeartSettling() {
        val steps = mapOf(onset - 3600 to 30, onset - 20 * 60 to 12, onset - 19 * 60 to 0, onset + 600 to 8)
        val still = onset - 19 * 60 // the minute after the last steps
        // a reading every five minutes: 72, 70 awake in bed, then 60 and below; the night's lower quarter is about 54
        val night = (0 until 90).associate { onset + it * 300L to 54 + it % 3 }
        val inBed = mapOf(still + 300 to 72, still + 600 to 70, still + 900 to 61, still + 1200 to 60, still + 1500 to 58)
        assertEquals(15, SleepLatency.minutes(onset, wake, steps, inBed + night))
        // one low reading between high ones is not settling
        val restless = mapOf(still + 300 to 72, still + 600 to 58, still + 900 to 74, still + 1200 to 60, still + 1500 to 59)
        assertEquals(20, SleepLatency.minutes(onset, wake, steps, restless + night.filterKeys { it >= still + 1800 }))
        // can't be told: no steps before sleep, readings too sparse after them, or no heart rate in the night
        assertNull(SleepLatency.minutes(onset, wake, mapOf(onset - 4 * 3600 to 50), inBed + night))
        assertNull(SleepLatency.minutes(onset, wake, emptyMap(), inBed + night))
        assertNull(SleepLatency.minutes(onset, wake, steps, night.filterKeys { it >= onset + 3600 }))
        assertNull(SleepLatency.minutes(onset, wake, steps, emptyMap()))
    }

    // ---- the morning note and rest mode ----------------------------------------------------

    @Test fun theMorningNoteSpeaksOnlyOnAStrongMorning() {
        val strainNights = usual() + night(today, rhr = 53, hrv = 34, breaths = 16.5)
        val strain = MorningNote.of(BodySignals.assess(today, strainNights, 33.0, temps), Readiness.compute(today, zone, strainNights, emptyMap()))!!
        assertFalse(strain.primed); assertTrue(strain.text, strain.text.contains("heart-rate variability 34 ms"))
        val goodNights = usual() + night(today, rhr = 50, score = 92, hrv = 58, breaths = 14.0)
        val ready = Readiness.compute(today, zone, goodNights, emptyMap(), needMin = 420)!!
        assertTrue("${ready.score}", ready.score >= 85)
        val primed = MorningNote.of(BodySignals.assess(today, goodNights, 33.0, temps), ready)!!
        assertTrue(primed.primed); assertTrue(primed.title, primed.title.startsWith("Ready ${ready.score}"))
        // an ordinary morning, a minor oddity, or a baseline still being learned: nothing
        val plain = usual() + night(today, rhr = 53, score = 74, hrv = 50, breaths = 14.2)
        assertNull(MorningNote.of(BodySignals.assess(today, plain, 33.0, temps), Readiness.compute(today, zone, plain, emptyMap())))
        val few = usual(3) + night(today, rhr = 50, score = 95, hrv = 60, breaths = 14.0)
        assertNull(MorningNote.of(BodySignals.assess(today, few, 33.0, temps), Readiness.compute(today, zone, few, emptyMap())))
        assertNull(MorningNote.of(null, null))
    }

    @Test fun restModeIsSuggestedOnStrainAndEndedWhenClear() {
        fun result(level: BodySignals.Level, nights: Int = 14) = BodySignals.Result(level, emptyList(), nights)
        val clear = result(BodySignals.Level.CLEAR); val minor = result(BodySignals.Level.MINOR); val major = result(BodySignals.Level.MAJOR)
        assertEquals(RestMode.Advice.SUGGEST_START, RestMode.advice(false, major, clear))
        assertEquals(RestMode.Advice.NONE, RestMode.advice(false, minor, clear))
        assertEquals(RestMode.Advice.SUGGEST_START, RestMode.advice(false, minor, minor))
        assertEquals(RestMode.Advice.NONE, RestMode.advice(false, clear, major))
        assertEquals(RestMode.Advice.NONE, RestMode.advice(false, null, major))
        assertEquals(RestMode.Advice.NONE, RestMode.advice(false, result(BodySignals.Level.CLEAR, 3), null))
        assertEquals(RestMode.Advice.NONE, RestMode.advice(true, major, major))
        assertEquals(RestMode.Advice.NONE, RestMode.advice(true, null, null))
        assertEquals(RestMode.Advice.SUGGEST_END, RestMode.advice(true, clear, minor))
    }
}

/**
 * The morning of 26 Nov 2026 as Panko stored it (kind,t,value: 1 steps, 2 sleep codes, 3 heart rate, 4 movement):
 * a real night 00:09–05:50, then the ring left on a table 07:42–11:07, which firmware 1.208 logged as sleep with
 * seven false heart rates of 108–143 bpm. Panko showed that stretch as the night and a resting heart rate of 121.
 */
class UnwornMorningTest {
    @Test fun aRingOnATableIsNotTakenForTheNight() {
        val zone = ZoneId.of("Australia/Sydney")
        val by = HashMap<Int, HashMap<Long, Int>>()
        javaClass.getResource("/night-26nov-2026.csv")!!.readText().lines().filter { it.isNotBlank() }.forEach { l ->
            val (k, t, v) = l.split(","); by.getOrPut(k.toInt()) { HashMap() }[t.toLong()] = v.toInt()
        }
        val date = LocalDate.of(2026, 11, 26)
        fun at(h: Int, m: Int) = date.atTime(h, m).atZone(zone).toEpochSecond()
        for (syncedUntil in listOf(at(10, 5), at(13, 5))) {
            val n = SleepScorer.score(date, zone, SleepScorer.Input(by[1].orEmpty(), by[2].orEmpty(), by[3].orEmpty(), by[4].orEmpty(), syncedUntil)).nightOrNull!!
            assertEquals(at(0, 9), n.onsetUtc); assertEquals(at(5, 51), n.wakeUtc)
            val resting = NightSummary.of(n, by[3].orEmpty()).restingHr!!
            assertTrue("resting $resting", resting in 50..62)
        }
    }

    // The rule that fixed that morning must not move ordinary nights (found by review).
    private val zone = ZoneId.of("Australia/Sydney")
    private val date = LocalDate.of(2026, 11, 20)
    private fun at(h: Int, m: Int = 0) = (if (h >= 18) date.minusDays(1) else date).atTime(h, m).atZone(zone).toEpochSecond()
    private fun minutes(from: Long, to: Long, every: Int = 1, v: (Long) -> Int) = (from until to step every * 60L).associateWith(v)

    @Test fun aFragmentOfRingCodesInsideTheNightDoesNotShrinkIt() {
        val steps = minutes(at(18), at(23)) { 20 } + minutes(at(7), at(13)) { 20 }
        val hr = minutes(at(18), at(23), 5) { 80 } + minutes(at(23), at(7), 5) { 60 } + minutes(at(7), at(13), 5) { 82 }
        val codes = minutes(at(1), at(3)) { 40 } // the ring scored two hours of an eight-hour night
        val n = SleepScorer.score(date, zone, SleepScorer.Input(steps, codes, hr, emptyMap(), at(13))).nightOrNull!!
        assertTrue("night of ${n.spanMin} min", n.spanMin >= 7 * 60)
    }

    @Test fun aCodedEveningNapDoesNotReplaceTheNight() {
        val steps = minutes(at(18), at(19)) { 20 } + minutes(at(20, 30), at(23, 30)) { 20 } + minutes(at(6, 30), at(13)) { 20 }
        val hr = minutes(at(18), at(19), 5) { 80 } + minutes(at(19), at(20, 30), 5) { 58 } + minutes(at(20, 30), at(23, 30), 5) { 80 } +
            minutes(at(23, 30), at(6, 30), 5) { 60 } + minutes(at(6, 30), at(13), 5) { 82 }
        val codes = minutes(at(19), at(20, 30)) { 40 }
        val n = SleepScorer.score(date, zone, SleepScorer.Input(steps, codes, hr, emptyMap(), at(13))).nightOrNull!!
        assertTrue("night of ${n.spanMin} min ending ${n.wakeUtc - at(6, 30)} s from 06:30", n.spanMin >= 6 * 60 && n.wakeUtc > at(5))
    }
}
