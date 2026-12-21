package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class NightEditsTest {
    private val zone = ZoneId.of("Europe/Rome")
    private val date = LocalDate.of(2026, 12, 10)
    private fun local(day: LocalDate, h: Int, m: Int) = day.atTime(h, m).atZone(zone).toEpochSecond()
    private val eve = date.minusDays(1)
    private val detected = local(eve, 23, 0) to local(date, 7, 0)
    private fun edit(kind: NightEdits.Kind, a: Long, b: Long = a) = NightEdits.Edit(date, kind, a, b)

    @Test fun noEditsNoCorrection() {
        assertNull(NightEdits.apply(detected, emptyList()))
    }

    @Test fun boundsReplaceTheDetectedTimes() {
        val c = NightEdits.apply(detected, listOf(edit(NightEdits.Kind.BOUNDS, local(eve, 22, 30), local(date, 6, 45))))!!
        assertEquals(local(eve, 22, 30), c.startUtc)
        assertEquals(local(date, 6, 45), c.endUtc)
        assertEquals(1, c.edits)
        // and work on a night the scorer missed
        assertEquals(local(eve, 22, 30), NightEdits.apply(null, listOf(edit(NightEdits.Kind.BOUNDS, local(eve, 22, 30), local(date, 6, 45))))!!.startUtc)
        // too short to be a night: skipped
        assertNull(NightEdits.apply(null, listOf(edit(NightEdits.Kind.BOUNDS, local(eve, 22, 30), local(eve, 22, 40)))))
    }

    @Test fun splitKeepsOnePart() {
        val first = NightEdits.apply(detected, listOf(edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(date, 5, 0))))!!
        assertEquals(detected.first, first.startUtc); assertEquals(local(date, 5, 0), first.endUtc)
        val second = NightEdits.apply(detected, listOf(edit(NightEdits.Kind.SPLIT_KEEP_SECOND, local(date, 1, 0))))!!
        assertEquals(local(date, 1, 0), second.startUtc); assertEquals(detected.second, second.endUtc)
        // outside the night: nothing to split
        assertNull(NightEdits.apply(detected, listOf(edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(date, 9, 0)))))
        // needs a night first
        assertNull(NightEdits.apply(null, listOf(edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(date, 5, 0)))))
    }

    @Test fun mergeJoinsAndTheGapIsAwake() {
        val c = NightEdits.apply(detected, listOf(edit(NightEdits.Kind.MERGE, local(date, 7, 40), local(date, 9, 0))))!!
        assertEquals(detected.first, c.startUtc)
        assertEquals(local(date, 9, 0), c.endUtc)
        assertEquals(listOf(local(date, 7, 0) to local(date, 7, 40)), c.awake)
        val before = NightEdits.apply(detected, listOf(edit(NightEdits.Kind.MERGE, local(eve, 21, 0), local(eve, 22, 0))))!!
        assertEquals(local(eve, 21, 0), before.startUtc)
        assertEquals(listOf(local(eve, 22, 0) to local(eve, 23, 0)), before.awake)
    }

    @Test fun awakeSpansAreClippedAndMerged() {
        val c = NightEdits.apply(detected, listOf(
            edit(NightEdits.Kind.AWAKE, local(date, 3, 0), local(date, 3, 30)),
            edit(NightEdits.Kind.AWAKE, local(date, 3, 20), local(date, 4, 0)),
            edit(NightEdits.Kind.AWAKE, local(date, 6, 30), local(date, 8, 0)),
        ))!!
        assertEquals(listOf(local(date, 3, 0) to local(date, 4, 0), local(date, 6, 30) to local(date, 7, 0)), c.awake)
        assertTrue(NightEdits.awakeAt(c, local(date, 3, 45)))
        assertFalse(NightEdits.awakeAt(c, local(date, 4, 0)))
    }

    @Test fun editsApplyInOrder() {
        // a split, then new bounds: the bounds win; then an awake span outside them is dropped
        val c = NightEdits.apply(detected, listOf(
            edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(date, 5, 0)),
            edit(NightEdits.Kind.BOUNDS, local(eve, 23, 30), local(date, 6, 0)),
            edit(NightEdits.Kind.AWAKE, local(eve, 22, 0), local(eve, 22, 30)),
        ))!!
        assertEquals(local(eve, 23, 30), c.startUtc); assertEquals(local(date, 6, 0), c.endUtc)
        assertTrue(c.awake.isEmpty())
    }

    @Test fun clockTimesBelongToTheNight() {
        assertEquals(local(eve, 23, 15), NightEdits.atNight(date, zone, 23 * 60 + 15))
        assertEquals(local(date, 6, 50), NightEdits.atNight(date, zone, 6 * 60 + 50))
        assertNull(NightEdits.atNight(date, zone, 16 * 60))
        assertTrue(NightEdits.valid(edit(NightEdits.Kind.BOUNDS, local(eve, 23, 0), local(date, 7, 0)), zone))
        assertFalse(NightEdits.valid(edit(NightEdits.Kind.BOUNDS, local(date, 7, 0), local(eve, 23, 0)), zone))
        assertFalse(NightEdits.valid(edit(NightEdits.Kind.AWAKE, local(eve, 12, 0), local(eve, 13, 0)), zone))
    }

    @Test fun clockTimesSurviveAClockChange() {
        // Europe/Rome springs forward at 02:00 on 29 Mar 2026 and falls back at 03:00 on 25 Oct 2026
        val spring = LocalDate.of(2026, 3, 29)
        assertEquals(local(spring, 7, 0), NightEdits.atNight(spring, zone, 7 * 60))
        assertEquals(local(spring.minusDays(1), 23, 0), NightEdits.atNight(spring, zone, 23 * 60))
        val autumn = LocalDate.of(2026, 10, 25)
        assertEquals(local(autumn, 6, 30), NightEdits.atNight(autumn, zone, 6 * 60 + 30))
        assertEquals(local(autumn, 14, 0), NightEdits.atNight(autumn, zone, 14 * 60))
    }

    @Test fun takesTellsWhetherAnEditWouldBeUsed() {
        val split = edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(date, 5, 0))
        assertTrue(NightEdits.takes(detected, emptyList(), split))
        // a split after the night ended, or any split/awake/join with no night, does nothing
        assertFalse(NightEdits.takes(detected, emptyList(), edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(date, 9, 0))))
        assertFalse(NightEdits.takes(null, emptyList(), split))
        assertFalse(NightEdits.takes(null, emptyList(), edit(NightEdits.Kind.AWAKE, local(date, 3, 0), local(date, 4, 0))))
        assertFalse(NightEdits.takes(null, emptyList(), edit(NightEdits.Kind.MERGE, local(date, 8, 0), local(date, 9, 0))))
        // after earlier edits: a second split that would leave too little night is refused
        assertFalse(NightEdits.takes(detected, listOf(split), edit(NightEdits.Kind.SPLIT_KEEP_FIRST, local(eve, 23, 10))))
        assertTrue(NightEdits.takes(detected, emptyList(), edit(NightEdits.Kind.AWAKE, local(date, 3, 0), local(date, 4, 0))))
    }

    @Test fun neighboursFindTheSleepNextDoor() {
        // moving all day except the night (23–07) and a nap 08:00–09:30 after getting up
        val steps = HashMap<Long, Int>(); val hr = HashMap<Long, Int>()
        val (from, to) = NightEdits.window(date, zone)
        var t = from
        while (t < to) {
            val night = t in detected.first until detected.second
            val nap = t in local(date, 8, 0) until local(date, 9, 30)
            if (!night && !nap) steps[t] = 30
            if ((t / 60) % 10 == 0L) hr[t] = 60
            t += 60
        }
        val n = NightEdits.neighbours(steps, hr, detected.first, detected.second, from, to)
        assertEquals(listOf(local(date, 8, 0) to local(date, 9, 30)), n)
    }

    @Test fun scorerUsesTheCorrection() {
        // a still night 23:00–07:00 with heart rate; the person says they lay awake 03:00–04:00 and got up at 06:00
        val steps = HashMap<Long, Int>(); val hr = HashMap<Long, Int>()
        val (from, to) = NightEdits.window(date, zone)
        var t = from
        while (t < to) {
            if (t !in detected.first until detected.second && (t / 60) % 3 == 0L) steps[t] = 20
            if ((t / 60) % 10 == 0L) hr[t] = if (t in detected.first until detected.second) 55 else 80
            t += 60
        }
        val input = SleepScorer.Input(steps, emptyMap(), hr, stepsKnownUntilUtc = to + 3600)
        val plain = SleepScorer.score(date, zone, input).nightOrNull!!
        val c = NightEdits.apply(plain.onsetUtc to plain.wakeUtc, listOf(
            edit(NightEdits.Kind.BOUNDS, local(eve, 23, 0), local(date, 6, 0)),
            edit(NightEdits.Kind.AWAKE, local(date, 3, 0), local(date, 4, 0))))
        val fixed = SleepScorer.score(date, zone, input.copy(correction = c)).nightOrNull!!
        assertEquals(local(eve, 23, 0), fixed.onsetUtc)
        assertEquals(local(date, 6, 0), fixed.wakeUtc)
        assertEquals(60, fixed.awakeMin)
        assertEquals(6 * 60, fixed.asleepMin)
        assertTrue(fixed.score < plain.score)
        assertTrue(fixed.notes.any { it.startsWith("Times corrected by you") })
    }

    /**
     * 21 Dec 2026: moving "Fell asleep" an hour earlier changed the times under the total but not the total: the
     * ring's codes (0 outside its own sleep) and a restless hand counted every added minute as awake.
     */
    @Test fun timeYouAddToTheNightCountsAsSleep() {
        // the ring coded 00:00–07:00 as sleep and everything else as awake; a restless hour before it, a walk at 07:30
        val steps = HashMap<Long, Int>(); val hr = HashMap<Long, Int>(); val codes = HashMap<Long, Int>(); val motion = HashMap<Long, Int>()
        val (from, to) = NightEdits.window(date, zone)
        val coded = local(date, 0, 0) until local(date, 7, 0)
        val inBed = local(eve, 23, 0) until local(date, 8, 0)
        var t = from
        while (t < to) {
            if (t !in inBed && (t / 60) % 3 == 0L) steps[t] = 20
            if (t in local(date, 7, 30) until local(date, 7, 35)) steps[t] = 15
            if (t in local(eve, 23, 0) until local(date, 0, 0) && (t / 60) % 4 == 0L) motion[t] = 200
            codes[t] = if (t in coded) 50 else 0
            if ((t / 60) % 10 == 0L) hr[t] = if (t in inBed) 55 else 80
            t += 60
        }
        val input = SleepScorer.Input(steps, codes, hr, motion, stepsKnownUntilUtc = to + 3600)
        val plain = SleepScorer.score(date, zone, input).nightOrNull!!
        assertEquals(local(date, 0, 0), plain.onsetUtc)
        assertEquals(local(date, 7, 0), plain.wakeUtc)
        val c = NightEdits.apply(plain.onsetUtc to plain.wakeUtc, listOf(edit(NightEdits.Kind.BOUNDS, local(eve, 23, 0), local(date, 8, 0))))
        val fixed = SleepScorer.score(date, zone, input.copy(correction = c)).nightOrNull!!
        assertEquals(local(eve, 23, 0), fixed.onsetUtc)
        assertEquals(local(date, 8, 0), fixed.wakeUtc)
        // two hours added, all of it asleep but the five minutes on your feet
        assertEquals(plain.asleepMin + 120 - 5, fixed.asleepMin)
        assertEquals(plain.awakeMin + 5, fixed.awakeMin)
        // time you mark awake in the part you added still counts as awake
        val lay = NightEdits.apply(plain.onsetUtc to plain.wakeUtc, listOf(edit(NightEdits.Kind.BOUNDS, local(eve, 23, 0), local(date, 8, 0)),
            edit(NightEdits.Kind.AWAKE, local(eve, 23, 0), local(eve, 23, 30))))
        assertEquals(fixed.asleepMin - 30, SleepScorer.score(date, zone, input.copy(correction = lay)).nightOrNull!!.asleepMin)
    }

    /**
     * 21 Dec 2026: with the ring disconnected since the early morning, setting a wake time after its last sync left
     * the night's times where they were until the ring reconnected: the corrected end was cut back to that sync.
     */
    @Test fun aWakeTimeAfterTheLastSyncIsKept() {
        val steps = HashMap<Long, Int>(); val hr = HashMap<Long, Int>()
        val (from, _) = NightEdits.window(date, zone)
        val synced = local(date, 6, 0)
        var t = from
        while (t < synced) {
            val still = t in local(eve, 23, 0) until local(date, 5, 30)
            if (!still && (t / 60) % 3 == 0L) steps[t] = 20
            if ((t / 60) % 10 == 0L) hr[t] = if (still) 55 else 80
            t += 60
        }
        val input = SleepScorer.Input(steps, emptyMap(), hr, stepsKnownUntilUtc = synced)
        val plain = SleepScorer.score(date, zone, input).nightOrNull!!
        assertTrue(plain.wakeUtc <= synced)
        val c = NightEdits.apply(plain.onsetUtc to plain.wakeUtc, listOf(edit(NightEdits.Kind.BOUNDS, plain.onsetUtc, local(date, 7, 30))))
        val fixed = SleepScorer.score(date, zone, input.copy(correction = c)).nightOrNull!!
        assertEquals(plain.onsetUtc, fixed.onsetUtc)
        assertEquals(local(date, 7, 30), fixed.wakeUtc)
        assertEquals((fixed.wakeUtc - fixed.onsetUtc) / 60, fixed.stages.size.toLong())
    }
}
