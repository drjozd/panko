package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NightWakeTest {
    private val onset = 1_000_000L - 1_000_000L % 60
    private val wake = onset + 8 * 3600

    @Test fun stillNightHasNoSpans() {
        assertTrue(NightWake.spans(onset, wake, emptyMap()).isEmpty())
        // a couple of stray steps while turning over isn't getting up
        assertTrue(NightWake.spans(onset, wake, mapOf(onset + 3600 to 2, onset + 3660 to 3)).isEmpty())
        // steps outside the night don't count
        assertTrue(NightWake.spans(onset, wake, mapOf(onset - 600 to 40, wake + 60 to 30)).isEmpty())
    }

    @Test fun bathroomTripIsOneSpan() {
        val t = onset + 3 * 3600
        val s = NightWake.spans(onset, wake, mapOf(t to 12, t + 120 to 4, t + 360 to 14))
        assertEquals(listOf(NightWake.Span(t, t + 420, 30)), s)
        // far apart: two trips
        assertEquals(2, NightWake.spans(onset, wake, mapOf(t to 20, t + 3600 to 20)).size)
    }

    @Test fun strongMotionWithoutStepsCounts() {
        val t = onset + 2 * 3600
        val motion = (0 until 6).associate { t + it * 60L to 9 }
        assertEquals(1, NightWake.spans(onset, wake, emptyMap(), motion).size)
        assertTrue(NightWake.spans(onset, wake, emptyMap(), motion.entries.take(3).associate { it.toPair() }).isEmpty())
    }

    @Test fun restlessNightWithoutStepsIsNotGettingUp() {
        // turning over every three minutes for two hours: lots of strong minutes, never five in a row, no steps
        val t = onset + 2 * 3600
        val motion = (0 until 40).associate { t + it * 180L to 9 }
        assertTrue(NightWake.spans(onset, wake, emptyMap(), motion).isEmpty())
        // and a couple of stray steps among them don't make it a walk either
        assertTrue(NightWake.spans(onset, wake, mapOf(t + 600 to 2, t + 3000 to 3), motion).isEmpty())
    }

    @Test fun readingsAfterASpanAreLeftOut() {
        val t = onset + 3 * 3600
        val spans = NightWake.spans(onset, wake, mapOf(t to 30))
        val hr = mapOf(t - 600 to 50, t + 300 to 72, t + 60 + 19 * 60 to 64, t + 60 + 21 * 60 to 52)
        assertEquals(setOf(t - 600, t + 60 + 21 * 60), NightWake.clean(hr, spans).keys)
        val windows = listOf(RestWindow(t - 600, true, 60), RestWindow(t + 1200, true, 30), RestWindow(t + 60 + 20 * 60 + 150, true, 55))
        assertEquals(listOf(t - 600, t + 60 + 20 * 60 + 150), NightWake.cleanWindows(windows, spans).map { it.endUtc })
    }

    @Test fun nothingChangesWithoutSpans() {
        val hr = mapOf(onset to 50)
        assertSame(hr, NightWake.clean(hr, emptyList()))
        val w = listOf(RestWindow(onset + 60, true, 40))
        assertSame(w, NightWake.cleanWindows(w, emptyList()))
    }

    @Test fun aTripNoLongerDragsDownNightHrv() {
        // steady 60 ms all night, but 40 minutes of low values after a trip at 03:00
        val t = onset + 3 * 3600
        val windows = (0 until 48).map { i -> val end = onset + 600 + i * 600L; RestWindow(end, true, if (end in t..t + 2400) 20 else 60, 55) }
        val spans = NightWake.spans(onset, wake, mapOf(t to 40))
        val raw = NightVitals.of(windows, onset, wake)!!
        val clean = NightVitals.of(NightWake.cleanWindows(windows, spans), onset, wake)!!
        assertEquals(60, clean.hrvMs)
        assertTrue(clean.steady < raw.steady)
    }
}
