package panko.core

/**
 * Builders for every command Panko sends to the ring. Each returns a 20-byte packet for
 * characteristic 0x33f3 (byte 0 = command, little-endian fields, zero padded).
 *
 * Sources: an HCI capture of JRing 2.0.2 (28 Sep 2026), live tests from the laptop,
 * the JRing decompile (2 Oct 2026) and PulseLoop's vendor-SDK notes for the same 56ff family.
 */
object Commands {
    const val PACKET = 20

    private fun pkt(vararg head: Int): ByteArray {
        val b = ByteArray(PACKET)
        head.forEachIndexed { i, v -> b[i] = v.toByte() }
        return b
    }

    /**
     * 0x01 time sync. The ring's clock runs on LOCAL wall-clock seconds: the vendor SDK sends
     * utc + offset and subtracts the same offset from every timestamp it reads back.
     * [RingClock] keeps the two halves together.
     */
    fun timeSync(utcSeconds: Long, offsetSeconds: Int): ByteArray {
        val b = pkt(0x01)
        Bytes.putU32(b, 1, utcSeconds + offsetSeconds)
        b[5] = (offsetSeconds / 3600).toByte()
        return b
    }

    /** 0x02 user profile: age (low 7 bits, | 0x80 if male), height cm, weight kg, unit 0 = metric. */
    fun userProfile(age: Int, male: Boolean, heightCm: Int, weightKg: Int): ByteArray {
        val b = pkt(0x02)
        b[1] = (age.coerceIn(1, 127) or (if (male) 0x80 else 0)).toByte()
        b[2] = heightCm.coerceIn(50, 250).toByte()
        b[3] = weightKg.coerceIn(20, 250).toByte()
        b[4] = 0
        return b
    }

    /** 0x04 vibrate ("find ring") for n seconds. Part of the protocol, but the test ring has no motor: Panko never sends it. */
    fun vibrate(seconds: Int): ByteArray = pkt(0x04, seconds.coerceIn(1, 30))

    /** 0x07 gesture ("selfie") mode: while on, a clench is reported instantly as notify 06 02. */
    fun gestureMode(on: Boolean): ByteArray = pkt(0x07, if (on) 1 else 0)

    /** 0x0b battery request (reply 0x0b: percent @1, charging @2). */
    fun batteryRequest(): ByteArray = pkt(0x0b)

    /** 0x0c device info request (reply 0x0c: version, MAC, CID, DID). */
    fun deviceInfo(): ByteArray = pkt(0x0c)

    /** 0x10 history for one day. Byte 1 is a day OFFSET (0 = today), not a count. Reply: 0x10 step blocks and 0x11 sleep blocks. */
    fun history(dayOffset: Int): ByteArray = pkt(0x10, dayOffset.coerceIn(0, 6))

    /** 0x14 b4: start a live heart-rate measurement (results in 0x14 notifications, 0x27 when done). */
    fun heartRateStart(): ByteArray = pkt(0x14, 0xb4)

    /** 0x15: stop a live heart-rate measurement. */
    fun heartRateStop(): ByteArray = pkt(0x15)

    /** 0x16 stored heart-rate minutes for one day (offset). Reply ends with 16 ff. */
    fun heartRateHistory(dayOffset: Int): ByteArray = pkt(0x16, dayOffset.coerceIn(0, 6))

    /**
     * 0x19 automatic heart-rate schedule. Byte 7 is a constant 1 (the SDK hard-codes it).
     * JRing sends 19 00 00 17 3b 01 1e 01 = 00:00–23:59, on, every 30 minutes.
     */
    fun autoHeartRate(startH: Int, startM: Int, endH: Int, endM: Int, enabled: Boolean, intervalMin: Int): ByteArray =
        pkt(0x19, startH.coerceIn(0, 23), startM.coerceIn(0, 59), endH.coerceIn(0, 23), endM.coerceIn(0, 59),
            if (enabled) 1 else 0, intervalMin.coerceIn(1, 255), 1)

    /** 0x1a daily step goal (u32). */
    fun stepGoal(steps: Int): ByteArray {
        val b = pkt(0x1a)
        Bytes.putU32(b, 1, steps.coerceAtLeast(0).toLong())
        return b
    }

