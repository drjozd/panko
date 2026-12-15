package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateTest {
    @Test fun parsesTagsAndNames() {
        assertEquals(listOf(1, 0, 12), AppUpdate.parse("v1.0.12"))
        assertEquals(listOf(1, 2), AppUpdate.parse("1.2"))
        assertEquals(listOf(1, 0, 3), AppUpdate.parse("1.0.3-rc1"))
        assertNull(AppUpdate.parse("latest"))
        assertNull(AppUpdate.parse(""))
        assertNull(AppUpdate.parse("1..2"))
        assertNull(AppUpdate.parse(null))
    }

    @Test fun comparesNumericallyNotAsText() {
        assertTrue(AppUpdate.isNewer("v1.0.10", "1.0.9"))
        assertTrue(AppUpdate.isNewer("v1.1", "1.0.99"))
        assertTrue(AppUpdate.isNewer("v2.0.0", "1.9"))
        assertFalse(AppUpdate.isNewer("v1.0.9", "1.0.10"))
        assertFalse(AppUpdate.isNewer("v1.0.12", "1.0.12"))
        assertFalse(AppUpdate.isNewer("v1.0", "1.0.0"))
        assertFalse(AppUpdate.isNewer("nightly", "1.0.1"))
        assertFalse(AppUpdate.isNewer("v1.0.2", null))
    }

    @Test fun dueOncePerDayWhenOn() {
        val day = AppUpdate.INTERVAL_MS
        assertTrue(AppUpdate.due(true, 10 * day, 0))
        assertFalse(AppUpdate.due(true, 10 * day, 10 * day - 1000))
        assertTrue(AppUpdate.due(true, 10 * day, 9 * day))
        assertTrue(AppUpdate.due(true, 5 * day, 10 * day)) // clock went back
        assertFalse(AppUpdate.due(false, 10 * day, 0))
    }
}
