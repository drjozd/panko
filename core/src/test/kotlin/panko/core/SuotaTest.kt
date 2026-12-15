package panko.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.CRC32

/**
 * Panko's SUOTA sender against a model of the ring's receiver (firmware/image/src/pk_suota.c with the kit's
 * app_suotar_task.c gathering writes into blocks). The question for every case: does the real firmware file go in
 * byte for byte, and does anything wrong stop before the reboot command (the only step that touches the running image)?
 */
class SuotaTest {
    private val shipped: File = File(javaClass.getResource("/firmware/Panko_Ring_1_211_SUOTA.bin")!!.toURI())
    private val real = shipped.readBytes()

    /** The receiver, as pk_suota.c does it: header checks on the first block, XOR over everything, staging, end check. */
    private class FakeRing(val product: Long = 0x00580001L) {
        val staged = ByteArray(0x10000) { 0xFF.toByte() }
        var memDev = 0; var blockLen = 0; val block = mutableListOf<Byte>()
        var imgIdx = 0; var total = 0; var headerOk = false; var crc = 0
        var ready = false; var rebooted = false
        val out = ArrayDeque<Int>()
        /** Make the ring refuse the next block with this status. */
        var refuseBlock: Int? = null

        fun write(t: Suota.Target, v: ByteArray) {
            when (t) {
                Suota.Target.MEM_DEV -> {
                    val x = Bytes.u32(v, 0).toInt()
                    when (x ushr 24) {
                        0x13 -> { memDev = 0x13; imgIdx = 0; headerOk = false; crc = 0; ready = false; out += 0x10 }
                        0xFE -> {
                            ready = crc == 0 && headerOk && imgIdx == total &&
                                CRC32().apply { update(staged, 64, Bytes.u32(staged, 33).toInt()) }.value == Bytes.u32(staged, 8)
                            out += if (ready) 0x02 else 0x04
                        }
                        0xFD -> rebooted = ready
                        0xFF -> { memDev = 0; out += 0x03 }
                        else -> out += 0x08
                    }
                }
                Suota.Target.GPIO_MAP -> {}
                Suota.Target.PATCH_LEN -> { blockLen = Bytes.u16(v, 0); block.clear() }
                Suota.Target.PATCH_DATA -> {
                    block += v.toList()
                    if (block.size == blockLen) { handleBlock(block.toByteArray()); block.clear() }
                }
            }
        }

        private fun handleBlock(b: ByteArray) {
            for (x in b) crc = crc xor (x.toInt() and 0xFF)
            refuseBlock?.let { out += it; refuseBlock = null; headerOk = false; return }
            if (memDev != 0x13) { out += 0x08; return }
            if (imgIdx == 0) {
                val ci = Bytes.u32(b, 0x25)
                if (b.size < 64 || Bytes.u8(b, 0) != 0x70 || Bytes.u8(b, 1) != 0x51 || ci != product || Bytes.u8(b, 13) != '.'.code) { out += 0x12; return }
                total = Bytes.u32(b, 4).toInt() + 64
                if (total > 49152) { out += 0x13; return }
                b.copyInto(staged, 0, 0, minOf(b.size, total)); staged[2] = 0xFF.toByte(); staged[3] = 0
                headerOk = true; imgIdx = minOf(b.size, total)
            } else {
                if (!headerOk || imgIdx + b.size > total + 1) { out += 0x06; return }
                val n = minOf(b.size, total - imgIdx)
                b.copyInto(staged, imgIdx, 0, n); imgIdx += n
            }
            out += 0x02
        }
    }

    /** Runs a whole transfer the way FirmwareUpdater does; status notifications arrive right after each write. */
    private fun transfer(img: FirmwareImage, ring: FakeRing, block: Int = Suota.BLOCK, dropAfterWrites: Int = -1): SuotaRun {
        val run = SuotaRun(Suota.plan(img, block))
        var writes = 0
        while (true) {
            when (val n = run.next()) {
                is SuotaRun.Next.Write -> {
                    if (writes++ == dropAfterWrites) { run.fail("The link to the ring dropped."); continue }
                    ring.write(n.step.char, n.step.value)
                    run.written(true)
                    while (ring.out.isNotEmpty()) run.status(ring.out.removeFirst())
                }
                is SuotaRun.Next.Await -> run.fail("timed out")
                SuotaRun.Next.Done, is SuotaRun.Next.Failed -> return run
            }
        }
    }

