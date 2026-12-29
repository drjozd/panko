package panko.core

import java.util.zip.CRC32

/**
 * A ring firmware file made for SUOTA (the `..._SUOTA.bin` files): a 64-byte header, then the code. [parse] checks it
 * the way `firmware/image/tools/validate_ota.py` does, plus the rules every receiver on this ring applies
 * (`firmware/docs/update-path.md`), so a file Panko accepts is one the ring will take.
 */
class FirmwareImage private constructor(val bytes: ByteArray, val version: String, val codeSize: Int) {
    /** The number the ring reports once it runs this file: 211 for "1.211", 125 for stock "1.125" (V125). */
    val number: Int get() = version.substringAfter('.').toIntOrNull() ?: 0
    /** Panko's own firmware (1.200 and up) rather than a patched stock build (V1xx). */
    val isPanko: Boolean get() = number >= 200
    /** How the ring screen names it: "1.211" for Panko's own, "V125" for stock. */
    val label: String get() = if (isPanko) version else "V$number"

    companion object {
        const val HEADER = 64
        /** The ring's image slot: header + code must fit 48 KB (the install always copies exactly this much). */
        const val SLOT = 49_152
        /** Custom info 1/0x0058: the product code of the test ring (DID 0058). Its running firmware checks it. */
        const val PRODUCT = 0x00580001L
        private const val SRAM_START = 0x07FC0000L
        private const val SRAM_END = 0x07FCF900L

        /**
         * The file as a firmware image, or an [IllegalArgumentException] that says in plain words what is wrong.
         * [product] is the custom info the header must carry: [PRODUCT] for every file Panko reads; another value only
         * for a copy made by [restampedFor].
         */
        fun parse(b: ByteArray, product: Long = PRODUCT): FirmwareImage {
            fun bad(why: String): Nothing = throw IllegalArgumentException(why)
            if (b.size < HEADER + 8) bad("This file is too short to be ring firmware.")
            if (Bytes.u8(b, 0) != 0x70 || Bytes.u8(b, 1) != 0x51) bad("This isn't a ring firmware file (no SUOTA header).")
            val allSize = Bytes.u32(b, 4)
            val crc = Bytes.u32(b, 8)
            val version = String(b, 12, 16, Charsets.US_ASCII).substringBefore('\u0000')
            val codeSize = Bytes.u32(b, 33)
            val custom = Bytes.u32(b, 37)
            if (Bytes.u8(b, 3) != 0xFF) bad("This firmware file has been marked as installed already; use the original file.")
            if (b.size.toLong() != HEADER + allSize) bad("This firmware file is cut short or has extra bytes.")
            if (allSize <= 0 || HEADER + allSize > SLOT) bad("This firmware is too big for the ring (it has 48 KB).")
            if (codeSize < 8 || codeSize > allSize) bad("This firmware file's header is damaged.")
            if (Bytes.u8(b, 13) != '.'.code) bad("This firmware file has no version number the ring accepts.")
            if (Bytes.u8(b, 32) != 0) bad("This firmware file is encrypted; the ring can't take it.")
            if (custom != product) bad("This firmware was made for a different ring model (product code %08x).".format(custom))
            val c = CRC32().apply { update(b, HEADER, codeSize.toInt()) }.value
            if (c != crc) bad("This firmware file is damaged (its checksum doesn't match).")
            if (b.fold(0) { x, v -> x xor (v.toInt() and 0xFF) } != 0) bad("This firmware file is damaged (its byte check doesn't add up).")
            val stack = Bytes.u32(b, HEADER)
            val reset = Bytes.u32(b, HEADER + 4)
            if (stack !in SRAM_START until SRAM_END || stack % 4 != 0L || (reset and 1L) != 1L || (reset and 1L.inv()) !in SRAM_START until SRAM_END)
                bad("This firmware file doesn't start like ring firmware.")
            return FirmwareImage(b.copyOf(), version, codeSize.toInt())
        }

        /** The firmware number from the ring's device info ("00010058V209" → 209), or null before it has answered. */
        fun ringNumber(firmware: String?): Int? = firmware?.substringAfterLast('V', "")?.toIntOrNull()

        /** How a firmware number is written for people: Panko's own are "1.223", stock ones "V116". */
        fun numberLabel(number: Int): String = if (number >= 200) "1.$number" else "V$number"

        /** [numberLabel] of what the ring reports, or null before it has answered. */
        fun ringLabel(firmware: String?): String? = ringNumber(firmware)?.let(::numberLabel)

        /** True when the ring reports a device code Panko's firmware is tested on ([RingModel.TESTED]). */
        fun ringTakesPanko(firmware: String?): Boolean = RingModel.code(firmware) in RingModel.TESTED
    }

