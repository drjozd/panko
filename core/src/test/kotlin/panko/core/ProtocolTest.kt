package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private fun hex(b: ByteArray) = Bytes.hex(b)
    private fun pkt(h: String) = Bytes.parseHex(h).copyOf(20)

    @Test fun autoHeartRateMatchesJRingCapture() {
        // JRing 2.0.2 sent 19 00 00 17 3b 01 1e 01
        assertEquals("190000173b011e01" + "00".repeat(12), hex(Commands.autoHeartRate(0, 0, 23, 59, true, 30)))
    }

    @Test fun shortVideoSettingsMatchCapture() {
        assertEquals("1b0101000000160008000001005000000000000000".substring(0, 40), hex(Commands.deviceSettings(true)))
        assertEquals("1b0101000000160008000000005000000000000000".substring(0, 40), hex(Commands.deviceSettings(false)))
    }

    @Test fun timeSyncSendsLocalWallClock() {
        // 2026-10-12 03:00:00 UTC, Sydney +11 h
        val b = Commands.timeSync(1_791_774_000L, 11 * 3600)
        assertEquals(1, b[0].toInt())
        assertEquals(1_791_774_000L + 39_600, Bytes.u32(b, 1))
        assertEquals(11, b[5].toInt())
    }

    @Test fun decodesHistoryTimestampsBackToUtc() {
        val clock = RingClock(java.time.ZoneOffset.ofHours(11))
        val ringTs = 1_791_774_000L + 39_600
        val p = ByteArray(20); p[0] = 0x10; Bytes.putU32(p, 1, ringTs); p[5] = 12; p[19] = 3
        val ev = Decoder.decode(p, clock) as RingEvent.StepBlock
        assertEquals(1_791_774_000L, ev.startUtc)
        assertEquals(12, ev.steps[0]); assertEquals(3, ev.steps[14])
    }

    @Test fun featureBitmapOfTheTestRing() {
        val ev = Decoder.decode(pkt("2062e00728090afebb000000"), RingClock(java.time.ZoneOffset.UTC)) as RingEvent.Features
        assertTrue(ev.has(6))   // HEART
        assertTrue(ev.has(29))  // BLOOD_OXYGEN
        assertTrue(ev.has(5))
        assertFalse(ev.has(10)) // no temperature
    }

    @Test fun heartRateMinutesAverageValidSamples() {
        val p = pkt("16a0" + "00000000" + "0000" + "4b4c4d004e4f" + "000000000000")
        Bytes.putU32(p, 2, 1000L)
        val ev = Decoder.decode(p, RingClock(java.time.ZoneOffset.UTC)) as RingEvent.HeartRateMinutes
        val m = ev.minuteAverages()
        assertEquals(1, m.size)
        assertEquals(1000L to 77, m[0]) // (75+76+77+78+79)/5
    }

    @Test fun realHeartRatePacketIsOneReading() {
        // from the 3 Oct sleep probe: one scheduled measurement, 12 identical samples of 73 bpm
        val ev = Decoder.decode(pkt("16a08045c06a0000494949494949494949494949"), RingClock(java.time.ZoneOffset.UTC)) as RingEvent.HeartRateMinutes
        assertEquals(listOf(0x6ac04580L to 73), ev.minuteAverages())
    }

    @Test fun realActivityPacketsFromCapture() {
        val c = RingClock(java.time.ZoneOffset.UTC)
        val a = Decoder.decode(pkt("037fbdba6a490000003800000001000000000000"), c) as RingEvent.Activity
        assertEquals(73, a.steps); assertEquals(56, a.distanceM); assertEquals(1, a.kcal); assertFalse(a.summary)
        assertTrue((Decoder.decode(pkt("137fbdba6a000000000000000000000000000000"), c) as RingEvent.Activity).summary)
    }

    @Test fun sensorFrameAccelerometer() {
        // palm down sample from 28 Sep: (-80, 564, 852)
        val p = ByteArray(20); p[0] = 0x50
        fun put(i: Int, v: Int) { p[i] = (v and 0xFF).toByte(); p[i + 1] = ((v shr 8) and 0xFF).toByte() }
        put(11, -80); put(13, 564); put(15, 852); p[18] = 77
        val ev = Decoder.decode(p, RingClock(java.time.ZoneOffset.UTC)) as RingEvent.Sensor
        assertEquals(-80 / 1024.0, ev.ax.toDouble(), 1e-4)
        assertEquals(852 / 1024.0, ev.az.toDouble(), 1e-4)
        assertEquals(77, ev.battery)
        assertFalse(ev.charging)
    }

    /** Byte 2 is the ring's status byte; bit 1 is the charge pin (P0_7 low = charging). */
    @Test fun sensorFrameChargingBit() {
        val p = ByteArray(20); p[0] = 0x50; p[2] = 0x02
        assertTrue((Decoder.decode(p, RingClock(java.time.ZoneOffset.UTC)) as RingEvent.Sensor).charging)
    }

    @Test fun dstChangeKeepsOldRecordsRight() {
        // a record written at 01:30 local on 3 Oct (Sydney AEST, +10) read back after DST began (+11)
        val clock = RingClock(java.time.ZoneId.of("Australia/Sydney"))
        val local = java.time.LocalDateTime.of(2026, 10, 3, 1, 30).toEpochSecond(java.time.ZoneOffset.UTC)
        assertEquals(java.time.LocalDateTime.of(2026, 10, 2, 15, 30).toEpochSecond(java.time.ZoneOffset.UTC), clock.toUtc(local))
    }

    @Test fun sensorAckIsNotASample() {
        assertTrue(Decoder.decode(pkt("5001"), RingClock(java.time.ZoneOffset.UTC)) is RingEvent.Unknown)
    }

    @Test fun spotResult() {
        val ev = Decoder.decode(pkt("244d0000633205"), RingClock(java.time.ZoneOffset.UTC)) as RingEvent.SpotResult
        assertEquals(77, ev.heartRate); assertEquals(99, ev.spo2); assertEquals(50, ev.fatigue)
    }

    @Test fun dangerGuard() {
        assertTrue(Commands.isDangerous(pkt("0e02")))
        assertTrue(Commands.isDangerous(pkt("5401")))
        assertFalse(Commands.isDangerous(Commands.vibrate(2)))
    }

    @Test fun pagerWaitsForEachDayToFinish() {
        val pager = HistoryPager(settleMs = 2000, stallMs = 6000)
        val first = pager.start(listOf(0, 1), now = 0)!!
        assertEquals("1000", hex(first).substring(0, 4))
        // a second start while running is refused
        assertNull(pager.start(listOf(3), 10))
        // stream of step and sleep blocks keeps the leg open
        assertNull(pager.onFrame(pkt("10"), 100))
        assertNull(pager.onFrame(pkt("11"), 1500))
        assertNull(pager.tick(3000)) // only 1.5 s since last frame
        val hr = pager.tick(3600)!!
        assertEquals("1600", hex(hr).substring(0, 4))
        assertNull(pager.onFrame(pkt("16a0"), 3700))
        val next = pager.onFrame(pkt("16ff"), 3800)!!
        assertEquals("1001", hex(next).substring(0, 4))
        // day 1 never answers: stall moves on to its HR leg, then finishes
        assertEquals("1601", hex(pager.tick(3800 + 6000)!!).substring(0, 4))
        assertNull(pager.tick(3800 + 12000))
        assertFalse(pager.running)
        assertEquals(2, pager.reports.size)
        assertTrue(pager.reports[0].completed)
        assertFalse(pager.reports[1].completed)
        assertEquals(1, pager.reports[0].stepBlocks); assertEquals(1, pager.reports[0].sleepBlocks)
    }

    /** The ring ignores most `10 d` requests (17% answered on 21 Nov 2026): a silent day is asked again. */
    @Test fun pagerAsksASilentDayAgain() {
        val pager = HistoryPager(settleMs = 2000, stepStallMs = 2500, hrSettleMs = 3500, stallMs = 6000)
        assertEquals("1000", hex(pager.startPlan(listOf(HistoryPager.DayPlan(0, stepTries = 3), HistoryPager.DayPlan(2, hr = false, stepTries = 2)), 0)!!).substring(0, 4))
        assertNull(pager.tick(2000))
        assertEquals("ignored: ask again", "1000", hex(pager.tick(2500)!!).substring(0, 4))
        assertNull(pager.onFrame(pkt("11"), 3000)) // answered on the second try
        assertNull(pager.tick(4900))
        assertEquals("1600", hex(pager.tick(5000)!!).substring(0, 4))
        // a pause shorter than the HR settle keeps the slow stream open
        assertNull(pager.onFrame(pkt("16a0"), 5500))
        assertNull(pager.tick(8900))
        assertNull(pager.onFrame(pkt("16a0"), 8900))
        assertEquals("next day, steps only", "1002", hex(pager.tick(12400)!!).substring(0, 4))
        assertEquals("1002", hex(pager.tick(14900)!!).substring(0, 4))
        assertNull("two tries, no HR leg: done", pager.tick(17400))
        assertFalse(pager.running)
        val (d0, d2) = pager.reports
        assertEquals(2, d0.stepAsks); assertTrue(d0.completed)
        assertEquals(2, d2.stepAsks); assertFalse(d2.completed); assertFalse(d2.plannedHr)
    }

    /** V124 raw pulse packets: two frames of two signed channels; a countdown of 1 means the second frame is stale. */
    @Test fun decodesRawPulseFrames() {
        val c = RingClock(java.time.ZoneOffset.UTC)
        val two = Decoder.decode(pkt("a1040000" + "10270000" + "f0d8ffff" + "11270000" + "efd8ffff"), c) as RingEvent.PulseFrames
        assertEquals(4, two.left); assertEquals(listOf(10000 to -10000, 10001 to -10001), two.frames)
        val last = Decoder.decode(pkt("a1010000" + "01000000" + "02000000" + "ffffffff" + "ffffffff"), c) as RingEvent.PulseFrames
        assertEquals(listOf(1 to 2), last.frames)
        assertTrue(Decoder.decode(pkt("a1000000"), c) is RingEvent.Unknown)
        assertEquals("5003", hex(Commands.sensorStream(accelerometer = true, pulse = true)).substring(0, 4))
        assertEquals("5002", hex(Commands.sensorStream(accelerometer = false, pulse = true)).substring(0, 4))
    }

    /** Panko firmware 1.209: b6 answers as the firmware writes them (image/src/pk_app.c), b5 its state. */
    @Test fun decodesRestBlocks() {
        val c = RingClock(java.time.ZoneId.of("Australia/Sydney"))
        // state 1, seq 0x2a, minute 29_927_000 (UTC), rmssd 56, 59 bpm, 16.5 breaths, 2 % irregular, figure 95, flags 3, next 0x30
        val minute = 29_927_000L
        val p = ByteArray(20); p[0] = 0xb6.toByte(); p[1] = 1; Bytes.putU32(p, 2, 0x2a); Bytes.putU32(p, 6, minute)
        p[10] = 56; p[11] = 59; p[12] = 66; p[13] = 2; p[14] = 95; p[15] = 3; Bytes.putU32(p, 16, 0x30)
        val b = Decoder.decode(p, c) as RingEvent.RestBlock
        assertEquals(1, b.status); assertEquals(0x2aL, b.seq); assertEquals(0x30L, b.next); assertEquals(minute * 60, b.endUtc)
        assertEquals(56, b.rmssd); assertEquals(59, b.bpm); assertEquals(66, b.breathsX4); assertEquals(2, b.oddPct)
        assertEquals("figure 95 reads 96 %", 96, b.oxygen); assertTrue(b.steady); assertTrue(!b.moved)
        // the oxygen flag clear: no value whatever the byte says; cut short: flag 4
        p[15] = 5
        val cut = Decoder.decode(p, c) as RingEvent.RestBlock
        assertEquals(0, cut.oxygen); assertTrue(cut.steady); assertTrue(cut.moved)
        // the figure to a percentage: stock's table
        assertEquals(0, Oxygen.percent(69)); assertEquals(79, Oxygen.percent(70)); assertEquals(92, Oxygen.percent(90))
        assertEquals(99, Oxygen.percent(99)); assertEquals(99, Oxygen.percent(140))
        assertEquals("b62a000000", hex(Commands.restBlock(0x2a)).substring(0, 10))
        assertEquals("b6ffffffff", hex(Commands.restBlock(0xffffffffL)).substring(0, 10))
        val s = ByteArray(20); s[0] = 0xb5.toByte(); s[1] = 7; s[2] = 12; s[5] = 1; Bytes.putU32(s, 6, 3); Bytes.putU32(s, 10, 9)
        Bytes.putU32(s, 14, minute); s[18] = 2
        assertEquals(RingEvent.RestState(7, 12, true, 3, 9, minute * 60, 2), Decoder.decode(s, c))
        assertTrue(Decoder.decode(byteArrayOf(0xb6.toByte(), 1), c) is RingEvent.Unknown)
    }

    @Test fun lightWearPackets() {
        val c = RingClock(java.time.ZoneOffset.UTC)
        // stock and older Panko firmware: a plain 27 / 28, worn as far as anyone knows
        assertEquals(RingEvent.HeartRateDone(0), Decoder.decode(pkt("27"), c))
        assertFalse((Decoder.decode(pkt("27"), c) as RingEvent.HeartRateDone).notWorn)
        assertEquals(RingEvent.HeartRateDone(0), Decoder.decode(byteArrayOf(0x27), c))
        // 1.215: 27 01 too little light back, 27 02 room light, 28 03 blood oxygen found no finger
        assertTrue((Decoder.decode(pkt("2701"), c) as RingEvent.HeartRateDone).notWorn)
        assertTrue((Decoder.decode(pkt("2702"), c) as RingEvent.HeartRateDone).notWorn)
        assertTrue((Decoder.decode(pkt("2803"), c) as RingEvent.Spo2Done).notWorn)
        assertFalse((Decoder.decode(pkt("2809"), c) as RingEvent.Spo2Done).notWorn)
        assertTrue((Decoder.decode(pkt("2704"), c) as RingEvent.HeartRateDone).notWorn)
        // bc 00: on, off the finger, last 04, current 04, 3 ended, probe ir 1200 / green 0 / dark 260100
        val b = ByteArray(20); b[0] = 0xbc.toByte(); b[2] = 1; b[3] = 1; b[4] = 4; b[5] = 4; b[6] = 3
        Bytes.putU32(b, 8, 1200); Bytes.putU32(b, 16, 260100)
        assertEquals(RingEvent.LightWear(true, true, 4, 4, 3, 1200, 0, 260100), Decoder.decode(b, c))
        // bc 01: the thresholds
        val l = ByteArray(20); l[0] = 0xbc.toByte(); l[1] = 1; l[2] = 1
        Bytes.putU32(l, 3, 25000); Bytes.putU32(l, 7, 268000); Bytes.putU32(l, 11, 22000)
        assertEquals(RingEvent.LightWearLimits(true, 25000, 268000, 22000), Decoder.decode(l, c))
        assertTrue(Decoder.decode(pkt("bc").copyOf(10), c) is RingEvent.Unknown)
        // bc 03 / 04: a live reading on hold (no infrared back), then resumed
        assertEquals(RingEvent.ReadingOnHold(4), Decoder.decode(pkt("bc0304"), c))
        assertEquals(RingEvent.ReadingResumed, Decoder.decode(pkt("bc04"), c))
        assertEquals("bc", hex(Commands.lightWearState()).substring(0, 2))
        assertEquals("bc02", hex(Commands.lightWearLimits()).substring(0, 4))
        assertEquals("bc0101" + "50460000" + "e0160400" + "10270000", hex(Commands.lightWearConfig(true, 18000, 268000, 10000)).substring(0, 30))
        assertEquals("bc0100" + "00000000" + "00000000" + "00000000", hex(Commands.lightWearConfig(false)).substring(0, 30))
    }

    @Test fun ringSpellsPackets() {
        val c = RingClock(java.time.ZoneOffset.UTC)
        // 06 03: a flick −x, 2.2 g, palm up, 40 ms, move 7; a plain 06 stays a ring action
        assertEquals(RingEvent.Primitive(1, 1, 35, 5, 40, 7), Decoder.decode(pkt("0603010123050a07"), c))
        assertEquals(2.1875, (Decoder.decode(pkt("0603010123050a07"), c) as RingEvent.Primitive).strengthG, 1e-9)
        assertEquals(RingEvent.RingAction(2), Decoder.decode(pkt("0602"), c))
        assertEquals(RingEvent.RingAction(3), Decoder.decode(byteArrayOf(6, 3, 1), c))
        // BA state
        val st = Decoder.decode(pkt("ba0364b004f4011005000200010003000400090c"), c) as RingEvent.SpellState
        assertEquals(RingEvent.SpellState(3, 100, 1200, 500, 16, 5, 2, 1, 3, 4, 9, 12), st)
        assertTrue(st.armed)
        assertTrue(Decoder.decode(byteArrayOf(0xba.toByte(), 1), c) is RingEvent.Unknown)
        // BB: a burst's start, then readings in 1/16 g (signed)
        assertEquals(RingEvent.MotionBurstStart(4, 100, 80, 1, 2, 35, 4, 40, 1), Decoder.decode(pkt("bb04ff64500102230" + "40a0110"), c))
        val b = Decoder.decode(pkt("bb040a02" + "10f000" + "0000f0"), c) as RingEvent.MotionBurst
        assertEquals(4, b.id); assertEquals(10, b.first); assertEquals(2, b.samples.size)
        assertEquals(Vec3(1.0, -1.0, 0.0), b.samples[0]); assertEquals(Vec3(0.0, 0.0, -1.0), b.samples[1])
        // a count past the packet is cut to what fits
        assertEquals(5, (Decoder.decode(pkt("bb0100ff"), c) as RingEvent.MotionBurst).samples.size)
        // commands
        assertEquals("ba0101", hex(Commands.spellArm(true)).substring(0, 6))
        assertEquals("ba0100", hex(Commands.spellArm(false)).substring(0, 6))
        assertEquals("ba0302", hex(Commands.motionRecorder(9)).substring(0, 6))
        assertEquals("a0320f", hex(Commands.greenFlash()).substring(0, 6))
        // thresholds: the defaults as the firmware's pk_flick_defaults
        assertEquals("ba02b004f401dc05" + "1e9610193c3c030a193c1e1e", hex(Commands.flickThresholds(FlickDetector.Config())))
    }
}
