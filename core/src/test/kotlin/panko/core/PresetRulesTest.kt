package panko.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import panko.core.PresetRules.Kind
import panko.core.PresetRules.Rule
import panko.core.PresetRules.Switcher.Step

class PresetRulesTest {
    private val tv = Rule(Kind.HOST, PresetRules.ANY_HOST, "TV")
    private val glasses = Rule(Kind.HOST, "My Glasses", "MUSIC")
    private val tiktok = Rule(Kind.APP, "com.zhiliaoapp.musically", "READER")

    @Test fun appBeatsHost() {
        val rules = listOf(tv, tiktok)
        assertEquals(tiktok, PresetRules.pick(rules, "com.zhiliaoapp.musically", "Living room TV", "AA:BB"))
        assertEquals(tv, PresetRules.pick(rules, "com.android.chrome", "Living room TV", "AA:BB"))
        assertNull(PresetRules.pick(rules, "com.android.chrome", null, null))
    }

    @Test fun namedHostMatchesNameOrAddressBeforeAnyHost() {
        val rules = listOf(glasses, tv)
        assertEquals(glasses, PresetRules.pick(rules, null, "my glasses", "11:22"))
        val byAddress = Rule(Kind.HOST, "11:22", "MUSIC")
        assertEquals(byAddress, PresetRules.pick(listOf(byAddress, tv), null, "x", "11:22"))
        assertEquals(tv, PresetRules.pick(rules, null, "TV", "33:44"))
    }

    @Test fun encodeRoundTripsAndDropsJunk() {
        val rules = listOf(tv, tiktok, Rule(Kind.HOST, "Bad;name|x", "TV"))
        val back = PresetRules.decode(PresetRules.encode(rules))
        assertEquals(3, back.size)
        assertEquals(tiktok, back[1])
        assertEquals("Bad name x", back[2].match)
        assertTrue(PresetRules.decode("nonsense;APP||READER;FOO|a|b").isEmpty())
        assertTrue(PresetRules.decode(null).isEmpty())
    }

    @Test fun defaultsCoverReaderApps() {
        val d = PresetRules.defaults()
        assertTrue(d.all { it.kind == Kind.APP && it.preset == "READER" })
        assertEquals("READER", PresetRules.pick(d, "com.google.android.youtube", null, null)?.preset)
    }

    @Test fun transientWindowsAreIgnored() {
        assertTrue(PresetRules.transient("com.android.systemui"))
        assertTrue(PresetRules.transient("com.google.android.inputmethod.latin"))
        assertFalse(PresetRules.transient("com.zhiliaoapp.musically"))
    }

    @Test fun switcherAppliesAtOnceAndRestoresAfterGrace() {
        val s = PresetRules.Switcher(appGraceMs = 5_000, hostGraceMs = 30_000)
        assertEquals(Step.Apply("READER"), s.update(tiktok, 0))
        assertEquals(Step.None, s.update(tiktok, 1_000))
        // a look at the shade: nothing matches for a moment, then back
        assertEquals(Step.Wait(5_000), s.update(null, 2_000))
        assertEquals(Step.None, s.update(tiktok, 3_000))
        // really left
        assertTrue(s.update(null, 10_000) is Step.Wait)
        assertEquals(Step.Restore, s.update(null, 15_000))
        assertNull(s.applied)
        assertEquals(Step.None, s.update(null, 20_000))
    }

    @Test fun hostGraceIsLongerAndSwitchingPresetsApplies() {
        val s = PresetRules.Switcher(appGraceMs = 5_000, hostGraceMs = 30_000)
        assertEquals(Step.Apply("TV"), s.update(tv, 0))
        assertEquals(Step.Apply("READER"), s.update(tiktok, 1_000))
        assertEquals(Step.Apply("TV"), s.update(tv, 2_000))
        assertEquals(Step.Wait(30_000), s.update(null, 3_000))
        assertEquals(Step.Restore, s.update(null, 33_000))
    }

    @Test fun forgetMeansNothingToPutBack() {
        val s = PresetRules.Switcher()
        s.update(tiktok, 0); s.forget()
        assertEquals(Step.None, s.update(null, 100_000))
    }

    @Test fun aResumedSwitcherStillPutsBack() {
        // after a restart the app hands back what it had applied: it's put back once nothing matches
        val s = PresetRules.Switcher(appGraceMs = 5_000, hostGraceMs = 30_000)
        s.resume("TV", PresetRules.Kind.HOST)
        assertEquals("TV", s.applied); assertEquals(PresetRules.Kind.HOST, s.appliedKind)
        assertEquals(Step.Wait(30_000), s.update(null, 0))
        assertEquals(Step.Restore, s.update(null, 30_000))
        val r = PresetRules.Switcher(); r.resume(null, null)
        assertEquals(Step.None, r.update(null, 0))
    }
}
