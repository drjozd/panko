package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MorningBriefTest {
    @Test fun anOrdinaryMorningHasEveryLine() {
        val b = MorningBrief.compose(MorningBrief.Input(sleepScore = 82, asleepMin = 452, ready = 78, lowestHr = 51, usualLowestHr = 54.2,
            hrvMs = 47, usualHrvMs = 46.0, hrvStatus = HrvStatus.Status.IN_RANGE, caffeineCutoffMin = 14 * 60 + 5))!!
        assertEquals("Slept 7h 32m · sleep 82 · Ready 78", b.title)
        assertEquals("Lowest heart rate 51 bpm, 3 below usual. Variability 47 ms, about usual.", b.lines[0])
        assertEquals("Variability this week: in range.", b.lines[1])
        assertEquals("Caffeine: last cup by 14:05 for a clean bedtime.", b.lines[2])
        assertEquals("A steady day: go as planned.", b.verdict)
        assertFalse(b.strain)
        assertTrue(b.text.endsWith(b.verdict))
    }

    @Test fun missingPartsAreLeftOut() {
        val b = MorningBrief.compose(MorningBrief.Input(sleepScore = 55, asleepMin = 300))!!
        assertEquals("Slept 5h · sleep 55", b.title)
        assertTrue(b.lines.isEmpty())
        assertEquals("A short or broken night: go easy and get to bed on time.", b.verdict)
        // no usual yet: the number alone
        assertEquals("Lowest heart rate 50 bpm", MorningBrief.lowestLine(50, null))
        assertEquals("Variability 40 ms", MorningBrief.hrvLine(40, null))
        assertNull(MorningBrief.compose(MorningBrief.Input(null, null, ready = 70)))
    }

    @Test fun comparesAgainstUsual() {
        assertEquals("Lowest heart rate 60 bpm, 6 above usual", MorningBrief.lowestLine(60, 54.0))
        assertEquals("Lowest heart rate 55 bpm, about usual", MorningBrief.lowestLine(55, 54.0))
        assertEquals("Variability 30 ms, 25% below usual", MorningBrief.hrvLine(30, 40.0))
        assertEquals("Variability 50 ms, 25% above usual", MorningBrief.hrvLine(50, 40.0))
    }

    @Test fun theStrainWarningLeadsAndSetsTheVerdict() {
        val note = MorningNote.Note(false, "Strong signs of strain overnight", "resting heart rate 61 bpm, 7 above usual. Worth an easier day.")
        val b = MorningBrief.compose(MorningBrief.Input(sleepScore = 70, asleepMin = 400, ready = 88, note = note))!!
        assertTrue(b.strain)
        assertTrue(b.lines[0], b.lines[0].startsWith("Strong signs of strain overnight: resting heart rate 61"))
        assertEquals("Signs of strain: an easier day would be wise.", b.verdict)
        val primed = MorningNote.Note(true, "Ready 90: a good day to go for it", "x.")
        assertEquals("A good day to go for it.", MorningBrief.compose(MorningBrief.Input(90, 480, ready = 90, note = primed))!!.verdict)
    }

    @Test fun verdictFollowsReadyThenSleep() {
        assertEquals("Well recovered: a good day for something hard.", MorningBrief.verdict(90, false, 50))
        assertEquals("Go a little easier today.", MorningBrief.verdict(64, false, 90))
        assertEquals("Take it easy today and get to bed on time.", MorningBrief.verdict(40, false, 90))
        // a Ready still learning falls back to the night
        assertEquals("A good night: go as planned.", MorningBrief.verdict(40, true, 85))
        assertEquals("An ordinary night.", MorningBrief.verdict(null, false, 70))
    }

    @Test fun caffeineFullSaysNoneToday() {
        assertEquals("Caffeine: what you've had already reaches bedtime; better none today.", MorningBrief.caffeineLine(null, true))
        assertNull(MorningBrief.caffeineLine(null, false))
    }
}
