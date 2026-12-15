package panko.core

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalsTest {
    private val zone = ZoneId.of("Australia/Sydney")
    private val today = LocalDate.of(2026, 11, 24)

    private fun night(date: LocalDate, rhr: Int? = 52, score: Int = 80, bedH: Int = 23, bedM: Int = 30, hours: Double = 7.5): NightSummary {
        val onset = date.minusDays(1).atTime(bedH % 24, bedM).atZone(zone).toEpochSecond() + if (bedH >= 24) 86_400 else 0
        val wake = onset + (hours * 3600).toLong()
        return NightSummary(date, onset, wake, (hours * 60).toInt() - 20, 80, 20, score, rhr, rhr?.plus(6))
    }
    private fun usualNights(n: Int = 14) = (1..n).map { night(today.minusDays(it.toLong()), rhr = 51 + it % 3) }
    private val usualTemps = listOf(33.0, 33.1, 32.9, 33.0, 33.2, 33.0, 32.8)

    @Test fun anOrdinaryNightIsClear() {
        val r = BodySignals.assess(today, usualNights() + night(today, rhr = 53), 33.1, usualTemps)!!
        assertEquals(BodySignals.Level.CLEAR, r.level)
        assertEquals(3, r.signals.size)
        assertTrue(r.raised.isEmpty())
    }

    @Test fun oneMildOdditySaysNothingButSeveralDo() {
        // resting HR 4 above (mild) alone: clear
        assertEquals(BodySignals.Level.CLEAR, BodySignals.assess(today, usualNights() + night(today, rhr = 56), 33.0, usualTemps)!!.level)
        // mild HR + mild temperature: minor
        val minor = BodySignals.assess(today, usualNights() + night(today, rhr = 56), 33.4, usualTemps)!!
        assertEquals(BodySignals.Level.MINOR, minor.level)
        assertEquals(listOf(BodySignals.Kind.RESTING_HR, BodySignals.Kind.TEMPERATURE), minor.raised.map { it.kind })
        // HR far out + temperature up + a bad night: major
        val major = BodySignals.assess(today, usualNights() + night(today, rhr = 61, score = 52), 33.8, usualTemps)!!
        assertEquals(BodySignals.Level.MAJOR, major.level)
        assertTrue(major.signals.first { it.kind == BodySignals.Kind.RESTING_HR }.detail.contains("above your usual"))
        // one signal far outside the range on its own (a night out): minor, not major
        assertEquals(BodySignals.Level.MINOR, BodySignals.assess(today, usualNights() + night(today, rhr = 62), 33.0, usualTemps)!!.level)
    }

    @Test fun needsABaselineAndWorksWithoutTemperature() {
        val few = BodySignals.assess(today, usualNights(4) + night(today, rhr = 70), 35.0, usualTemps)!!
        assertTrue(few.learning); assertEquals(BodySignals.Level.CLEAR, few.level)
        assertNull(BodySignals.assess(today, usualNights(), 33.0, usualTemps))
        val noTemp = BodySignals.assess(today, usualNights() + night(today, rhr = 61, score = 50), null, emptyList())!!
        assertEquals(BodySignals.Level.MAJOR, noTemp.level)
        assertTrue(noTemp.signals.none { it.kind == BodySignals.Kind.TEMPERATURE })
        // a cooler night or a lower heart rate is never a sign of strain
        assertEquals(BodySignals.Level.CLEAR, BodySignals.assess(today, usualNights() + night(today, rhr = 44), 32.2, usualTemps)!!.level)
    }

    @Test fun stillMinutesLeaveOutMovementAndItsAftermath() {
        val t0 = today.atTime(10, 0).atZone(zone).toEpochSecond()
        val hr = (0 until 30).associate { t0 + it * 60L to 70 }
        // the ring stores nothing for a quarter hour without steps: no record = still
        val steps = mapOf(t0 + 10 * 60L to 40)
        val still = DayTension.still(steps, hr, asleep = listOf(t0 + 20 * 60L..t0 + 25 * 60L))
        assertTrue(t0 + 29 * 60L in still)
        assertFalse("asleep (a nap, a lie-in) isn't calm", t0 + 22 * 60L in still)
        assertTrue(t0 + 9 * 60L in still)
        assertFalse("the minute with steps", t0 + 10 * 60L in still)
        assertFalse("still settling", t0 + 15 * 60L in still)
        assertTrue(t0 + 16 * 60L in still)
    }

    @Test fun aDayIsPlacedAgainstYourOwnStillHeartRate() {
        assertNull(DayTension.baseline(List(100) { 70 }))
        assertEquals(150, DayTension.baseline(List(150) { 70 })!!.samples)
        val base = DayTension.baseline(List(600) { 60 + it % 30 })!!  // 60..89, evenly
        assertEquals(68.7, base.calmBelow, 0.5); assertEquals(83.2, base.tenseAbove, 0.5)
        val nine = today.atTime(9, 0).atZone(zone).toEpochSecond()
        val day = HashMap<Long, Int>()
        for (m in 0 until 60) day[nine + m * 60L] = 62                 // 09: calm
        for (m in 60 until 120) day[nine + m * 60L] = 75               // 10: steady
        for (m in 120 until 180) day[nine + m * 60L] = 92              // 11: tense
        day[nine + 180 * 60L] = 92                                     // 12: one reading only
        day[nine + 30 * 60L] = 120                                     // one odd reading in a calm hour
        val d = DayTension.day(day, base, zone)
        assertEquals(DayTension.State.CALM, d.hourly[9]); assertEquals(DayTension.State.STEADY, d.hourly[10])
        assertEquals(DayTension.State.TENSE, d.hourly[11]); assertNull(d.hourly[12]); assertNull(d.hourly[3])
        assertEquals(60, d.calmMin); assertEquals(60, d.steadyMin); assertEquals(61, d.tenseMin)
        assertEquals(33, d.percent(DayTension.State.CALM)); assertEquals(34, d.percent(DayTension.State.TENSE))
    }

    @Test fun heartRateZones() {
        assertEquals(187, HeartZones.maxHr(30)); assertEquals(184, HeartZones.maxHr(null))
        assertNull(HeartZones.zoneOf(80, 187))
        assertEquals(HeartZones.Zone.WARM_UP, HeartZones.zoneOf(94, 187))
        assertEquals(HeartZones.Zone.STEADY, HeartZones.zoneOf(140, 187))
        assertEquals(HeartZones.Zone.PEAK, HeartZones.zoneOf(175, 187))
        val bpm = List(400) { 65 } + List(30) { 100 } + List(20) { 135 } + List(5) { 170 } + listOf(0, 250)
        val d = HeartZones.day(bpm.withIndex().associate { 1_000_000L + it.index * 60L to it.value }, 187)
        assertEquals(listOf(30, 0, 20, 0, 5), d.minutes)
        assertEquals(25, d.trainingMin)
        // a reading every 10 minutes stands for 10 minutes; one before a gap for no more than twice the usual spacing
        val sparse = HeartZones.day(mapOf(0L to 135, 600L to 135, 1200L to 70, 1800L to 70, 2400L to 170, 99_000L to 100), 187)
        assertEquals(listOf(1, 0, 20, 0, 20), sparse.minutes)
        // on a reading a minute, one high reading before a ten-minute dropout is two minutes, not ten
        val dropout = HeartZones.day((0 until 60).associate { it * 60L to 70 } + mapOf(3600L to 170, 4200L to 70), 187)
        assertEquals(2, dropout.minutes[HeartZones.Zone.PEAK.ordinal])
        assertEquals(131, HeartZones.floor(HeartZones.Zone.STEADY, 187))
    }

    @Test fun bodyClockFromSleepMidpoints() {
        assertNull(SleepHabits.bodyClock((0 until 10).map { night(today.minusDays(it.toLong())) }, today, zone))
        // 23:30–07:00 every night: midpoint 03:15 → in between
        val regular = (0 until 30).map { night(today.minusDays(it.toLong())) }
        val mid = SleepHabits.bodyClock(regular, today, zone)!!
        assertEquals(SleepHabits.Lean.MIDDLE, mid.lean); assertEquals(3 * 60 + 15, mid.midpointMin); assertTrue(mid.freeDays)
        // weekdays cut short by an alarm, weekends 01:30–09:30: the weekend shows the clock
        val owl = (0 until 30).map { d -> val date = today.minusDays(d.toLong())
            if (date.dayOfWeek.value >= 6) night(date, bedH = 25, bedM = 30, hours = 8.0) else night(date) }
        val late = SleepHabits.bodyClock(owl, today, zone)!!
        assertEquals(SleepHabits.Lean.LATE, late.lean); assertEquals(5 * 60 + 30, late.midpointMin)
        // in bed at 21:00, up at 05:00
        val lark = (0 until 20).map { night(today.minusDays(it.toLong()), bedH = 21, bedM = 0, hours = 8.0) }
        assertEquals(SleepHabits.Lean.EARLY, SleepHabits.bodyClock(lark, today, zone)!!.lean)
    }
}
