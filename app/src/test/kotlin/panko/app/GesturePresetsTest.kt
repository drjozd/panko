package panko.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import panko.app.data.Prefs
import panko.app.ring.GesturePresets
import panko.app.ring.GesturePresets.Preset
import panko.core.PoseEngine

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GesturePresetsTest {
    private val prefs = Prefs(ApplicationProvider.getApplicationContext<Context>()).also {
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("panko", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun outOfTheBoxIsMusic() = assertEquals(Preset.MUSIC, GesturePresets.current(prefs))

    @Test fun tvAndBackPutsMusicBack() {
        assertTrue(GesturePresets.apply(prefs, Preset.TV))
        assertEquals(Preset.TV, GesturePresets.current(prefs))
        assertEquals("hid_ok", prefs.action(PoseEngine.Command.CLICK))
        assertFalse("already TV", GesturePresets.apply(prefs, Preset.TV))
        assertTrue(GesturePresets.restore(prefs))
        assertEquals(Preset.MUSIC, GesturePresets.current(prefs))
        assertNull(prefs.savedActions)
    }

    @Test fun yourOwnLayoutSurvivesATvVisit() {
        prefs.setAction(PoseEngine.Command.LEFT, "vol_down")
        assertNull(GesturePresets.current(prefs))
        GesturePresets.apply(prefs, Preset.TV)
        GesturePresets.restore(prefs)
        assertEquals("vol_down", prefs.action(PoseEngine.Command.LEFT))
        assertNull(GesturePresets.current(prefs))
    }

    @Test fun readerScrollsAndPutsYoursBack() {
        prefs.setAction(PoseEngine.Command.LEFT, "vol_down")
        assertTrue(GesturePresets.apply(prefs, Preset.READER))
        assertEquals(Preset.READER, GesturePresets.current(prefs))
        assertEquals("swipe_up", prefs.action(PoseEngine.Command.CLICK))
        assertEquals("double_tap", prefs.action(PoseEngine.Command.DOUBLE_KNOCK))
        assertTrue(prefs.doubleKnockOn)
        // straight on to TV and back: still your own layout underneath
        GesturePresets.apply(prefs, Preset.TV)
        assertTrue(GesturePresets.restore(prefs))
        assertEquals("vol_down", prefs.action(PoseEngine.Command.LEFT))
    }
}
