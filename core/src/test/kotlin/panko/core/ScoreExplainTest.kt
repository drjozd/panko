package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScoreExplainTest {
    private fun day(score: Int, vararg p: Pair<String, Int>) =
        ScoreExplain.Day(score, p.map { (l, v) -> ScoreExplain.Part(l, v, if (l == "Sleep") 0.4 else 0.2) })

    @Test fun effectsAddUpAndBiggestComesFirst() {
        val today = day(70, "Sleep" to 60, "Resting" to 90, "Debt" to 80)
        val yesterday = day(82, "Sleep" to 85, "Resting" to 90, "Debt" to 75)
        val e = ScoreExplain.explain(today, yesterday, emptyList())
        assertEquals(-12, e.vsYesterday)
        assertEquals("Sleep", e.rows.first().label)
        assertEquals(-25, e.rows.first().vsYesterday)
        assertEquals(-12.5, e.rows.first().pointsVsYesterday!!, 1e-9)
        assertEquals(-11.25, e.rows.sumOf { it.pointsVsYesterday ?: 0.0 }, 1e-9)
        assertEquals(50, e.rows.first().weightPct)
        assertEquals("Ready is 12 lower than yesterday, mostly from sleep (−12).", ScoreExplain.sentence("Ready", e))
    }

    @Test fun usualNeedsThreeDays() {
        val today = day(80, "Sleep" to 80)
        val e = ScoreExplain.explain(today, day(70, "Sleep" to 70), listOf(day(60, "Sleep" to 60)))
        assertNull(e.vsUsual)
        assertNull(e.rows.single().vsUsual)
        val e2 = ScoreExplain.explain(today, day(70, "Sleep" to 70), listOf(day(60, "Sleep" to 60), day(65, "Sleep" to 65)))
        assertEquals(15, e2.vsUsual)
        assertEquals(15, e2.rows.single().vsUsual)
    }

    @Test fun newPartsAndNoYesterday() {
        val today = day(75, "Sleep" to 80, "HRV" to 60)
        val e = ScoreExplain.explain(today, day(78, "Sleep" to 78), emptyList())
        assertEquals("HRV", e.rows.last().label)
        assertNull(e.rows.last().vsYesterday)
        assertEquals("Ready has no score yesterday to compare with.", ScoreExplain.sentence("Ready", ScoreExplain.explain(today, null, emptyList())))
        assertEquals("Sleep is about the same as yesterday.", ScoreExplain.sentence("Sleep", ScoreExplain.explain(day(80, "Sleep" to 80), day(79, "Sleep" to 79), emptyList())))
    }
}