    /**
     * A copy of this file with [code] (the ring's device code, as in "0001**0061**V114") in the header, so that a ring
     * of that model accepts it: stock firmware refuses files whose header names another model (error 0x12). Only for a
     * ring whose owner accepted the untested-ring warning ([RingModel]). The program and its CRC are unchanged; the last
     * byte is redone so the file still XORs to zero.
     */
    fun restampedFor(code: Int): FirmwareImage {
        require(code in 0..0xFFFF)
        val b = bytes.copyOf()
        b[39] = code.toByte(); b[40] = (code ushr 8).toByte()
        b[b.size - 1] = 0
        b[b.size - 1] = b.fold(0) { x, v -> x xor (v.toInt() and 0xFF) }.toByte()
        return parse(b, (code.toLong() shl 16) or 1L)
    }
}

/**
 * Which rings Panko's firmware is known to work on. Rings in the JRing family report a device code in their device
 * info ("00010058V209": CID 0001, device code 0058, firmware 209), and stock firmware only takes files made for its
 * own code. Panko's firmware is built for one board (DA14535, I2C on P0_8/P0_9, accelerometer at 0x18, optical sensor
 * at 0x44): a ring with another code may have other parts inside, and nothing Panko can read before flashing says
 * which. Panko's own firmware always reports 0058, so a ring that runs it counts as tested from then on.
 */
object RingModel {
    /**
     * Device codes Panko's firmware has run on. The code follows the factory batch, not size or colour (Kmart Anko
     * rings seen with 0056, 0058, 0061 and 0062), and it is set by the factory firmware: once Panko's firmware runs,
     * every ring reports 0058. 0058: the first test ring, size L. 0056: a size M, black, which ran 1.213 and 1.214 with
     * everything working (15 Dec 2026). To support a new code once a ring of it has run Panko's firmware, add it here.
     */
    val TESTED: Set<Int> = setOf(0x0058, 0x0056)

    /** The code Panko's own firmware files are made for, and that a ring running them reports. */
    const val PANKO = 0x0058

    /**
     * The file to send a ring that reports [code]: [image] itself for a ring that reports [PANKO], otherwise a copy with
     * the ring's own code in the header, because stock firmware refuses a file made for another code (error 0x12).
     */
    fun fileFor(image: FirmwareImage, code: Int): FirmwareImage = if (code == PANKO) image else image.restampedFor(code)

    /** The device code from device info ("00010061V114" → 0x61), or null before the ring has answered. */
    fun code(firmware: String?): Int? =
        firmware?.takeIf { it.length >= 8 }?.substring(4, 8)?.toIntOrNull(16)

    /** How a device code reads to people: 0x61 → "0061". */
    fun label(code: Int): String = "%04X".format(code)

    sealed class Check {
        /** A model Panko's firmware has run on: flash as usual. */
        object Tested : Check()
        /** Another model: only after the owner accepts the warning, with the file restamped for [code]. */
        data class Untested(val code: Int) : Check()
        /** The ring hasn't said what it is yet: don't flash. */
        object Unknown : Check()
    }

    fun check(firmware: String?): Check {
        val c = code(firmware) ?: return Check.Unknown
        return if (c in TESTED) Check.Tested else Check.Untested(c)
    }
}

