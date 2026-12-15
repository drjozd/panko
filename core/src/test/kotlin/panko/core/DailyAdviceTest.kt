package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyAdviceTest {
    /** An ordinary morning at 08:00 with nothing to say. */
    private val calm = DailyAdvice.Input(nowMin = 8 * 60, hasNight = true, ready = 75, sleepScore = 80, asleepMin = 470, needMin = 480)

    private fun id(i: DailyAdvice.Input) = DailyAdvice.pick(i)?.id

    @Test fun ordinaryMorning() {
        assertEquals("ready_ok", id(calm))
        assertNull(DailyAdvice.pick(calm.copy(ready = 65)))
    }

    @Test fun strainBeatsEverything() {
        val bad = calm.copy(strain = 2, ready = 40, debtMin = 300, caffeineFull = true, hrvStatus = HrvStatus.Status.BELOW)
        assertEquals("strain_strong", id(bad))
        assertEquals("ready_low", id(bad.copy(strain = 0)))
        assertEquals("strain_minor", id(bad.copy(strain = 1, ready = 70)))
    }

    @Test fun recoveryBeforeSleepBeforeCaffeine() {
        val i = calm.copy(hrvStatus = HrvStatus.Status.BELOW, debtMin = 200, bedtimeMin = 22 * 60 + 30, caffeineFull = true)
        assertEquals("hrv_below", id(i))
        val noHrv = i.copy(hrvStatus = null)
        assertEquals("debt_big", id(noHrv))
        assertEquals("Be in bed by 22:30 tonight.", DailyAdvice.pick(noHrv)!!.text)
        assertEquals("caffeine_full", id(noHrv.copy(debtMin = 30)))
    }

    @Test fun shortNightProtectsBedtime() {
        val i = calm.copy(asleepMin = 350, sleepScore = 58, bedtimeMin = 22 * 60)
        assertEquals("short_night", id(i))
        assertTrue(DailyAdvice.pick(i)!!.reason.contains("5h 50m"))
    }

    @Test fun caffeineCutoffOnlyWhenItIsNear() {
        assertEquals("caffeine_soon", id(calm.copy(nowMin = 13 * 60, caffeineCutoffMin = 14 * 60)))
        // hours away, or already gone: not today's one thing
        assertEquals("ready_ok", id(calm.copy(nowMin = 9 * 60, caffeineCutoffMin = 15 * 60)))
        assertEquals("ready_ok", id(calm.copy(nowMin = 16 * 60, caffeineCutoffMin = 14 * 60)))
    }

    @Test fun habitsComeAfterRecovery() {
        val i = calm.copy(worseAfterTags = mapOf("Alcohol" to "a sleep score about 6 points lower"), nightDipFlagged = true, lateScreenNights = 4, regularity = 40)
        assertEquals("tag_worse", id(i))
        assertEquals("dip_flat", id(i.copy(worseAfterTags = emptyMap())))
        assertEquals("screens_late", id(i.copy(worseAfterTags = emptyMap(), nightDipFlagged = false)))
        assertEquals("irregular", id(i.copy(worseAfterTags = emptyMap(), nightDipFlagged = false, lateScreenNights = 1)))
    }

    @Test fun timeOfDayRules() {
        assertEquals("dip_ahead", id(calm.copy(ready = 65, nowMin = 12 * 60, energyDipMin = 14 * 60)))
        assertEquals("steps_behind", id(calm.copy(ready = 65, nowMin = 16 * 60, steps = 2000, stepGoal = 8000)))
        assertEquals("wind_down", id(calm.copy(ready = 65, nowMin = 18 * 60, windDownMin = 21 * 60 + 30)))
        // a wind-down after midnight still counts as tonight
        assertEquals("wind_down", id(calm.copy(ready = 65, nowMin = 20 * 60, windDownMin = 30)))
    }

    @Test fun goodDays() {
        assertEquals("ready_high", id(calm.copy(ready = 90)))
        assertEquals("banked", id(calm.copy(bankMin = 150)))
    }

    @Test fun learningAndNoNight() {
        assertEquals("learning", id(calm.copy(readyLearning = true, ready = 50)))
        assertEquals("no_night", id(DailyAdvice.Input(nowMin = 9 * 60, hasNight = false)))
    }

    @Test fun bankPlanNamesTheDay() {
        val a = DailyAdvice.pick(calm.copy(bankExtraMin = 30, bedtimeMin = 22 * 60, bankFor = "Saturday"))!!
        assertEquals("bank_plan", a.id)
        assertEquals("You're banking sleep before Saturday.", a.reason)
    }

    @Test fun orderIsStableAndComplete() {
        val o = DailyAdvice.order
        assertTrue(o.size in 20..30)
        assertEquals(o.size, o.toSet().size)
        assertTrue(o.indexOf("strain_strong") < o.indexOf("ready_low"))
        assertTrue(o.indexOf("ready_low") < o.indexOf("debt_big"))
        assertTrue(o.indexOf("debt_big") < o.indexOf("caffeine_full"))
        assertTrue(o.indexOf("caffeine_full") < o.indexOf("screens_late"))
        assertTrue(o.indexOf("screens_late") < o.indexOf("ready_high"))
        // everything that applies, in that order
        val all = DailyAdvice.all(calm.copy(strain = 1, caffeineFull = true, ready = 90))
        assertEquals(listOf("strain_minor", "caffeine_full", "ready_high", "ready_ok"), all.map { it.id })
    }
}
