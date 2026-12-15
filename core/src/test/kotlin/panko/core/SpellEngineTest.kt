package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.core.MotionLabel.Flick
import panko.core.PoseEngine.Pose
import panko.core.SpellEngine.Out
import panko.core.SpellEngine.Step

class SpellEngineTest {
    private val all = SpellEngine.defaults().map { it.copy(enabled = true) }
    private fun fired(out: List<Out>) = out.filterIsInstance<Out.Fired>().map { it.spell.id }

    @Test fun singleMoveSpellsFireAtOnce() {
        val e = SpellEngine(all)
        assertEquals(listOf("snap"), fired(e.onMove(Step.SNAP, 1_000)))
        assertFalse(e.inProgress)
        assertEquals(listOf("shake"), fired(e.onMove(Step.SHAKE, 3_000)))
    }

    @Test fun flickThenDoubleKnock() {
        val e = SpellEngine(all)
        val first = e.onMove(Step.flick(Flick.DOWN), 1_000)
        assertEquals(listOf(Out.Step(1)), first)
        assertTrue(e.active)
        val k1 = e.onKnock(1_500)
        assertTrue(k1.taken)
        assertTrue(fired(k1.out).isEmpty())
        val k2 = e.onKnock(1_800)
        assertTrue(k2.taken)
        assertEquals(listOf("flick_down_double"), fired(k2.out))
        assertFalse(e.inProgress)
    }

    @Test fun aSlowSecondKnockFailsAndIsDropped() {
        val e = SpellEngine(all, doubleKnockMs = 400)
        e.onMove(Step.flick(Flick.DOWN), 1_000)
        e.onKnock(1_500)
        val late = e.onKnock(2_200)   // within the 800 ms step, but not a double
        assertTrue(late.taken)
        assertTrue(late.out.single() is Out.Failed)
        assertFalse(e.inProgress)
    }

    @Test fun timeoutFails() {
        val e = SpellEngine(all)
        e.onMove(Step.flick(Flick.DOWN), 1_000)
        assertTrue(e.tick(1_700).isEmpty())
        val out = e.tick(1_900)
        assertTrue(out.single() is Out.Failed)
        assertFalse(e.inProgress)
        // after it failed, a knock is a knock again
        assertFalse(e.onKnock(2_000).taken)
    }

    @Test fun palmUpHoldThenFlick() {
        val e = SpellEngine(all)
        var out = emptyList<Out>()
        for (t in 0L..600L step 20) out = out + e.onPose(Pose.START, t)
        assertEquals(listOf(Out.Step(1, quiet = true)), out)
        assertTrue(e.inProgress)
        assertFalse(e.active)
        // holding on doesn't time out; the wait starts when you let go
        for (t in 620L..2_000L step 20) assertTrue(e.onPose(Pose.START, t).isEmpty())
        e.onPose(null, 2_020)
        assertEquals(listOf("palm_flick_left"), fired(e.onMove(Step.flick(Flick.LEFT), 2_300)))
    }

    @Test fun palmUpAndAKnockStaysTheGestureSwitch() {
        val e = SpellEngine(all)
        for (t in 0L..600L step 20) e.onPose(Pose.START, t)
        val k = e.onKnock(700)
        assertFalse(k.taken)
        assertFalse(e.inProgress)
    }

    @Test fun shortPalmUpIsNothing() {
        val e = SpellEngine(all)
        for (t in 0L..300L step 20) assertTrue(e.onPose(Pose.START, t).isEmpty())
        assertFalse(e.inProgress)
        // a flick without the hold opens nothing here (no spell starts with flick up alone)
        assertTrue(e.onMove(Step.flick(Flick.UP), 400).isEmpty())
    }

    @Test fun wrongMoveFailsThenStartsAfresh() {
        val e = SpellEngine(all)
        e.onMove(Step.flick(Flick.DOWN), 1_000)
        val out = e.onMove(Step.SNAP, 1_200)
        assertTrue(out[0] is Out.Failed)
        assertEquals(listOf("snap"), fired(out))
    }

    @Test fun holdStepAfterAFlick() {
        val tilt = SpellEngine.Spell("x", "Next", listOf(Step.flick(Flick.RIGHT), Step.hold(Pose.LEFT)), "media_next", true)
        val e = SpellEngine(listOf(tilt))
        e.onMove(Step.flick(Flick.RIGHT), 1_000)
        assertTrue(e.onPose(Pose.LEFT, 1_500).isEmpty())
        // the hold began within the step and may finish after it
        assertTrue(e.onPose(Pose.LEFT, 1_850).isEmpty())
        assertEquals(listOf("x"), fired(e.onPose(Pose.LEFT, 1_900)))
    }

    @Test fun conflictRule() {
        fun p(vararg s: Step) = SpellEngine.problem(SpellEngine.Spell("n", "New", s.toList(), "none"), all)
        assertNotNull(p(Step.KNOCK_STEP, Step.flick(Flick.UP)))                       // bare knock
        assertNotNull(p(Step.hold(Pose.LEFT), Step.flick(Flick.UP)))                  // bare tilt
        assertNotNull(p(Step.hold(Pose.START), Step.KNOCK_STEP))                      // palm up + knock is the switch
        assertNotNull(p(Step.SNAP, Step.KNOCK_STEP))                                  // "snap" is the start of it
        assertNotNull(p(Step.flick(Flick.DOWN)))                                      // the start of "flick down, double knock"
        assertNotNull(p(Step.flick(Flick.DOWN), Step.DOUBLE))                         // same moves
        assertNotNull(p(Step.SNAP, Step.SNAP, Step.SNAP, Step.SNAP, Step.SNAP))       // too long
        assertNull(p(Step.flick(Flick.UP), Step.KNOCK_STEP))
        assertNull(p(Step.hold(Pose.START), Step.flick(Flick.RIGHT), Step.DOUBLE))
        assertNull(p(Step.flick(Flick.DOWN), Step.KNOCK_STEP, Step.flick(Flick.UP)))  // K then flick ≠ K, K2
    }

    @Test fun defaultsAreValidAndOffAndRoundTrip() {
        val d = SpellEngine.defaults()
        assertTrue(d.none { it.enabled })
        for (s in d) assertNull(s.name, SpellEngine.problem(s, d))
        assertEquals(d, SpellEngine.decode(SpellEngine.encode(d)))
        assertNull(SpellEngine.decode(null))
    }

    @Test fun readinessNeedsEachMoveAtNinetyPercent() {
        val spell = SpellEngine.defaults().first { it.id == "flick_down_double" }
        assertFalse(spell.ready(null))
        val stats = mapOf(MotionLabel.FLICK_DOWN to FlickTuner.LabelStats(MotionLabel.FLICK_DOWN, 20, 19, mapOf("flick_down" to 19, "none" to 1)))
        assertTrue(spell.ready(FlickTuner.Fit(FlickDetector.Config(), mapOf(MotionLabel.FLICK_DOWN to 5), stats)))
        val weak = mapOf(MotionLabel.FLICK_DOWN to FlickTuner.LabelStats(MotionLabel.FLICK_DOWN, 20, 17, emptyMap()))
        assertEquals(listOf(MotionLabel.FLICK_DOWN), spell.notReady(FlickTuner.Fit(FlickDetector.Config(), emptyMap(), weak)))
    }
}
