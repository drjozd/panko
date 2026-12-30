package panko.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** The ring's awake minutes, trimmed and counted ([SleepScorer.trimAwake], [SleepScorer.settled], [SleepScorer.longWakeUps]). */
class RingAwakeTest {
    private val A = SleepScorer.AWAKE
    private val L = SleepScorer.LIGHT

    /** One strong turn in bed reaches the app as five awake minutes: trimmed, nothing is left of it. */
    @Test fun oneTurnIsNotAWakeUp() {
        val codes = intArrayOf(40, 40, 0, 0, 0, 0, 0, 40, 99)
        assertArrayEquals(intArrayOf(40, 40, 40, 40, 0, 40, 40, 40, 99), SleepScorer.trimAwake(codes))
        assertArrayEquals(intArrayOf(40, 40, 40, 40, 40, 99), SleepScorer.trimAwake(intArrayOf(40, 0, 0, 0, 0, 99)))
    }

    /** A long stretch awake stays awake, two minutes shorter at each end; minutes without a code stay without one. */
    @Test fun aLongWakeStaysAwake() {
        val codes = IntArray(20) { if (it in 3..14) 0 else if (it == 19) -1 else 40 }
        val out = SleepScorer.trimAwake(codes)
        assertEquals((5..12).toList(), out.indices.filter { out[it] == 0 })
        assertEquals(-1, out[19])
    }

    @Test fun nightRunsFromFirstToLastSettledSleep() {
        // four still minutes, a quarter of an hour awake, the night, then awake with short still spells
        val stages = IntArray(4) { L } + IntArray(15) { A } + IntArray(200) { L } + IntArray(8) { A } + IntArray(6) { L } + IntArray(9) { A } + IntArray(3) { L }
        assertEquals(19 to 219, SleepScorer.settled(stages))
        assertNull(SleepScorer.settled(IntArray(9) { L } + IntArray(3) { A } + IntArray(9) { L }))
    }

    @Test fun onlyLongWakeUpsCount() {
        val night = IntArray(30) { L } + IntArray(4) { A } + IntArray(30) { L } + IntArray(5) { A } + IntArray(30) { L } +
            IntArray(3) { A } + IntArray(1) { L } + IntArray(3) { A } + IntArray(30) { L }
        assertEquals(3, SleepScorer.wakeUps(night))
        // four minutes: brief. Five: long. Three and three a minute apart: one wake-up of six.
        assertEquals(2, SleepScorer.longWakeUps(night))
        assertEquals(0, SleepScorer.longWakeUps(IntArray(60) { L }))
    }

    /** A whole night through the scorer: stirs vanish, lying awake at either end is outside the night, restfulness is full. */
    @Test fun aNightOfTurnsScoresAsRestful() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 12, 29)
        val t0 = date.minusDays(1).atTime(18, 0).atZone(zone).toEpochSecond()
        fun at(min: Int) = t0 + min * 60L
        val codes = HashMap<Long, Int>(); val steps = HashMap<Long, Int>(); val hr = HashMap<Long, Int>()
        // in bed 00:30 (minute 390) to 07:40 (820): asleep from 00:50, awake from 07:00, a turn every hour
        for (m in 390 until 820) codes[at(m)] = when {
            m in 394 until 410 -> 0                 // settling
            m >= 790 && (m - 790) % 14 < 10 -> 0    // awake in the morning, still now and then
            m in 410 until 790 && (m - 410) % 60 in 30 until 35 -> 0   // one turn: five minutes of codes
            else -> 40
        }
        for (m in 0 until 1200) if (m < 380 || m >= 830) steps[at(m)] = 20
        for (m in 380 until 830 step 5) hr[at(m)] = 60
        val before = SleepScorer.wakeUps(IntArray(430) { if (codes[at(390 + it)] == 0) A else L })
        assertTrue(before >= 9)
        val n = SleepScorer.score(date, zone, SleepScorer.Input(steps, codes, hr, stepsKnownUntilUtc = at(1200))).nightOrNull!!
        assertEquals(SleepScorer.Source.RING, n.source)
        assertEquals(at(408), n.onsetUtc)    // the settling stretch is trimmed by two minutes like any other
        assertEquals(at(792), n.wakeUtc)
        assertEquals(6, n.awakeBouts)        // what is left of each turn: its one moving minute
        assertEquals(6, n.awakeMin)
        assertEquals(0, n.longWakeUps)
        assertEquals(100, n.contributors["Restfulness"])
    }

    /** Up at 07:00, sitting still: the ring sends no codes for that half hour, then a few asleep minutes. The night ends at 07:00. */
    @Test fun aStretchWithoutCodesDoesNotEndTheNight() {
        val zone = ZoneId.of("UTC")
        val date = LocalDate.of(2026, 12, 30)
        val t0 = date.minusDays(1).atTime(18, 0).atZone(zone).toEpochSecond()
        fun at(min: Int) = t0 + min * 60L
        val codes = HashMap<Long, Int>(); val steps = HashMap<Long, Int>(); val hr = HashMap<Long, Int>()
        for (m in 360 until 780) codes[at(m)] = 40          // 00:00 to 07:00
        for (m in 810 until 819) codes[at(m)] = 40          // 07:30 to 07:39, still on the sofa
        for (m in 0 until 1200) if (m < 350 || m >= 830) steps[at(m)] = 20
        for (m in 350 until 830 step 5) hr[at(m)] = 60
        val n = SleepScorer.score(date, zone, SleepScorer.Input(steps, codes, hr, stepsKnownUntilUtc = at(1200))).nightOrNull!!
        assertEquals(at(360), n.onsetUtc)
        assertEquals(at(780), n.wakeUtc)
        assertEquals(0, n.awakeMin)
    }
}
