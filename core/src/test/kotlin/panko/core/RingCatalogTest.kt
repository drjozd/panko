package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RingCatalogTest {
    @Test fun aFactoryNameSaysSizeAndColour() {
        assertEquals("Large, black", RingCatalog.fromName("Anko43721207")?.label)
        assertEquals("Medium, black", RingCatalog.fromName("Anko43721191")?.label)
        assertEquals("Large, silver", RingCatalog.fromName("Anko43796298")?.label)
        assertEquals("Small, rose gold", RingCatalog.fromName("Anko43796304")?.label)
        assertEquals("Medium, rose gold", RingCatalog.fromName("Anko43796311")?.label)
        assertEquals("Small, black", RingCatalog.fromName(" anko43721184 ")?.label)
    }

    @Test fun otherNamesSayNothing() {
        assertNull(RingCatalog.fromName(null))
        assertNull(RingCatalog.fromName("Panko Ring"))
        assertNull(RingCatalog.fromName("Anko"))
        assertNull(RingCatalog.fromName("Anko99999999"))          // an Anko product Panko doesn't know
        assertNull(RingCatalog.fromName("Anko437212071"))         // not a product number
        assertNull(RingCatalog.fromName("KM43722662"))            // the Anko band
    }

    @Test fun everyProductNumberIsListedOnce() {
        assertEquals(9, RingCatalog.MODELS.map { it.product }.toSet().size)
        assertEquals(9, RingCatalog.MODELS.map { it.size to it.colour }.toSet().size)
    }

    @Test fun nearnessWords() {
        assertEquals("right here", RingCatalog.nearness(-42))
        assertEquals("close", RingCatalog.nearness(-60))
        assertEquals("nearby", RingCatalog.nearness(-75))
        assertEquals("far", RingCatalog.nearness(-91))
    }
}
