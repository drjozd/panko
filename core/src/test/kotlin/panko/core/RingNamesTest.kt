package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RingNamesTest {
    private val a = "02:00:00:AB:CD:EF"
    private val b = "02:00:00:12:34:56"

    @Test fun cleansWhatWasTyped() {
        assertEquals("Black medium", RingNames.clean("  Black \n medium\t"))
        assertNull(RingNames.clean("   "))
        assertNull(RingNames.clean(null))
        assertEquals(RingNames.MAX, RingNames.clean("x".repeat(100))!!.length)
    }

    @Test fun oneNamePerAddressWhateverTheCase() {
        var names = RingNames.with(emptyMap(), a.lowercase(), "Spare")
        names = RingNames.with(names, b, "Daily")
        assertEquals("Spare", RingNames.of(names, a))
        assertEquals("Daily", RingNames.of(names, " $b "))
        assertNull(RingNames.of(names, "02:00:00:00:00:01"))
        assertNull(RingNames.of(names, null))
        names = RingNames.with(names, a, "Large")
        assertEquals(mapOf(a to "Large", b to "Daily"), names)
    }

    @Test fun anEmptyNameRemovesIt() {
        val names = RingNames.with(mapOf(a to "Spare"), a, "  ")
        assertEquals(emptyMap<String, String>(), names)
    }

    @Test fun survivesSavingAndLoading() {
        val names = mapOf(a to "Mum's = ring", b to "Spare")
        assertEquals(names, RingNames.decode(RingNames.encode(names)))
        assertEquals(emptyMap<String, String>(), RingNames.decode(null))
        assertEquals(emptyMap<String, String>(), RingNames.decode("rubbish\n=x\n$a="))
    }
}
