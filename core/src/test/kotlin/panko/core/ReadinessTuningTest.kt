package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReadinessTuningTest {
    private val day0 = LocalDate.of(2026, 11, 1)
    private val P = Readiness.Part.RESTING_HR
    private val S = Readiness.Part.SLEEP
    private val D = Readiness.Part.DEBT

    private fun sample(i: Int, rhr: Int, sleep: Int, debt: Int, feel: Int) = ReadinessTuning.Sample(day0.plusDays(i.toLong()), mapOf(P to rhr, S to sleep, D to debt), feel)

    @Test fun needsFourteenAnswers() {
        assertNull(ReadinessTuning.fit((0 until 13).map { sample(it, 80, 80, 80, 4) }))
    }

    @Test fun alreadyAgreeingStaysPlain() {
        val s = (0 until 20).map { i -> if (i % 2 == 0) sample(i, 90, 90, 90, 5) else sample(i, 40, 40, 40, 1) }
        val t = ReadinessTuning.fit(s)!!
        assertFalse(t.changed)
        assertEquals(1.0, t.agreementBefore, 1e-9)
        assertEquals(1.0, t.agreementAfter, 1e-9)
        val r = Readiness.Result(77, listOf(Readiness.Contributor(S, 77, "")), 10, null, null)
        assertEquals(r, t.apply(r))
    }

    @Test fun oneMorningIsNotEnoughToTune() {
        // 13 mornings agree; one 78 on a great morning would agree with a +2 lean, but one morning is noise
        val s = (0 until 13).map { i -> if (i % 2 == 0) sample(i, 90, 90, 90, 5) else sample(i, 45, 45, 45, 1) } + sample(13, 78, 78, 78, 5)
        val t = ReadinessTuning.fit(s)!!
        assertFalse(t.changed)
        assertEquals(t.agreementBefore, t.agreementAfter, 1e-9)
    }

    @Test fun someoneWhoFeelsTheirRestingHeartRateMore() {
        // feels good when resting heart rate is good, whatever the sleep score says (a CPAP night, say)
        val s = (0 until 20).map { i ->
            val good = i % 2 == 0
            sample(i, if (good) 100 else 40, if (good) 55 else 90, 70, if (good) 4 else 2)
        }
        val t = ReadinessTuning.fit(s)!!
        assertTrue(t.changed)
        assertTrue(t.agreementAfter >= t.agreementBefore + ReadinessTuning.MIN_GAIN)
        assertTrue((t.multipliers[P] ?: 1.0) > 1.0 || (t.multipliers[S] ?: 1.0) < 1.0)
        // bounded
        assertTrue(t.multipliers.values.all { it in ReadinessTuning.MIN_MULT..ReadinessTuning.MAX_MULT })
        assertTrue(kotlin.math.abs(t.bias) <= ReadinessTuning.MAX_BIAS)
        assertEquals(20, t.answers)
    }

    @Test fun biasForSomeoneWhoAlwaysFeelsBetter() {
        // Ready sits in the 70s, but they feel great every day
        val s = (0 until 16).map { sample(it, 74 + it % 3, 72 + it % 4, 75, 5) }
        val t = ReadinessTuning.fit(s)!!
        assertTrue(t.bias > 0)
        assertTrue(t.agreementAfter > t.agreementBefore)
        val r = Readiness.Result(75, listOf(Readiness.Contributor(P, 75, ""), Readiness.Contributor(S, 74, ""), Readiness.Contributor(D, 75, "")), 10, null, null)
        assertTrue(t.apply(r).score > 75)
    }

    @Test fun encodesAndDecodes() {
        val t = ReadinessTuning.Tuning(mapOf(P to 1.2, S to 0.8), 4, 18, 0.5, 0.72)
        assertEquals(t, ReadinessTuning.Tuning.decode(t.encode()))
        assertNull(ReadinessTuning.Tuning.decode(null))
        assertNull(ReadinessTuning.Tuning.decode("garbage"))
        // out-of-range values are clamped
        assertEquals(1.3, ReadinessTuning.Tuning.decode("1;SLEEP=5.0;30;14;0.5;0.6")!!.multipliers[S]!!, 1e-9)
        assertEquals(10, ReadinessTuning.Tuning.decode("1;SLEEP=5.0;30;14;0.5;0.6")!!.bias)
    }

    @Test fun scoreMatchesReadinessArithmetic() {
        assertEquals(80, ReadinessTuning.score(mapOf(P to 100, S to 60), emptyMap(), 0))
        assertEquals(86, ReadinessTuning.score(mapOf(P to 100, S to 60), mapOf(P to 1.3, S to 0.7), 0))
        assertEquals(100, ReadinessTuning.score(mapOf(P to 100), emptyMap(), 10))
    }
}
