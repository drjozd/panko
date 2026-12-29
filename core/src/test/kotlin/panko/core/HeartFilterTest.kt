package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class HeartFilterTest {
    private val t0 = 1_796_000_040L // the start of a minute

    private fun minute(i: Int) = t0 + i * 60L

    /** Readings every minute from [values]; null leaves the minute out. */
    private fun every(values: List<Int?>) = values.mapIndexedNotNull { i, v -> v?.let { minute(i) to it } }.toMap()

    @Test fun aQuietDayIsLeftAlone() {
        val hr = every(List(120) { 62 + (it * 7) % 9 })
        val c = HeartFilter.clean(hr, emptyMap())
        assertTrue(c.hidden.isEmpty())
        assertEquals(120, c.shown.size)
        assertEquals(hr.keys.sorted(), c.shown.map { it.first })
    }

    @Test fun oneReadingFarFromItsNeighboursIsASpike() {
        val values = MutableList<Int?>(40) { 68 + it % 5 }
        values[12] = 151   // a hand reaching for something
        values[30] = 47    // missed beats read as half the rate
        val c = HeartFilter.clean(every(values), emptyMap())
        assertEquals(mapOf(minute(12) to HeartFilter.Reason.SPIKE, minute(30) to HeartFilter.Reason.SPIKE), c.hidden)
        assertEquals(38, c.shown.size)
        assertTrue("a spike is not a moving reading", c.moving.isEmpty())
    }

    @Test fun aChangeThatLastsStays() {
        // on a bike: no steps, the heart rate climbs and stays up for a quarter of an hour
        val values = List(15) { 70 + it % 4 } + listOf(96, 118, 131) + List(15) { 138 + it % 6 } + listOf(120, 101, 88) + List(15) { 76 + it % 4 }
        val c = HeartFilter.clean(every(values), emptyMap())
        assertTrue("hidden: ${c.hidden}", c.hidden.isEmpty())
    }

    @Test fun readingsFarApartAreNeverSpikes() {
        // battery saver: a reading every half hour has no neighbours within ten minutes
        val hr = (0 until 20).associate { minute(it * 30) to if (it == 7) 150 else 66 }
        assertTrue(HeartFilter.clean(hr, emptyMap()).hidden.isEmpty())
    }

    @Test fun onAWalkTheStepRateAndItsMultiplesAreNotAHeartRate() {
        // ten minutes at 108 steps a minute, started and ended part-way through a minute
        val steps = HashMap<Long, Int>().apply { put(minute(10), 41); for (i in 11..19) put(minute(i), 108); put(minute(20), 33) }
        val values = MutableList<Int?>(40) { 72 + it % 4 }
        values[10] = 163   // one and a half times the step rate
        values[11] = 165
        values[12] = 54    // half of it
        values[13] = 109   // the step rate itself
        values[14] = 160
        values[15] = 131   // none of them: stays, with 133 beside it
        values[16] = 133
        values[17] = 166
        values[18] = 212   // twice
        values[19] = 104
        values[20] = 158
        val c = HeartFilter.clean(every(values), steps)
        for (i in listOf(10, 11, 12, 13, 14, 17, 18, 19, 20)) assertEquals("minute $i", HeartFilter.Reason.RHYTHM, c.hidden[minute(i)])
        assertTrue(minute(15) !in c.hidden && minute(16) !in c.hidden)
        assertEquals(9, c.hidden.size)
        // left out of the figures, but handed over in time order to be drawn as "while moving"
        assertEquals(listOf(10, 11, 12, 13, 14, 17, 18, 19, 20).map { minute(it) }, c.moving.map { it.first })
        assertEquals(listOf(163, 165, 54, 109, 160, 166, 212, 104, 158), c.moving.map { it.second })
        assertTrue(c.moving.none { it in c.shown })
    }

    @Test fun aFewStepsAreNotAWalk() {
        // pottering about: 25 steps in a minute say nothing of a rhythm
        val steps = mapOf(minute(5) to 25, minute(6) to 12)
        val values = MutableList<Int?>(20) { 80 }
        values[5] = 81
        val c = HeartFilter.clean(every(values), steps)
        assertTrue(c.hidden.isEmpty())
    }

    @Test fun aMovingHandsReadingAloneIsHidden() {
        val values = MutableList<Int?>(20) { 70 }
        values[3] = 96
        val quality = mapOf(
            minute(3) to HeartFilter.quality(0x02, 140),   // read on a moving hand, nothing near its value
            minute(4) to HeartFilter.quality(0x00, 140),   // movement in the minute, but the reading itself was still
            minute(5) to HeartFilter.quality(0x00, 0),
            minute(9) to HeartFilter.quality(0x02, 90),    // read on a moving hand, and the readings around it agree
        )
        val c = HeartFilter.clean(every(values), emptyMap(), quality)
        assertEquals(mapOf(minute(3) to HeartFilter.Reason.MOVING), c.hidden)
        assertEquals(listOf(minute(3) to 96), c.moving)
        assertEquals(HeartFilter.QUALITY_MOVING or 140, HeartFilter.quality(0x02, 140))
        assertEquals(37, HeartFilter.quality(0x00, 37))
        assertEquals(0, HeartFilter.quality(0, 0))
    }

    @Test fun aClimbReadOnAMovingHandShows() {
        // a trail: every reading from minute 10 to 39 is graded moving, some minutes have none, and the steps are too
        // few or too uneven for the walking rule (rough ground). The heart rate climbs to the 130s and stays there.
        val values = MutableList<Int?>(60) { 72 + it % 3 }
        val climb = listOf(88, 97, null, 109, 116, null, 124, 129, 131, null, 134, 133, 136, null, null, 135, 138, 137, null, 134,
            131, null, 126, 119, null, 111, 104, 96, null, 88)
        for ((i, v) in climb.withIndex()) values[10 + i] = v
        val quality = (10..39).associate { minute(it) to HeartFilter.quality(0x02, 120) }
        val c = HeartFilter.clean(every(values), emptyMap(), quality)
        // the climb and the time at the top show; a few readings on the steepest part of the way up and down, where
        // the heart rate changed by ten beats from one minute to the next, have nothing near enough to stand by them
        val every = every(values)
        assertTrue("hidden: ${c.hidden}", c.hidden.all { (t, why) -> why == HeartFilter.Reason.MOVING && every.getValue(t) < 100 })
        assertTrue("hidden: ${c.hidden}", c.hidden.size <= 3)
        assertEquals(138, c.shown.maxOf { it.second })
        assertEquals(15, c.shown.count { it.second >= 110 })
    }

    @Test fun movingReadingsThatDisagreeAreHidden() {
        // a hand at work: the ring's moving readings jump about and no two others stand by any of them
        val values = MutableList<Int?>(40) { null }
        for (i in 0 until 10) values[i] = 70
        val jumps = listOf(112, null, 141, null, 93, null, 167, null, 124, null)
        for ((i, v) in jumps.withIndex()) values[12 + i] = v
        val quality = (12..21).associate { minute(it) to HeartFilter.quality(0x02, 200) }
        val c = HeartFilter.clean(every(values), emptyMap(), quality)
        assertEquals(5, c.hidden.size)
        assertTrue(c.hidden.values.all { it == HeartFilter.Reason.MOVING })
        assertEquals(70, c.shown.maxOf { it.second })
    }

    @Test fun onAWalkTheStepRateStillWinsOverAgreement() {
        // five moving readings in a row that agree with each other, on one and a half times the step rate
        val steps = (10..14).associate { minute(it) to 108 }
        val values = MutableList<Int?>(30) { 72 }
        for (i in 10..14) values[i] = 160 + i % 3
        val quality = (10..14).associate { minute(it) to HeartFilter.quality(0x02, 200) }
        val c = HeartFilter.clean(every(values), steps, quality)
        assertEquals(5, c.hidden.size)
        assertTrue(c.hidden.values.all { it == HeartFilter.Reason.RHYTHM })
    }

    @Test fun gradeBytesOfAHeartRatePacket() {
        fun pkt(h: String) = Bytes.parseHex(h).copyOf(20)
        val clock = RingClock(java.time.ZoneOffset.UTC)
        // stock: bytes 6 and 7 are zero
        val stock = Decoder.decode(pkt("16a08045c06a0000494949494949494949494949"), clock) as RingEvent.HeartRateMinutes
        assertEquals(0, stock.grade); assertEquals(0, stock.movement)
        // Panko firmware 1.210: read on a moving hand, movement count 0x25
        val graded = Decoder.decode(pkt("16a08045c06a0225494949494949494949494949"), clock) as RingEvent.HeartRateMinutes
        assertEquals(2, graded.grade); assertEquals(0x25, graded.movement)
        assertEquals(stock.minuteAverages(), graded.minuteAverages())
    }

    /** The ring's own minute log of 25-26 Nov 2026 (firmware 1.205): utc_minute steps heart_rate movement. */
    @Test fun theNightOf26November() {
        val file = listOf("../firmware/tests/data/night_26nov.txt", "firmware/tests/data/night_26nov.txt").map(::File).first { it.exists() }
        val rows = file.readLines().filter { !it.startsWith("#") }.map { l -> l.trim().split(Regex("\\s+")).map { it.toLong() } }
        val hr = rows.filter { it[2] > 0 }.associate { it[0] * 60 to it[2].toInt() }
        val steps = rows.filter { it[1] > 0 }.associate { it[0] * 60 to it[1].toInt() }
        val movement = rows.associate { it[0] * 60 to it[3].toInt() }
        val c = HeartFilter.clean(hr, steps)
        assertEquals(374, hr.size)
        assertEquals(7, c.hidden.size)
        assertTrue(c.hidden.values.all { it == HeartFilter.Reason.SPIKE })
        // every one of them in a minute the ring logged movement, none in a still one
        assertTrue(c.hidden.keys.all { movement.getValue(it) > 5 })
        assertEquals(listOf(91, 94, 95, 100, 102, 124, 141), c.hidden.keys.map { hr.getValue(it) }.sorted())
        // what is left of the night itself (from 00:10 local, minute 29926870 on) stays under 90
        assertTrue(c.shown.filter { it.first >= 29_926_870L * 60 }.all { it.second < 90 })
    }
}