/**
 * The SUOTA transfer as a fixed list of steps, the same sequence the vendor's SUOTA app sends (Renesas/Dialog SDK 6
 * protocol, service FEF5). The ring's side is `firmware/image/src/pk_suota.c` (Panko firmware) or the stock receiver;
 * both behave as described in `firmware/docs/update-path.md`.
 *
 *  1. memory device = 0x13000000 (image in SPI flash) → the ring answers status 0x10 (image transfer started)
 *  2. the SPI pin map (ignored by this ring's receivers; sent because the vendor app always sends it)
 *  3. block size, then each block in 20-byte writes; after each block the ring answers 0x02 (block written)
 *  4. memory device = 0xFE000000 (end) → 0x02 once the whole image checks out
 *  5. memory device = 0xFD000000 (reboot) → the ring drops the link, installs the image and restarts
 *
 * Until step 5 the running firmware is untouched: the image only goes to the staging area. A failure anywhere before
 * it leaves the ring exactly as it was.
 */
object Suota {
    enum class Target { MEM_DEV, GPIO_MAP, PATCH_LEN, PATCH_DATA }

    sealed class Step {
        /** Write [value]; [dataBytes] counts towards progress. */
        data class Write(val char: Target, val value: ByteArray, val noResponse: Boolean = false, val dataBytes: Int = 0) : Step()
        /** Wait for the ring's status notification [status]. */
        data class Expect(val status: Int, val what: String) : Step()
    }

    const val BLOCK = 240
    const val CHUNK = 20
    const val ST_STARTED = 0x01
    const val ST_OK = 0x02
    const val ST_EXIT = 0x03
    const val ST_IMG_STARTED = 0x10
    const val MEM_SPI_FLASH = 0x13000000
    const val CMD_END = 0xFE000000.toInt()
    const val CMD_REBOOT = 0xFD000000.toInt()
    const val CMD_ABORT = 0xFF000000.toInt()
    /** MISO P0_3, MOSI P0_0, CS P0_1, CLK P0_4: the ring's flash pins (pin-map.md), in the vendor app's packing. */
    const val GPIO_MAP = 0x03000104

    private fun u32(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun u16(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte())

    /** What gets sent: the file plus one byte that XORs the whole stream to zero (the vendor app appends it too). */
    fun payload(image: FirmwareImage): ByteArray {
        val x = image.bytes.fold(0) { a, v -> a xor (v.toInt() and 0xFF) }
        return image.bytes + x.toByte()
    }

    fun plan(image: FirmwareImage, block: Int = BLOCK, chunk: Int = CHUNK): List<Step> {
        // the first block must hold the whole 64-byte header: the ring checks it before writing anything
        require(block in FirmwareImage.HEADER..512 && chunk in 1..block)
        val data = payload(image)
        val steps = mutableListOf<Step>(
            Step.Write(Target.MEM_DEV, u32(MEM_SPI_FLASH)),
            Step.Expect(ST_IMG_STARTED, "start the transfer"),
            Step.Write(Target.GPIO_MAP, u32(GPIO_MAP)),
        )
        var lastLen = -1
        var at = 0
        while (at < data.size) {
            val len = minOf(block, data.size - at)
            if (len != lastLen) { steps += Step.Write(Target.PATCH_LEN, u16(len)); lastLen = len }
            var i = 0
            while (i < len) {
                val n = minOf(chunk, len - i)
                steps += Step.Write(Target.PATCH_DATA, data.copyOfRange(at + i, at + i + n), noResponse = true, dataBytes = n)
                i += n
            }
            steps += Step.Expect(ST_OK, "store block ${at / block + 1}")
            at += len
        }
        steps += Step.Write(Target.MEM_DEV, u32(CMD_END))
        steps += Step.Expect(ST_OK, "check the whole image")
        steps += Step.Write(Target.MEM_DEV, u32(CMD_REBOOT))
        return steps
    }

    fun abortValue(): ByteArray = u32(CMD_ABORT)

    /** The ring's error codes, in plain words. */
    fun statusText(s: Int): String = when (s) {
        0x04 -> "the ring's check of the received image failed"
        0x05 -> "the ring got the wrong number of bytes"
        0x06 -> "the ring couldn't write its flash"
        0x07 -> "the ring ran out of memory"
        0x08 -> "the ring didn't accept the update mode"
        0x09 -> "the ring refused to install (battery too low? put it on the charger)"
        0x11 -> "the ring refused the memory bank"
        0x12 -> "the ring refused the file's header (wrong ring model or firmware type)"
        0x13 -> "the ring said the image is too big"
        0x14 -> "the ring refused the product header"
        0x15 -> "the ring already has this image"
        0x16 -> "the ring couldn't read back its flash"
        else -> "the ring answered with error 0x%02x".format(s)
    }
}

/**
 * Walks a [Suota.plan]. The caller does the writes and feeds back what happened; this decides what's next, tracks
 * progress and turns any error status into a reason. Status notifications can overtake the write callback that
 * preceded them, so they are queued until an [Suota.Step.Expect] takes them.
 */
class SuotaRun(private val steps: List<Suota.Step>) {
    sealed class Next {
        data class Write(val step: Suota.Step.Write) : Next()
        data class Await(val step: Suota.Step.Expect) : Next()
        /** The reboot command has gone out: the ring is installing. */
        object Done : Next()
        data class Failed(val reason: String) : Next()
    }

