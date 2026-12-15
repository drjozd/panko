package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.core.GestureTuner.PoseTry
import panko.core.GestureTuner.Settings
import panko.core.PoseEngine.Pose
import kotlin.math.cos
import kotlin.math.sin

class GestureTunerTest {
    private val poses = mapOf(
        Pose.NEUTRAL to Vec3(0.0, 0.0, 1.0), Pose.LEFT to Vec3(-1.0, 0.0, 0.0), Pose.RIGHT to Vec3(1.0, 0.0, 0.0),
        Pose.UP to Vec3(0.0, 1.0, 0.0), Pose.DOWN to Vec3(0.0, -1.0, 0.0), Pose.START to Vec3(0.0, 0.0, -1.0),
    )
    private val current = Settings(45, 150, 600)

    /** Gravity tilted [deg] from rest towards +x (right). */
    private fun right(deg: Double) = Math.toRadians(deg).let { Vec3(sin(it), 0.0, cos(it)) }

    /** A try that ramps up to [peakDeg] and holds it for [holdMs]. */
    private fun tryRight(peakDeg: Double, holdMs: Long): PoseTry {
        val s = mutableListOf<Pair<Long, Double>>()
        var t = 0L
        for (d in 0..peakDeg.toInt() step 5) { s += t to GestureTuner.reach(poses, right(d.toDouble()), Pose.RIGHT); t += 50 }
        val end = t + holdMs
        while (t <= end) { s += t to GestureTuner.reach(poses, right(peakDeg), Pose.RIGHT); t += 50 }
        return PoseTry(Pose.RIGHT, s, true)
    }

    @Test fun reachFollowsTheClassifier() {
        assertEquals(0.0, GestureTuner.reach(poses, right(0.0), Pose.RIGHT), 1e-6)
        assertEquals(0.5, GestureTuner.reach(poses, right(45.0), Pose.RIGHT), 1e-6)
        // towards right, so no reach towards left
        assertEquals(0.0, GestureTuner.reach(poses, right(30.0), Pose.LEFT), 1e-6)
    }

    @Test fun lightTilterGetsALowerThresholdAboveRestNoise() {
        // peaks around 35°: reach about 0.39
        val tries = List(6) { tryRight(35.0, 600) }
        val rest = GestureTuner.restReach(poses, listOf(right(3.0), right(5.0), right(2.0)))
        val p = GestureTuner.propose(current, tries, rest, emptyList())
        assertTrue("lower than 45: ${p.settings.enterPct}", p.settings.enterPct < 45)
        assertTrue("above rest drift", p.settings.enterPct / 100.0 > rest.max())
        assertTrue(p.changes(current))
    }

    @Test fun restNoiseSetsTheFloor() {
        val tries = List(5) { tryRight(25.0, 600) }   // reach about 0.28
        val rest = List(20) { GestureTuner.reach(poses, right(20.0), Pose.RIGHT) } // a restless hand: 0.22
        val p = GestureTuner.propose(current, tries, rest, emptyList())
        assertEquals(30, p.settings.enterPct)
        assertTrue(p.notes.any { it.contains("close together") })
    }

    @Test fun holdTimeIsWellUnderHowLongYouHeld() {
        val tries = List(5) { tryRight(60.0, 300) }
        val p = GestureTuner.propose(current, tries, emptyList(), emptyList())
        assertTrue(p.settings.settleMs in 60..200)
        assertEquals(0, p.settings.settleMs % 10)
    }

    @Test fun doubleKnockWindowCoversTheSlowestDouble() {
        val p = GestureTuner.propose(current, emptyList(), emptyList(), listOf(320L, 410L, 560L, 380L))
        assertEquals(750, p.settings.doubleKnockMs)  // 560 × 1.25 + 50 = 750
        assertEquals(45, p.settings.enterPct)         // too few pose tries: unchanged
        assertEquals(150, p.settings.settleMs)
        val quick = GestureTuner.propose(current, emptyList(), emptyList(), listOf(150L, 180L, 200L))
        assertEquals(300, quick.settings.doubleKnockMs)
    }

    @Test fun tooFewTriesChangeNothing() {
        val p = GestureTuner.propose(current, List(2) { tryRight(60.0, 500) }, emptyList(), listOf(400L))
        assertEquals(current, p.settings)
        assertEquals(2, p.notes.size)
    }

    @Test fun heldMsAndQuantile() {
        assertEquals(100L, GestureTuner.heldMs(listOf(0L to 0.1, 50L to 0.5, 100L to 0.6, 150L to 0.5, 200L to 0.2), 0.45))
        assertEquals(2.5, GestureTuner.quantile(listOf(1.0, 2.0, 3.0, 4.0), 0.5), 1e-9)
    }
}