    /**
     * 0x1b device settings. Only the layout JRing actually sent is reproduced, with byte 11
     * (short-video / HID swipe control) switchable:
     * 1b 01 01 00 00 00 16 00 08 00 00 [11] 00 50 → quiet time 22:00–08:00, light degree 80.
     */
    fun deviceSettings(shortVideo: Boolean): ByteArray {
        val b = Bytes.parseHex("1b0101000000160008000000005000000000000000")
        val out = b.copyOf(PACKET)
        out[11] = if (shortVideo) 1 else 0
        return out
    }

    /** 0x20 feature bitmap request (reply 0x20 with 12 bytes). */
    fun features(): ByteArray = pkt(0x20)

    /** 0x23 02: spot SpO2 measurement (results in 0x24, 0x28 when done). 0x23 01 would run blood pressure. */
    fun spo2Start(): ByteArray = pkt(0x23, 0x02)

    fun spo2Stop(): ByteArray = pkt(0x23, 0x00)

    /** 0x3a keep-alive ping; the ring drops an idle link after about 20 s. */
    fun keepAlive(): ByteArray = pkt(0x3a)

    /** 0x4b replies to the ring's own bind handshake (ring INIT → APP_START, ring ACK → SUCCESS). */
    fun bindAppStart(): ByteArray = pkt(0x4b, 1, 0, 1)
    fun bindSuccess(): ByteArray = pkt(0x4b, 4, 0, 1)

    /** 0x50 factory test mode: the ring streams 50 00 packets with raw accelerometer data. */
    fun sensorStream(on: Boolean): ByteArray = pkt(0x50, if (on) 1 else 0)
    /**
     * Firmware V124+: the 0x50 flag is two bits. Bit 0 = accelerometer stream, bit 1 = raw pulse frames (`A1` packets)
     * whenever a heart-rate measurement runs. A disconnect clears both.
     */
    fun sensorStream(accelerometer: Boolean, pulse: Boolean): ByteArray = pkt(0x50, (if (accelerometer) 1 else 0) or (if (pulse) 2 else 0))

    /**
     * The extra packets JRing 2.0.2 sends on every connect (28 Sep capture), reproduced byte for byte:
     * 48 app id "b815d02c-3895-445d", 1d hour format, 08 sedentary (all zero), 31 ×2 (unknown).
     * Sent so the ring sees the same session start as with JRing (step history may depend on it).
     */
    fun jringHandshake(): List<ByteArray> = listOf(
        "4862383135643032632d333839352d3434356400",
        "1d00000000000000000000000000000000000000",
        "0800000000000000000000000000000000000000",
        "3100000000000000000101000000000000000000",
        "3100000000000000000202000000000000000000",
    ).map { Bytes.parseHex(it) }

    /** 0x52 app state: 1 = foreground, 2 = background. */
    fun appState(foreground: Boolean): ByteArray = pkt(0x52, 0, 0, 0, 0, if (foreground) 1 else 2)

    /**
     * 0xa0 stream rate on the patched firmware: 0 = stock (~1 Hz), 1 = 20 Hz (V116+), 2 = 50 Hz (V117+).
     * Stock firmware ignores it.
     */
    fun streamRate(mode: Int): ByteArray = pkt(0xa0, mode.coerceIn(0, 2))

    /** A0 10 (firmware V120+): read the chip temperature; answered by A0 11. */
    fun chipTemperature(): ByteArray = pkt(0xa0, 0x10)

    /** A0 31 / A0 30 (firmware V123+): the ring's charger light on or off, with no measurement behind it. */
    fun light(on: Boolean): ByteArray = pkt(0xa0, if (on) 0x31 else 0x30)

    /** A0 32 (Panko firmware 1.214): the green light for [ms] (10 ms steps, 1 s at most; the ring rounds to its 100 ms tick). */
    fun greenFlash(ms: Int = 150): ByteArray = pkt(0xa0, 0x32, (ms / 10).coerceIn(1, 100))

    /** The first Panko firmware with ring spells: BA arming, 06 03 moves, BB bursts, A0 32 (caps bit 0x20 in B0). */
    const val RING_SPELLS_FROM = 214

    /**
     * BA 01 (Panko firmware 1.214): arm ([on]) or disarm the ring's own flick detector. Armed, the ring reads 100 times
     * a second and reports moves as 06 03 (while 07 01 is on). It disarms itself on disconnect, on the charger and
     * 10 minutes after the last BA command, so re-send this every few minutes while listening. Answered by BA state.
     */
    fun spellArm(on: Boolean): ByteArray = pkt(0xba, 1, if (on) 1 else 0)