    private var index = 0
    private var writing = false
    private val statuses = ArrayDeque<Int>()
    private var failure: String? = null
    val totalBytes = steps.sumOf { (it as? Suota.Step.Write)?.dataBytes ?: 0 }
    var sentBytes = 0; private set
    /** 20-byte data packets: how many the transfer has, and how many have gone out. */
    val totalPackets = steps.count { it is Suota.Step.Write && it.dataBytes > 0 }
    var sentPackets = 0; private set
    val progress: Float get() = if (totalBytes == 0) 0f else sentBytes.toFloat() / totalBytes
    /** The reboot command was handed to the radio: from here a dropped link is the ring restarting, not a failure. */
    var rebootSent = false; private set
    val finished: Boolean get() = failure != null || index >= steps.size

    /** What to do now. A [Next.Write] must be answered with [written] before calling again. */
    fun next(): Next {
        failure?.let { return Next.Failed(it) }
        if (index >= steps.size) return Next.Done
        return when (val s = steps[index]) {
            is Suota.Step.Write -> { writing = true; Next.Write(s) }
            is Suota.Step.Expect -> {
                val got = statuses.removeFirstOrNull() ?: return Next.Await(s)
                if (got == s.status) { index++; next() }
                else fail("Couldn't ${s.what}: ${Suota.statusText(got)}.")
            }
        }
    }

    /** The write [next] asked for went out ([ok]) or was refused. */
    fun written(ok: Boolean) {
        if (!writing || failure != null) return
        writing = false
        val s = steps[index] as Suota.Step.Write
        if (!ok && !(s.char == Suota.Target.MEM_DEV && s === steps.last())) { fail("The phone couldn't send to the ring."); return }
        sentBytes += s.dataBytes
        if (s.dataBytes > 0) sentPackets++
        if (s === steps.last()) rebootSent = true
        index++
    }

    /** A status notification from the ring. Errors end the run at once, whatever step it is on. */
    fun status(code: Int) {
        if (failure != null) return
        when (code) {
            Suota.ST_OK, Suota.ST_IMG_STARTED -> statuses.addLast(code)
            Suota.ST_STARTED, Suota.ST_EXIT -> {}   // service notices, not answers
            else -> fail("The update stopped: ${Suota.statusText(code)}.")
        }
    }

    fun fail(reason: String): Next { if (failure == null) failure = reason; return Next.Failed(failure!!) }
}

/** Which firmware, if any, to offer the ring on its own (the "update found" prompt). */
object FirmwareOffer {
    /**
     * The newest of [candidates] that is Panko's own firmware and newer than what the ring reports ([ringFirmware],
     * as in device info "00010058V209"); null when the ring hasn't said, isn't this model, or is already up to date.
     * [skip] holds labels the user put off for now.
     */
    fun pick(candidates: List<FirmwareImage>, ringFirmware: String?, skip: Set<String> = emptySet()): FirmwareImage? {
        val now = FirmwareImage.ringNumber(ringFirmware) ?: return null
        if (!FirmwareImage.ringTakesPanko(ringFirmware)) return null
        return candidates.filter { it.isPanko && it.number > now && it.label !in skip }.maxByOrNull { it.number }
    }
}
