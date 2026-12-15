package panko.core

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * The ring stamps history with LOCAL wall-clock seconds (time sync sends utc + offset). Reading
 * them back as local wall time in [zone] gives the right instant even for records written before
 * a daylight-saving change, which a single fixed offset would shift by an hour.
 */
class RingClock(val zone: ZoneId, private val ringSetUtc: Long = 0) {
    /**
     * The hour repeated when clocks go back is ambiguous in local time. If the ring's clock was last set before
     * that change, the ring never saw the second pass, so the time means the first one. If it was set after, the
     * ring may hold both: they decode to the second pass, and since the ring sends history oldest first, its newer
     * copy is stored last and wins (the first pass was stored before the re-sync, under its own minutes).
     */
    fun toUtc(ringSeconds: Long): Long {
        val local = LocalDateTime.ofEpochSecond(ringSeconds, 0, ZoneOffset.UTC)
        val zoned = local.atZone(zone)
        val overlap = zone.rules.getTransition(local)?.takeIf { it.isOverlap }
        return (if (overlap != null && ringSetUtc >= overlap.instant.epochSecond) zoned.withLaterOffsetAtOverlap() else zoned).toEpochSecond()
    }
}

/** Everything the ring can tell us, decoded from one 20-byte notification on 0x33f4. */
sealed class RingEvent {
    data class TimeSyncAck(val utc: Long) : RingEvent()
    /** 0x03 / 0x13: today's running totals (steps, metres, kcal). */
    data class Activity(val utc: Long, val steps: Int, val distanceM: Int, val kcal: Int, val summary: Boolean) : RingEvent()
    /** 0x06: a press/clench or other action initiated on the ring. 2 = clench (shutter). */
    data class RingAction(val code: Int) : RingEvent()
    data class Battery(val percent: Int, val charging: Boolean) : RingEvent()
    data class DeviceInfo(val version: Int, val mac: String, val cid: Int, val did: Int) : RingEvent() {
        val firmware: String get() = "%04X%04XV%d".format(cid, did, version)
    }
    /** 0x10: steps per minute for 15 minutes from [startUtc]. */
    data class StepBlock(val startUtc: Long, val steps: IntArray) : RingEvent()
    /** 0x11: ring-scored sleep code per minute for 15 minutes (0 awake, 1–79 light, ≥ 80 deep). */
    data class SleepBlock(val startUtc: Long, val codes: IntArray) : RingEvent()
    /** 0x14: one live heart-rate sample. bpm 0 or ts 0 = no reading yet. */
    data class LiveHeartRate(val utc: Long, val bpm: Int) : RingEvent()
    /**
     * Raw optical samples from the heart-rate sensor (firmware V124+): [frames] in order, each (channel 0, channel 1),
     * the sensor's 21-bit values sign-extended. [left] = frames still to come in this batch, counting these.
     */
    data class PulseFrames(val left: Int, val frames: List<Pair<Int, Int>>) : RingEvent()
    /**
     * 0x16 a0: two stored minutes, six samples each. [grade] and [movement] are the packet's bytes 6 and 7: zero from
     * stock firmware; from Panko firmware 1.210 grade bit 1 says the reading was taken on a moving hand and movement
     * is the minute's movement count (see [HeartFilter.quality]).
     */
    data class HeartRateMinutes(val startUtc: Long, val first: IntArray, val second: IntArray, val grade: Int = 0, val movement: Int = 0) : RingEvent() {
        /**
         * On the test ring each packet is ONE scheduled measurement (packets are 10 min apart and all 12
         * samples are identical), so equal halves become one reading. Different halves are kept as two minutes,
         * which is how the vendor SDK reads them.
         */
        fun minuteAverages(): List<Pair<Long, Int>> {
            val a = avg(first); val b = avg(second)
            if (a > 0 && b > 0 && kotlin.math.abs(a - b) <= 2) return listOf(startUtc to Math.round((a + b) / 2.0).toInt())
            return listOf(startUtc to a, startUtc + 60 to b).filter { it.second > 0 }
        }
        private fun avg(a: IntArray): Int {
            val v = a.filter { it in 30..220 }
            return if (v.isEmpty()) 0 else Math.round(v.average()).toInt()
        }
    }
    data class HeartRateHistoryHeader(val count: Int) : RingEvent()
    object HeartRateHistoryEnd : RingEvent()
    /** 0x20: feature bitmap (bits LSB-first per byte). */
    data class Features(val bits: ByteArray) : RingEvent() {
        fun has(bit: Int): Boolean = bit / 8 < bits.size && (bits[bit / 8].toInt() shr (bit % 8)) and 1 == 1
    }
    /** 0x24: spot measurement result. Values of 0 = not measured. */
    data class SpotResult(val heartRate: Int, val systolic: Int, val diastolic: Int, val spo2: Int,
                          val fatigue: Int, val stress: Int) : RingEvent()
    /**
     * 0x27 / 0x28: the reading ended. Byte 1 (Panko firmware 1.215+, 0 before and on stock) says why it ended early:
     * 1 = too little green came back, 2 = room light reached the sensor, 3 = blood oxygen found no finger, 4 = too
     * little infrared came back. Any of these means the ring isn't on a finger, and it switched its light off.
     */
    data class HeartRateDone(val offReason: Int = 0) : RingEvent() { val notWorn: Boolean get() = offReason in 1..4 }
    data class Spo2Done(val offReason: Int = 0) : RingEvent() { val notWorn: Boolean get() = offReason in 1..4 }
    /**
     * BC 00 (Panko firmware 1.215+): the light-based wear check. [enabled] it runs; [offFinger] the ring counts as off
     * until it moves (cold chip or no finger seen); [holdReason] a live reading is on hold waiting for the finger,
     * and why (0 = not on hold), [currentReason] why the sensor last stopped itself (as [HeartRateDone.offReason]);
     * [readingsEnded] since the ring
     * started. The last heart-rate reading's probe: [irReflect] least infrared back, [greenReflect] least green back
     * (0 if it never got that far), [dark] most light with the LEDs off.
     */
    data class LightWear(val enabled: Boolean, val offFinger: Boolean, val holdReason: Int, val currentReason: Int,
                         val readingsEnded: Int, val irReflect: Long, val greenReflect: Long, val dark: Long) : RingEvent()
    /**
     * BC 03 / BC 04 (Panko firmware 1.215+, unasked): a live reading is on hold because no finger is there (its light
     * is off; [reason] as [HeartRateDone.offReason]), or the finger is back and it carries on afresh.
     */
    data class ReadingOnHold(val reason: Int) : RingEvent()
    object ReadingResumed : RingEvent()
    /** BC 01 (Panko firmware 1.215+): the wear check's thresholds in use. */
    data class LightWearLimits(val enabled: Boolean, val greenMin: Long, val darkMax: Long, val irMin: Long) : RingEvent()
    data class Bind(val action: Int, val state: Int) : RingEvent()
    /** 0x50 00: factory-mode sensor frame. Accelerometer in g (≈1024 LSB/g). [charging] is bit 1 of the status byte
     *  (byte 2, set from the charge-status pin P0_7). [ppg] is bytes 3–4: the stock firmware's optical test channel,
     *  always 0 on V119, which no longer runs that test mode during the stream. */
    data class Sensor(val ax: Float, val ay: Float, val az: Float, val ppg: Int, val battery: Int, val stepsLow: Int,
                      val charging: Boolean = false) : RingEvent()
    data class FirmwareBuild(val build: Int) : RingEvent()
    /**
     * A0 11 (firmware V120+): the chip's own temperature, 128 samples averaged by the ADC, and the chip's 25 °C
     * calibration word. It's the die, not the skin: it reads a few degrees warm and follows the hand with a lag, so
     * Panko shows it as a change from your usual, not as a body temperature.
     */
    data class ChipTemperature(val cal: Int, val raw: Long) : RingEvent() {
        val celsius: Double get() = 25.0 + (raw - cal) / 147.2
    }
    /**
     * B5 (Panko firmware 1.209+): what the ring's rest windows are doing. [config] bits: 1 windows run, 2 the oxygen
     * check runs after them, 4 they replace the timed heart-rate readings while the hand is still. [first]..[next] are
     * the sequence numbers of the rest blocks the ring holds (next = the one it will write).
     */
    data class RestState(val config: Int, val stillMinutes: Int, val logOk: Boolean, val first: Long, val next: Long,
                         /** When the last window started (0 = none since the ring restarted), and windows in a row without a steady pulse. */
                         val lastWindowUtc: Long = 0, val fails: Int = 0) : RingEvent()
    /**
     * B6 (Panko firmware 1.209+): one rest block, the result of a two-minute window taken while the hand was still.
     * [status] 1 = a block, 0 = nothing from [seq] on, 2 = that slot was lost to a power cut (ask for the next).
     * [endUtc] is the minute the window ended, in true UTC (the ring logs UTC, not local time). [steady] says the
     * pulse held through the window, so [rmssd] (ms, 255 = 255 or more), [bpm], [breathsX4] (0 = no clear rhythm) and
     * [oddPct] are real. [oxygen] is the blood-oxygen percentage when the check ran and gave a value, else 0.
     */
    data class RestBlock(val status: Int, val seq: Long, val next: Long, val endUtc: Long, val rmssd: Int, val bpm: Int,
                         val breathsX4: Int, val oddPct: Int, val oxygen: Int, val steady: Boolean, val moved: Boolean) : RingEvent()
    /**
     * 06 03 (Panko firmware 1.214, ring spells): a move the ring's own detector found (firmware core/pk_flick.c, the twin
     * of [FlickDetector]) while spells are armed (`ba 01 01`) and knock reports are on. [prim] 1 flick, 2 snap, 3 shake;
     * [dir] and [pose] 0..5 = +x −x +y −y +z −z ([pose] is gravity 150 ms before the move); [strength] is the first
     * lobe's peak in 1/16 g, [durMs] its length; [seq] counts the moves sent (wraps at 256).
     */
    data class Primitive(val prim: Int, val dir: Int, val strength: Int, val pose: Int, val durMs: Int, val seq: Int) : RingEvent() {
        val strengthG: Double get() = strength / 16.0
    }
    /**
     * BA (Panko firmware 1.214): the ring's spell state. [flags] bit 0 armed, 1 reading 100 a second, 2 recorder on,
     * 3 knock reports on, 4 a burst being sent. [events]/[rejects] since armed, [knocksClaimed] knocks dropped as a move's
     * jolt, [overruns] accelerometer FIFO overruns, [walkDrops] moves not sent while steps were counted.
     */
    data class SpellState(val flags: Int, val hz: Int, val aMinMg: Int, val jMinMg: Int, val domX10: Int, val events: Int,
                          val rejects: Int, val knocksClaimed: Int, val overruns: Int, val walkDrops: Int, val seq: Int,
                          val burst: Int) : RingEvent() {
        val armed: Boolean get() = flags and 1 != 0
    }
    /**
     * BB ff (Panko firmware 1.214): a recorder burst begins. [count] readings at [hz] follow in [MotionBurst] packets;
     * [prim] is what the detector made of the group that set it off (1–3 a move, 4 a knock's jolt, 5 turned down,
     * 0 asked for with `ba 03 02`), with that move's [dir], [strength] (1/16 g), [pose], [durMs] and [lobes].
     */
    data class MotionBurstStart(val id: Int, val hz: Int, val count: Int, val prim: Int, val dir: Int, val strength: Int,
                                val pose: Int, val durMs: Int, val lobes: Int) : RingEvent()
    /** BB (Panko firmware 1.214): readings [first].. of burst [id], in g (the ring sends 1/16 g). */
    data class MotionBurst(val id: Int, val first: Int, val samples: List<Vec3>) : RingEvent()
    /** Anything else; kept raw so nothing the ring says is ever lost. */
    data class Unknown(val cmd: Int) : RingEvent()
}

