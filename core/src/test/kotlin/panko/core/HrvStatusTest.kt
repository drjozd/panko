package panko.core

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HrvStatusTest {
    private val today = LocalDate.of(2026, 12, 11)

    private fun night(date: LocalDate, hrv: Int?) = NightSummary(date, 0, 0, 420, 80, 20, 80, 52, 58, hrvMs = hrv)

    /** Eight weeks of usual nights around 50 ms (48, 50, 52), then [week] for the last 7 nights (newest last). */
    private fun nights(week: List<Int?>, baselineDays: Int = 56): List<NightSummary> {
        val usual = (7 until baselineDays).map { night(today.minusDays(it.toLong()), 48 + (it % 3) * 2) }
        val recent = week.reversed().mapIndexed { i, v -> night(today.minusDays(i.toLong()), v) }
        return usual + recent
    }

    @Test fun aUsualWeekIsInRange() {
        val r = HrvStatus.assess(today, nights(listOf(50, 49, 51, 50, 48, 52, 50)))
        assertEquals(HrvStatus.Status.IN_RANGE, r.status)
        val b = r.band!!
        assertTrue(b.low < 50 && b.high > 50)
        assertEquals(49, r.baselineNights)
        assertEquals(28, r.days.size)
        assertEquals(today, r.days.last().date)
    }

    @Test fun aLowWeekIsBelowAndAHighOneAbove() {
        assertEquals(HrvStatus.Status.BELOW, HrvStatus.assess(today, nights(listOf(42, 40, 41, 43, 39, 42, 40))).status)
        assertEquals(HrvStatus.Status.ABOVE, HrvStatus.assess(today, nights(listOf(58, 60, 59, 61, 57, 60, 59))).status)
    }

    @Test fun aWeekThatSwingsBothWaysIsUnbalanced() {
        val r = HrvStatus.assess(today, nights(listOf(38, 62, 40, 61, 50, 50, 50)))
        assertEquals(HrvStatus.Status.UNBALANCED, r.status)
    }

    @Test fun learningUntilFourteenBaselineNights() {
        val r = HrvStatus.assess(today, nights(listOf(50, 50, 50, 50, 50, 50, 50), baselineDays = 20))
        assertNull(r.status)
        assertTrue(r.learning)
        assertEquals(13, r.baselineNights)
        assertTrue(HrvStatus.summary(r).contains("1 more"))
    }

    @Test fun tooFewNightsThisWeekGiveNoStatus() {
        val r = HrvStatus.assess(today, nights(listOf(null, null, null, null, null, 50, 50)))
        assertNull(r.status)
        assertEquals(2, r.weekNights)
    }
}
