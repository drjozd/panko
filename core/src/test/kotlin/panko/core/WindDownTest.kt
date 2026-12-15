package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindDownTest {
    @Test fun leadIsThirtyUsually() {
        assertEquals(WindDown.Lead(30, WindDown.Why.USUAL), WindDown.lead(null, null, 7 * 60))
        assertEquals(30, WindDown.lead(60, 7 * 60, 7 * 60).minutes) // alarm at the usual time
    }

    @Test fun earlierWhenOwedOrAlarmEarly() {
        assertEquals(WindDown.Why.OWED, WindDown.lead(150, null, 7 * 60).why)
        assertEquals(45, WindDown.lead(150, null, 7 * 60).minutes)
        val early = WindDown.lead(0, 6 * 60, 7 * 60)
        assertEquals(WindDown.Why.EARLY_ALARM, early.why)
        assertEquals(45, early.minutes)
        // an alarm later than usual isn't early
        assertEquals(WindDown.Why.USUAL, WindDown.lead(0, 9 * 60, 7 * 60).why)
    }

    @Test fun dueOnlyInItsSlot() {
        val start = 100_000L
        val lead = WindDown.Lead(30, WindDown.Why.USUAL)
        assertFalse(WindDown.due(start - 31 * 60, start, lead, asleep = false, worn = true))
        assertTrue(WindDown.due(start - 30 * 60, start, lead, asleep = false, worn = true))
        assertTrue(WindDown.due(start - 10 * 60, start, lead, asleep = false, worn = null))
        assertFalse(WindDown.due(start + 60, start, lead, asleep = false, worn = true))
    }

    @Test fun notWhenAsleepOrRingOff() {
        val start = 100_000L
        val lead = WindDown.Lead(30, WindDown.Why.USUAL)
        assertFalse(WindDown.due(start - 20 * 60, start, lead, asleep = true, worn = true))
        assertFalse(WindDown.due(start - 20 * 60, start, lead, asleep = false, worn = false))
    }

    @Test fun messageNamesTheWindowAndWhy() {
        val (title, text) = WindDown.message(22 * 60 + 15, WindDown.Lead(45, WindDown.Why.OWED), 140)
        assertEquals("Time to start winding down", title)
        assertTrue(text.contains("22:15"))
        assertTrue(text.contains("owe about"))
    }

    @Test fun windowStartFollowsTheClockAcrossDst() {
        val zone = java.time.ZoneId.of("Europe/Amsterdam")
        // 29 March 2026: clocks go forward at 02:00, so the day is 23 hours long
        val spring = java.time.LocalDate.of(2026, 3, 29)
        assertEquals(java.time.ZonedDateTime.of(2026, 3, 29, 22, 30, 0, 0, zone).toEpochSecond(), WindDown.windowStartUtc(spring, 22 * 60 + 30, zone))
        // 25 October 2026: clocks go back, a 25-hour day
        val autumn = java.time.LocalDate.of(2026, 10, 25)
        assertEquals(java.time.ZonedDateTime.of(2026, 10, 25, 23, 0, 0, 0, zone).toEpochSecond(), WindDown.windowStartUtc(autumn, 23 * 60, zone))
        // a window after midnight is the next calendar day
        assertEquals(java.time.ZonedDateTime.of(2026, 10, 26, 0, 30, 0, 0, zone).toEpochSecond(), WindDown.windowStartUtc(autumn, 30, zone))
    }
}