object Decoder {
    const val ACCEL_LSB_PER_G = 1024f

    fun decode(p: ByteArray, clock: RingClock): RingEvent {
        if (p.isEmpty()) return RingEvent.Unknown(-1)
        val cmd = Bytes.u8(p, 0)
        return try {
            when (cmd) {
                0x01 -> RingEvent.TimeSyncAck(clock.toUtc(Bytes.u32(p, 1)))
                0x03, 0x13 -> RingEvent.Activity(clock.toUtc(Bytes.u32(p, 1)), Bytes.u32(p, 5).toInt(),
                    Bytes.u32(p, 9).toInt(), Bytes.u32(p, 13).toInt(), cmd == 0x13)
                0x06 -> if (Bytes.u8(p, 1) == 3 && p.size >= 8) RingEvent.Primitive(Bytes.u8(p, 2), Bytes.u8(p, 3),
                    Bytes.u8(p, 4), Bytes.u8(p, 5), Bytes.u8(p, 6) * 4, Bytes.u8(p, 7)) else RingEvent.RingAction(Bytes.u8(p, 1))
                0x0b -> RingEvent.Battery(Bytes.u8(p, 1), Bytes.u8(p, 2) == 1)
                0x0c -> RingEvent.DeviceInfo(Bytes.u16(p, 1),
                    (3..8).joinToString(":") { "%02X".format(Bytes.u8(p, it)) },
                    Bytes.u16(p, 9), Bytes.u16(p, 11))
                0x10 -> RingEvent.StepBlock(clock.toUtc(Bytes.u32(p, 1)), IntArray(15) { Bytes.u8(p, 5 + it) })
                0x11 -> RingEvent.SleepBlock(clock.toUtc(Bytes.u32(p, 1)), IntArray(15) { Bytes.u8(p, 5 + it) })
                0x14 -> {
                    val ts = Bytes.u32(p, 1)
                    // time 0: the ring's clock isn't set (Panko firmware 1.215 still sends the bpm then; stock sends 0)
                    RingEvent.LiveHeartRate(if (ts == 0L) 0 else clock.toUtc(ts), Bytes.u8(p, 5))
                }
                0x16 -> when (Bytes.u8(p, 1)) {
                    0xa0 -> RingEvent.HeartRateMinutes(clock.toUtc(Bytes.u32(p, 2)),
                        IntArray(6) { Bytes.u8(p, 8 + it) }, IntArray(6) { Bytes.u8(p, 14 + it) }, Bytes.u8(p, 6), Bytes.u8(p, 7))
                    0xf0 -> RingEvent.HeartRateHistoryHeader(Bytes.u16(p, 6))
                    0xff -> RingEvent.HeartRateHistoryEnd
                    else -> RingEvent.Unknown(cmd)
                }
                0x20 -> RingEvent.Features(p.copyOfRange(1, minOf(p.size, 13)))
                0x24 -> RingEvent.SpotResult(Bytes.u8(p, 1), Bytes.u8(p, 2), Bytes.u8(p, 3), Bytes.u8(p, 4),
                    Bytes.u8(p, 5), Bytes.u8(p, 6))
                0x27 -> RingEvent.HeartRateDone(if (p.size >= 2) Bytes.u8(p, 1) else 0)
                0x28 -> RingEvent.Spo2Done(if (p.size >= 2) Bytes.u8(p, 1) else 0)
                0x4b -> RingEvent.Bind(Bytes.u8(p, 1), Bytes.u8(p, 2))
                // accelerometer in bytes 11–16, battery and steps in 18–19: a shorter frame is not a sensor sample
                0x50 -> if (p.size >= 20 && Bytes.u8(p, 1) == 0) RingEvent.Sensor(
                    Bytes.s16(p, 11) / ACCEL_LSB_PER_G, Bytes.s16(p, 13) / ACCEL_LSB_PER_G, Bytes.s16(p, 15) / ACCEL_LSB_PER_G,
                    Bytes.u16(p, 3), Bytes.u8(p, 18), Bytes.u8(p, 19), Bytes.u8(p, 2) and 0x02 != 0) else RingEvent.Unknown(cmd)
                0xf6 -> RingEvent.FirmwareBuild(Bytes.u16(p, 4))
                0xa0 -> if (Bytes.u8(p, 1) == 0x11) RingEvent.ChipTemperature(Bytes.u16(p, 2), Bytes.u32(p, 4)) else RingEvent.Unknown(cmd)
                // V124 raw pulse: A1 <frames left> 00 00, then two frames of two channels, i32 LE each
                0xa1 -> if (p.size >= 20 && Bytes.u8(p, 1) in 1..6) RingEvent.PulseFrames(Bytes.u8(p, 1),
                    (0 until minOf(2, Bytes.u8(p, 1))).map { f -> Bytes.u32(p, 4 + f * 8).toInt() to Bytes.u32(p, 8 + f * 8).toInt() })
                    else RingEvent.Unknown(cmd)
                0xbc -> when {
                    p.size < 3 -> RingEvent.Unknown(cmd)
                    Bytes.u8(p, 1) == 3 -> RingEvent.ReadingOnHold(Bytes.u8(p, 2))
                    Bytes.u8(p, 1) == 4 -> RingEvent.ReadingResumed
                    p.size < 20 -> RingEvent.Unknown(cmd)
                    Bytes.u8(p, 1) == 1 -> RingEvent.LightWearLimits(Bytes.u8(p, 2) != 0, Bytes.u32(p, 3), Bytes.u32(p, 7), Bytes.u32(p, 11))
                    else -> RingEvent.LightWear(Bytes.u8(p, 2) != 0, Bytes.u8(p, 3) != 0, Bytes.u8(p, 4), Bytes.u8(p, 5),
                        Bytes.u16(p, 6), Bytes.u32(p, 8), Bytes.u32(p, 12), Bytes.u32(p, 16))
                }
                0xb5 -> if (p.size >= 20) RingEvent.RestState(Bytes.u8(p, 1), Bytes.u8(p, 2), Bytes.u8(p, 5) != 0,
                    Bytes.u32(p, 6), Bytes.u32(p, 10), Bytes.u32(p, 14) * 60L, Bytes.u8(p, 18)) else RingEvent.Unknown(cmd)
                0xb6 -> if (p.size >= 20) {
                    val flags = Bytes.u8(p, 15)
                    RingEvent.RestBlock(Bytes.u8(p, 1), Bytes.u32(p, 2), Bytes.u32(p, 16), Bytes.u32(p, 6) * 60L,
                        Bytes.u8(p, 10), Bytes.u8(p, 11), Bytes.u8(p, 12), Bytes.u8(p, 13),
                        if (flags and 0x02 != 0) Oxygen.percent(Bytes.u8(p, 14)) else 0, flags and 0x01 != 0, flags and 0x04 != 0)
                } else RingEvent.Unknown(cmd)
                0xba -> if (p.size >= 20) RingEvent.SpellState(Bytes.u8(p, 1), Bytes.u8(p, 2), Bytes.u16(p, 3), Bytes.u16(p, 5),
                    Bytes.u8(p, 7), Bytes.u16(p, 8), Bytes.u16(p, 10), Bytes.u16(p, 12), Bytes.u16(p, 14), Bytes.u16(p, 16),
                    Bytes.u8(p, 18), Bytes.u8(p, 19)) else RingEvent.Unknown(cmd)
                0xbb -> if (p.size < 4) RingEvent.Unknown(cmd)
                    else if (Bytes.u8(p, 2) == 0xff) RingEvent.MotionBurstStart(Bytes.u8(p, 1), Bytes.u8(p, 3), Bytes.u8(p, 4),
                        Bytes.u8(p, 5), Bytes.u8(p, 6), Bytes.u8(p, 7), Bytes.u8(p, 8), Bytes.u8(p, 9) * 4, Bytes.u8(p, 10))
                    else {
                        val n = minOf(Bytes.u8(p, 3), 5, (p.size - 4) / 3)
                        RingEvent.MotionBurst(Bytes.u8(p, 1), Bytes.u8(p, 2), List(n) { k ->
                            Vec3(p[4 + 3 * k] / 16.0, p[5 + 3 * k] / 16.0, p[6 + 3 * k] / 16.0)
                        })
                    }
                else -> RingEvent.Unknown(cmd)
            }
        } catch (e: RuntimeException) {
            RingEvent.Unknown(cmd)
        }
    }
}

/**
 * The ring's blood-oxygen figure to a percentage: the vendor library's own table (figure 70 reads 79 %, 99 and up
 * reads 99 %), the same one the firmware uses for a reading you start yourself. 0 = no value.
 */
object Oxygen {
    private val TABLE = intArrayOf(79, 80, 80, 81, 81, 82, 82, 83, 83, 84, 84, 85, 85, 86, 87, 88, 88, 89, 90, 91, 92, 93, 94, 95,
        95, 96, 97, 98, 98, 99)
    fun percent(figure: Int): Int = if (figure < 70) 0 else TABLE[minOf(figure, 99) - 70]
}

/** Ring action codes carried by notify 0x06. */
object RingActions {
    const val FIND_PHONE = 1
    const val CLENCH = 2
    fun name(code: Int): String = when (code) {
        1 -> "find phone"; 2 -> "clench"; 4 -> "end call"; 8 -> "answer call"; 16 -> "play/pause"
        32 -> "next"; 64 -> "previous"; 65 -> "camera open"; 66 -> "camera close"; 67 -> "sync time"
        68 -> "volume up"; 69 -> "volume down"; else -> "action $code"
    }
}