    /** BA (Panko firmware 1.214): the spell state only. */
    fun spellState(): ByteArray = pkt(0xba)

    /**
     * BA 02 (Panko firmware 1.214): the ring detector's thresholds, from [c] (the ring clips each to a sane range).
     * Layout: a_min mg u16, j_min mg/10 ms u16, snap mg u16, min lobe ms, max lobe ms, dominance x10, cooldown /10 ms,
     * quiet ms, snap ratio %, shake lobes, settle /10 ms, snap window /10 ms, shake window /10 ms, quiet /10 mg,
     * freeze /10 mg. The time constant of gravity stays the ring's (400 ms, as [FlickDetector.Config.gravityTauMs]).
     */
    fun flickThresholds(c: FlickDetector.Config): ByteArray {
        fun mg(g: Double) = Math.round(g * 1000).toInt().coerceIn(0, 0xffff)
        fun u8(v: Double) = Math.round(v).toInt().coerceIn(0, 255)
        val b = pkt(0xba, 2)
        fun put16(i: Int, v: Int) { b[i] = (v and 0xff).toByte(); b[i + 1] = (v shr 8 and 0xff).toByte() }
        put16(2, mg(c.aMin)); put16(4, mg(c.jMin)); put16(6, mg(c.snapG))
        b[8] = u8(c.minLobeMs.toDouble()).toByte(); b[9] = u8(c.maxLobeMs.toDouble()).toByte()
        b[10] = u8(c.dom * 10).toByte(); b[11] = u8(c.cooldownMs / 10.0).toByte(); b[12] = u8(c.quietMs.toDouble()).toByte()
        b[13] = u8(c.snapRatio * 100).toByte(); b[14] = u8(c.shakeLobes.toDouble()).toByte(); b[15] = u8(c.settleMs / 10.0).toByte()
        b[16] = u8(c.snapWindowMs / 10.0).toByte(); b[17] = u8(c.shakeWindowMs / 10.0).toByte()
        b[18] = u8(c.quietG * 100).toByte(); b[19] = u8(c.freezeG * 100).toByte()
        return b
    }

    /** BA 03 (Panko firmware 1.214): the ring's motion recorder off, on (a BB burst after every move it decides), or one burst now. */
    fun motionRecorder(mode: Int): ByteArray = pkt(0xba, 3, mode.coerceIn(0, 2))

    /** BC (Panko firmware 1.215+): the light-based wear check's state and the last reading's probe. */
    fun lightWearState(): ByteArray = pkt(0xbc)

    /** BC 02 (Panko firmware 1.215+): the wear check's thresholds. */
    fun lightWearLimits(): ByteArray = pkt(0xbc, 2)

    /**
     * BC 01 (Panko firmware 1.215+): turn the light-based wear check on or off and set its thresholds (0 = the
     * ring's built-in default). Back to on with the defaults when the ring restarts.
     */
    fun lightWearConfig(enabled: Boolean, greenMin: Long = 0, darkMax: Long = 0, irMin: Long = 0): ByteArray {
        val b = pkt(0xbc, 1, if (enabled) 1 else 0)
        Bytes.putU32(b, 3, greenMin); Bytes.putU32(b, 7, darkMax); Bytes.putU32(b, 11, irMin)
        return b
    }

    /** B5 (Panko firmware 1.209+): ask what the rest windows are doing and which rest blocks the ring holds. */
    fun restState(): ByteArray = pkt(0xb5)

    /** B6 (Panko firmware 1.209+): ask for rest block [seq], or the oldest the ring still holds after it. */
    fun restBlock(seq: Long): ByteArray =
        pkt(0xb6, (seq and 0xff).toInt(), (seq shr 8 and 0xff).toInt(), (seq shr 16 and 0xff).toInt(), (seq shr 24 and 0xff).toInt())

    /**
     * Commands that can wipe or re-mode the ring, or touch unknown binding / Wi-Fi state.
     * The raw console refuses them unless the user explicitly unlocks danger mode.
     */
    fun isDangerous(packet: ByteArray): Boolean {
        if (packet.isEmpty()) return false
        return when (packet[0].toInt() and 0xFF) {
            0x0e, 0x53, 0x54, 0x4b -> true
            else -> false
        }
    }

    /** Pads or truncates a raw console packet to 20 bytes. */
    fun normalise(raw: ByteArray): ByteArray = raw.copyOf(PACKET)
}
