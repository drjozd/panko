package panko.core

import java.time.Instant
import kotlin.math.roundToInt

/**
 * A stand-in for the real ring that speaks the same protocol, with the same quirks we measured on the test ring:
 *  - history is stamped in local wall-clock seconds (whatever offset the last time sync sent);
 *  - `10 d` answers with one 0x10 block per 15 minutes that had steps, plus an all-zero block dated 23:45,
 *    and no end marker;
 *  - `16 d` answers with a 16 f0 header, one 16 a0 packet per stored measurement (12 identical samples) and a 16 ff
 *    end marker, except for today (day 0), which has none;
 *  - the live step total (0x03) is pushed whenever it changes; 0x13 always follows with zeros;
 *  - every keep-alive (0x3a) is echoed.
 *
 * It is driven by the caller's clock: [onWrite] for each packet the app sends, [tick] regularly for anything the ring
 * sends on its own. Used by the JVM tests (a full sync end to end) and by the app's demo mode on the emulator.
 */
class RingSimulator(
    private val life: SyntheticLife,
    private val nowMs: () -> Long,
    /** When true, reproduces the V116 firmware bug: `10 d` is answered with nothing. */
    var historyBroken: Boolean = false,
    /** Share of `10 d` requests answered, at random (the real ring: about 0.17). 1 = always. */
    var historyAnswerRate: Double = 1.0,
) {
    /** A packet the ring sends [delayMs] after the request that caused it. */
    data class Emission(val delayMs: Long, val packet: ByteArray)

    var battery = 87; private set
    var charging = false
    /** The chip temperature A0 10 answers with (firmware V120+), or null for no answer. */
    var chipCelsius: Double? = null
    /** In the case: charges 1% every 30 s, pushing each step like the real ring; the flag stays on until half an hour after 100%. */
    var inCase = false
        set(v) { field = v; charging = v; fullSinceMs = 0L; lastChargeMs = nowMs(); pushBattery = true }
    private var pushBattery = false
    /** Lowers the battery (a test's shortcut for time off the charger). */
    fun drain(points: Int) { battery = (battery - points).coerceAtLeast(0) }
    private var lastChargeMs = 0L
    private var fullSinceMs = 0L
    /**
     * The ring's clock offset over time: (from utc, offset). A real ring stamps each record with the local time it
     * had when it recorded it, so records from before a time-zone change keep the old offset.
     */
    private val offsets = mutableListOf<Pair<Long, Int>>()
    private var dayIntervalMin = 30
    private var nightIntervalMin = 30
    private var autoHr = true
    private var streaming = false
    private var pulseStream = false
    /** What device info reports (114 = stock). 124+ answers 50 02/03 with raw pulse frames during a heart-rate reading. */
    var firmwareVersion = 0x72
    private val historyDice = kotlin.random.Random(17)
    private var lastStreamMs = 0L
    private var lastPushedSteps = -1
    private var lastBatteryDrainMs = 0L
    val received = mutableListOf<ByteArray>()

    private fun utcNow() = nowMs() / 1000
    private fun offsetAt(utc: Long): Int = offsets.lastOrNull { it.first <= utc }?.second ?: offsets.firstOrNull()?.second ?: 0
    private fun ringTs(utc: Long) = utc + offsetAt(utc)

    /** Interval the ring is using at [utc], from the latest 0x19 the app sent (night = 22:00–08:00 here). */
    fun intervalAt(utc: Long): Int {
        val h = Instant.ofEpochSecond(utc).atZone(life.zone).hour
        return if (h >= 22 || h < 8) nightIntervalMin else dayIntervalMin
    }

    /** The app's latest 0x19 sets one interval for the whole day; the service switches it at night. */
    private fun setInterval(min: Int) { dayIntervalMin = min; nightIntervalMin = min }

    fun onWrite(p: ByteArray): List<Emission> {
        received += p.copyOf()
        val cmd = Bytes.u8(p, 0)
        return when (cmd) {
            0x01 -> { offsets += utcNow() to (Bytes.u32(p, 1) - utcNow()).toInt(); listOf(Emission(30, pkt(0x01) { Bytes.putU32(it, 1, ringTs(utcNow())) })) }
            0x0b -> listOf(Emission(30, pkt(0x0b, battery, if (charging) 1 else 0)))
            0x0c -> listOf(Emission(30, deviceInfo()))
            0x20 -> listOf(Emission(30, Bytes.parseHex("2062e00728090afebb0000000000000000000000")))
            // the real ring answers no history requests while charging
            0x10 -> if (historyBroken || charging || historyDice.nextDouble() >= historyAnswerRate) emptyList() else stepHistory(Bytes.u8(p, 1))
            0x16 -> heartHistory(Bytes.u8(p, 1))
            0x19 -> { autoHr = Bytes.u8(p, 5) == 1; setInterval(Bytes.u8(p, 6).coerceAtLeast(1)); listOf(Emission(30, p.copyOf())) }
            0x14 -> liveHeartRate()
            0x23 -> if (Bytes.u8(p, 1) == 2) spo2() else emptyList()
            0x3a -> listOf(Emission(20, pkt(0x3a)))
            0x50 -> { streaming = Bytes.u8(p, 1) and 1 != 0; pulseStream = firmwareVersion >= 124 && Bytes.u8(p, 1) and 2 != 0; emptyList() }
            0x04 -> emptyList() // buzz
            0xa0 -> chipCelsius?.takeIf { Bytes.u8(p, 1) == 0x10 }?.let { c ->
                val cal = 0x2000
                listOf(Emission(30, pkt(0xa0, 0x11) { b -> b[2] = (cal and 0xff).toByte(); b[3] = (cal shr 8).toByte(); Bytes.putU32(b, 4, cal + Math.round((c - 25.0) * 147.2)) }))
            } ?: emptyList()
            0xb6 -> if (firmwareVersion >= 209) listOf(Emission(30, restBlock(Bytes.u32(p, 1)))) else emptyList()
            0xb5 -> if (firmwareVersion >= 209) listOf(Emission(30, pkt(0xb5, 7, restStillMinutes, 0, 0, if (restLogOpen) 1 else 0) {
                // a log that didn't open reports no records (and b6 answers "none")
                if (restLogOpen) { Bytes.putU32(it, 6, restFirstSeq); Bytes.putU32(it, 10, restFirstSeq + restRecords.size) } })) else emptyList()
            else -> emptyList()
        }
    }

    /** Things the ring says on its own: live step totals, the sensor stream, slow battery drain. */
    fun tick(): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        val now = nowMs()
        val steps = stepsToday()
        if (!inCase && steps != lastPushedSteps) { // in the case nobody walks with it
            lastPushedSteps = steps
            out += pkt(0x03) {
                Bytes.putU32(it, 1, ringTs(utcNow())); Bytes.putU32(it, 5, steps.toLong())
                Bytes.putU32(it, 9, (steps * 0.72).roundToInt().toLong()); Bytes.putU32(it, 13, (steps * 0.04).roundToInt().toLong())
            }
            out += pkt(0x13)
        }
        if (streaming && now - lastStreamMs >= 1000) { lastStreamMs = now; out += sensorFrame(now) }
        if (pushBattery) { pushBattery = false; out += pkt(0x0b, battery, if (charging) 1 else 0) }
        if (inCase && now - lastChargeMs >= 30_000L) {
            lastChargeMs = now
            if (battery < 100) { battery++; if (battery == 100) fullSinceMs = now; out += pkt(0x0b, battery, 1) }
            else if (charging && now - fullSinceMs >= 30 * 60_000L) { charging = false; out += pkt(0x0b, battery, 0) }
        }
        if (now - lastBatteryDrainMs > 40 * 60_000L) {
            if (lastBatteryDrainMs != 0L && !charging && battery > 5) battery--
            lastBatteryDrainMs = now
        }
        return out
    }

    fun stepsToday(): Int {
        val today = Instant.ofEpochSecond(utcNow()).atZone(life.zone).toLocalDate()
        val from = today.atStartOfDay(life.zone).toEpochSecond()
        return life.stepMinutes(from, utcNow() - Math.floorMod(utcNow(), 60L)).values.sum()
    }

    private fun dayBounds(offset: Int): Pair<Long, Long> {
        val day = Instant.ofEpochSecond(utcNow()).atZone(life.zone).toLocalDate().minusDays(offset.toLong())
        val from = day.atStartOfDay(life.zone).toEpochSecond()
        val to = minOf(day.plusDays(1).atStartOfDay(life.zone).toEpochSecond(), utcNow() - Math.floorMod(utcNow(), 60L))
        return from to to
    }

    private fun stepHistory(offset: Int): List<Emission> {
        val (from, to) = dayBounds(offset)
        val mins = life.stepMinutes(from, to)
        val out = mutableListOf<Emission>()
        var block = from
        var delay = 40L
        while (block < to) {
            val values = IntArray(15) { mins[block + it * 60L] ?: 0 }
            if (values.any { it > 0 }) {
                out += Emission(delay, pkt(0x10) { b -> Bytes.putU32(b, 1, ringTs(block)); values.forEachIndexed { i, v -> b[5 + i] = v.coerceAtMost(255).toByte() } })
                delay += 15
            }
            block += 15 * 60
        }
        // the quirk: an all-zero block dated 23:45 of that day
        val q = from + (23 * 60 + 45) * 60L
        out += Emission(delay, pkt(0x10) { Bytes.putU32(it, 1, ringTs(q)) })
        return out
    }

    private fun heartHistory(offset: Int): List<Emission> {
        val (from, to) = dayBounds(offset)
        val readings = if (autoHr) life.heartRateReadings(from, to, ::intervalAt) else emptyMap()
        val out = mutableListOf<Emission>()
        out += Emission(40, pkt(0x16, 0xf0) { it[6] = (readings.size and 0xff).toByte(); it[7] = (readings.size shr 8).toByte() })
        var delay = 55L
        for ((t, bpm) in readings.entries.sortedBy { it.key }) {
            out += Emission(delay, pkt(0x16, 0xa0) { b -> Bytes.putU32(b, 2, ringTs(t)); for (i in 8 until 20) b[i] = bpm.toByte() })
            delay += 8
        }
        if (offset != 0) out += Emission(delay, pkt(0x16, 0xff))
        return out
    }

    private var liveHrStartedMs = Long.MIN_VALUE / 2

    private fun liveHeartRate(): List<Emission> {
        // a repeated 14 while a reading runs changes nothing (the real ring only re-stamps its timer)
        if (nowMs() - liveHrStartedMs < 11_000) return emptyList()
        liveHrStartedMs = nowMs()
        val bpm = life.heartRateAt(utcNow() - Math.floorMod(utcNow(), 60L)) ?: return listOf(Emission(8000, pkt(0x27)))
        val out = mutableListOf(Emission(1000, pkt(0x14)))
        for (i in 1..6) out += Emission(1000L + i * 1500, pkt(0x14) { Bytes.putU32(it, 1, ringTs(utcNow())); it[5] = (bpm + (i % 3) - 1).toByte() })
        out += Emission(11_000, pkt(0x27))
        // V124: batches of six frames (three packets, countdown 6, 4, 2) four times a second while the reading runs
        if (pulseStream) for (b in 0 until 40) for (k in 0 until 3) out += Emission(1000L + b * 250, pkt(0xa1, 6 - 2 * k) {
            for (f in 0 until 2) { val n = b * 6 + k * 2 + f
                Bytes.putU32(it, 4 + f * 8, (200_000 + (2000 * kotlin.math.sin(n / 4.0)).toInt()).toLong()); Bytes.putU32(it, 8 + f * 8, 5000L + n) } })
        return out.sortedBy { it.delayMs }
    }

    private fun spo2(): List<Emission> {
        val bpm = life.heartRateAt(utcNow() - Math.floorMod(utcNow(), 60L)) ?: return listOf(Emission(10_000, pkt(0x28)))
        return listOf(
            Emission(6000, pkt(0x24, bpm, 0, 0, 97, 0, 0)),
            Emission(9000, pkt(0x24, bpm, 0, 0, 98, 0, 0)),
            Emission(12_000, pkt(0x28)),
        )
    }

    /** Panko firmware 1.209+: the rest blocks the ring holds (sequence numbers start at [restFirstSeq]). */
    data class RestRecord(val utcMinute: Long, val rmssd: Int, val bpm: Int, val breathsX4: Int, val oddPct: Int, val oxygenFigure: Int, val flags: Int,
                          /** The slot was lost to a power cut: the ring answers state 2. */
                          val lost: Boolean = false)
    val restRecords = mutableListOf<RestRecord>()
    /** What b5 reports: whether the record log opened, and the minutes the hand has been still. */
    var restLogOpen = true
    var restStillMinutes = 0
    var restFirstSeq = 0L

    /** As the firmware's b6: record `seq`, or the oldest kept if `seq` is not among those held; state 0 at the end. */
    private fun restBlock(asked: Long): ByteArray {
        if (!restLogOpen) return pkt(0xb6)
        val next = restFirstSeq + restRecords.size
        val seq = if (asked == next || asked in restFirstSeq until next) asked else restFirstSeq
        return pkt(0xb6) {
            Bytes.putU32(it, 2, seq); Bytes.putU32(it, 16, next)
            if (seq == next) return@pkt
            val r = restRecords[(seq - restFirstSeq).toInt()]
            it[1] = (if (r.lost) 2 else 1).toByte()
            if (!r.lost) {
                Bytes.putU32(it, 6, r.utcMinute)
                it[10] = r.rmssd.toByte(); it[11] = r.bpm.toByte(); it[12] = r.breathsX4.toByte(); it[13] = r.oddPct.toByte()
                it[14] = r.oxygenFigure.toByte(); it[15] = r.flags.toByte()
            }
        }
    }

    private fun deviceInfo(): ByteArray = pkt(0x0c, firmwareVersion, 0x00, 0x02, 0x09, 0xd1, 0xdb, 0x38, 0x80, 0x0a, 0x00, 0x2b, 0x00)

    private fun sensorFrame(now: Long): ByteArray {
        // a hand resting palm down, with a slow small wobble
        val w = if (inCase) 0 else ((now / 1000) % 7 - 3).toInt() * 6
        return pkt(0x50, 0x00) {
            putS16(it, 11, -80 + w); putS16(it, 13, 564 - w); putS16(it, 15, 852)
            if (charging) it[2] = 0x02
            it[18] = battery.toByte()
        }
    }

    private fun putS16(b: ByteArray, i: Int, v: Int) { b[i] = (v and 0xff).toByte(); b[i + 1] = ((v shr 8) and 0xff).toByte() }

    private fun pkt(vararg head: Int, fill: (ByteArray) -> Unit = {}): ByteArray {
        val b = ByteArray(Commands.PACKET)
        head.forEachIndexed { i, v -> b[i] = v.toByte() }
        fill(b)
        return b
    }
}
