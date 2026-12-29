package panko.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkoutTest {
    private val pts = listOf(Workout.Point(5, 100, false), Workout.Point(10, 120, false), Workout.Point(15, 120, true), Workout.Point(20, 140, false))

    @Test fun pointsSurviveTheDatabaseCell() {
        assertEquals(pts, Workout.decode(Workout.encode(pts)))
        assertEquals(emptyList<Workout.Point>(), Workout.decode(null))
        assertEquals(listOf(Workout.Point(5, 100, false)), Workout.decode("5:100,rubbish,9:999,-1:80,7"))
    }

    @Test fun summaryLeavesHeldValuesOut() {
        val s = Workout.summarise(pts, 20)
        assertEquals(120, s.avg); assertEquals(140, s.max); assertEquals(100, s.min)
        assertEquals(0.75f, s.covered, 0.001f)
        assertNull(Workout.summarise(emptyList(), 600).avg)
    }

    @Test fun oneValueAMinuteForTheDayChart() {
        // starts 20 s into a minute: three measured points in the first minute, a held one and a measured one in the next
        val r = Workout.Record(kind = Workout.Kind.WALK, startUtc = 6020, endUtc = 6200, points = listOf(
            Workout.Point(0, 100, false), Workout.Point(5, 140, false), Workout.Point(10, 104, false),
            Workout.Point(40, 180, true), Workout.Point(45, 110, false), Workout.Point(130, 90, true)))
        assertEquals(listOf(6000L to 104, 6060L to 110), Workout.perMinute(r))
    }

    @Test fun zones() {
        assertEquals(180, Workout.maxHeartRate(40))
        assertEquals(listOf(0, 1, 2, 3, 4, 5), listOf(80, 90, 108, 126, 144, 162).map { Workout.zone(it, 180) })
        assertArrayEquals(intArrayOf(0, 5, 5, 5, 0, 0), Workout.zoneSeconds(pts, 180))
    }
}