    @Test fun aRealBuildIsValidAndNamesItsVersion() {
        val img = FirmwareImage.parse(real)
        assertTrue(shipped.name, shipped.name.contains(img.version.replace('.', '_')))
        assertTrue(img.isPanko)
        assertEquals(img.version, "1.${img.number}")
    }

    @Test fun theRealFileGoesInByteForByte() {
        val img = FirmwareImage.parse(real)
        val ring = FakeRing()
        val run = transfer(img, ring)
        assertTrue(run.finished); assertTrue(run.rebootSent); assertTrue(ring.rebooted)
        assertEquals(1f, run.progress, 0f)
        val expect = real.copyOf().also { it[2] = 0xFF.toByte(); it[3] = 0 }
        assertArrayEquals(expect, ring.staged.copyOf(real.size))
    }

    @Test fun anyBlockSizeTheRingTakesWorks() {
        for (b in listOf(64, 100, 128, 240, 500, 512)) {
            val ring = FakeRing()
            transfer(FirmwareImage.parse(real), ring, b)
            assertTrue("block $b", ring.rebooted)
        }
    }

    @Test fun planMatchesTheVendorSequence() {
        val steps = Suota.plan(FirmwareImage.parse(real))
        assertEquals(Suota.Step.Write(Suota.Target.MEM_DEV, byteArrayOf(0, 0, 0, 0x13)).char, (steps[0] as Suota.Step.Write).char)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0x13), (steps[0] as Suota.Step.Write).value)
        assertEquals(Suota.ST_IMG_STARTED, (steps[1] as Suota.Step.Expect).status)
        assertArrayEquals(byteArrayOf(0, 0, 0, 0xFD.toByte()), (steps.last() as Suota.Step.Write).value)
        assertTrue(steps.filterIsInstance<Suota.Step.Write>().filter { it.char == Suota.Target.PATCH_DATA }.all { it.value.size <= 20 && it.noResponse })
        // the stream carries the file plus one byte that XORs everything to zero
        assertEquals(real.size + 1, steps.sumOf { (it as? Suota.Step.Write)?.dataBytes ?: 0 })
    }

    @Test fun aRefusedBlockStopsBeforeTheReboot() {
        val ring = FakeRing().apply { refuseBlock = 0x06 }
        val run = transfer(FirmwareImage.parse(real), ring)
        assertFalse(run.rebootSent); assertFalse(ring.rebooted)
        val n = run.next()
        assertTrue(n is SuotaRun.Next.Failed && n.reason.contains("flash"))
    }

    @Test fun aDroppedLinkMidwayNeverReboots() {
        val ring = FakeRing()
        val run = transfer(FirmwareImage.parse(real), ring, dropAfterWrites = 500)
        assertFalse(run.rebootSent); assertFalse(ring.rebooted)
    }

    @Test fun statusCanOvertakeTheWriteCallback() {
        val run = SuotaRun(Suota.plan(FirmwareImage.parse(real)))
        val first = run.next() as SuotaRun.Next.Write
        run.status(0x10)                 // the answer lands before onCharacteristicWrite
        run.written(true)
        assertTrue(run.next() is SuotaRun.Next.Write)   // straight past the Expect to the pin map
        assertEquals(Suota.Target.MEM_DEV, first.step.char)
    }

    @Test fun aRefusedRebootWriteStillCountsAsSent() {
        // the ring may drop the link the moment it takes the reboot command, so Android can report the write as failed
        val ring = FakeRing()
        val img = FirmwareImage.parse(real)
        val run = SuotaRun(Suota.plan(img))
        while (true) {
            val n = run.next()
            if (n !is SuotaRun.Next.Write) { if (n is SuotaRun.Next.Done) break else fail("$n"); return }
            ring.write(n.step.char, n.step.value)
            val last = n.step.value.contentEquals(byteArrayOf(0, 0, 0, 0xFD.toByte()))
            run.written(!last)
            while (ring.out.isNotEmpty()) run.status(ring.out.removeFirst())
        }
        assertTrue(run.rebootSent)
    }

    private fun rejects(b: ByteArray, word: String) {
        try { FirmwareImage.parse(b); fail("accepted") } catch (e: IllegalArgumentException) { assertTrue(e.message, e.message!!.contains(word)) }
    }

    @Test fun brokenFilesAreRefusedBeforeAnythingIsSent() {
        rejects(real.copyOf(real.size - 1), "cut short")
        rejects(real.copyOf().also { it[200] = (it[200] + 1).toByte() }, "checksum")
        rejects(real.copyOf().also { it[0x27] = 0x61 }, "different ring")
        rejects(ByteArray(500), "isn't a ring firmware")
        rejects(real.copyOf().also { it[3] = 0xAA.toByte() }, "installed")
        // XOR byte off but CRC fine: change a header padding byte
        rejects(real.copyOf().also { it[60] = (it[60] + 1).toByte() }, "byte check")
    }

    @Test fun readsTheRingsReport() {
        assertEquals(209, FirmwareImage.ringNumber("00010058V209"))
        assertEquals(null, FirmwareImage.ringNumber(null))
        assertTrue(FirmwareImage.ringTakesPanko("00010058V209"))
        assertFalse(FirmwareImage.ringTakesPanko("00010061V114"))
    }

    @Test fun offersOnlyANewerPankoBuild() {
        val img = FirmwareImage.parse(real)      // 1.211
        assertEquals(img, FirmwareOffer.pick(listOf(img), "00010058V209"))
        assertEquals(null, FirmwareOffer.pick(listOf(img), "00010058V211"))      // up to date
        assertEquals(null, FirmwareOffer.pick(listOf(img), "00010058V212"))      // newer already
        assertEquals(null, FirmwareOffer.pick(listOf(img), null))                // ring hasn't said yet
        assertEquals(null, FirmwareOffer.pick(listOf(img), "00010061V209"))      // another model
        assertEquals(null, FirmwareOffer.pick(listOf(img), "00010058V209", setOf("1.211")))   // put off
        assertEquals(img, FirmwareOffer.pick(listOf(img), "00010058V125"))      // back from stock
    }

    @Test fun knowsWhichRingsAreTested() {
        assertEquals(RingModel.Check.Tested, RingModel.check("00010058V125"))
        assertEquals(RingModel.Check.Tested, RingModel.check("00010058V214"))
        assertEquals(RingModel.Check.Tested, RingModel.check("00010056V114"))   // Medium black, ran 1.213 and 1.214
        assertEquals(RingModel.Check.Untested(0x61), RingModel.check("00010061V114"))
        assertEquals(RingModel.Check.Untested(0x1A2B), RingModel.check("00011A2BV101"))
        assertEquals(RingModel.Check.Unknown, RingModel.check(null))
        assertEquals(RingModel.Check.Unknown, RingModel.check("0001"))
        assertEquals(RingModel.Check.Unknown, RingModel.check("0001zzzzV1"))
        assertEquals("0061", RingModel.label(0x61))
    }

    @Test fun restampsTheHeaderForAnotherModel() {
        val img = FirmwareImage.parse(real)
        val r = img.restampedFor(0x61)
        assertEquals(img.version, r.version)
        assertEquals(img.bytes.size, r.bytes.size)
        assertEquals(0x00610001L, Bytes.u32(r.bytes, 37))
        // only the model code and the final XOR byte change
        val changed = img.bytes.indices.filter { img.bytes[it] != r.bytes[it] }
        assertTrue(changed.toString(), changed.all { it == 39 || it == r.bytes.size - 1 })
        // the stock-style receiver for a 0061 ring takes it; Panko still refuses it as a plain file
        assertEquals(0L, r.bytes.fold(0) { x, v -> x xor (v.toInt() and 0xFF) }.toLong())
        rejects(r.bytes, "different ring")
        // and back again gives the original file
        assertTrue(img.bytes.contentEquals(r.restampedFor(0x58).bytes))
    }

    @Test fun aStockRingOfATestedCodeGetsItsOwnCodeInTheFile() {
        val img = FirmwareImage.parse(real)
        // a ring that already reports 0058 (on Panko's firmware, or factory 0058) gets the file as it is
        assertTrue(RingModel.fileFor(img, 0x58) === img)
        // a stock 0056 ring is tested, but its own firmware still only takes a file that names 0056
        val r = RingModel.fileFor(img, 0x56)
        assertEquals(0x00560001L, Bytes.u32(r.bytes, 37))
        assertEquals(img.version, r.version)
    }

    @Test fun anotherModelsRingRefusesThePlainFileAndTakesTheRestampedOne() {
        val img = FirmwareImage.parse(real)
        val plain = FakeRing(0x00610001L)
        val refused = transfer(img, plain)
        assertFalse(refused.rebootSent); assertFalse(plain.rebooted)
        val ring = FakeRing(0x00610001L)
        val r = img.restampedFor(0x61)
        val run = transfer(r, ring)
        assertTrue(run.finished); assertTrue(ring.rebooted)
        assertArrayEquals(r.bytes.copyOf().also { it[2] = 0xFF.toByte(); it[3] = 0 }, ring.staged.copyOf(r.bytes.size))
    }
}
