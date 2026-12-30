package panko.app

import androidx.compose.runtime.Composable
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import panko.app.ui.PankoScaffold
import panko.app.ui.Tab
import panko.app.ui.screens.ActivityActions
import panko.app.ui.screens.ActivityScreen
import panko.app.ui.screens.HeartActions
import panko.app.ui.screens.HeartScreen
import panko.app.ui.screens.RingActions
import panko.app.ui.screens.RingScreen
import panko.app.ui.screens.SleepScreen
import panko.app.ui.screens.TodayActions
import panko.app.ui.screens.TodayScreen
import panko.app.ui.theme.PankoTheme
import androidx.compose.runtime.CompositionLocalProvider
import panko.app.ui.components.LocalStill

/** The main pages from top to bottom in one tall picture each: everything a page says when you scroll all of it. */
@RunWith(Parameterized::class)
class WholePagesTest(private val variant: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun variants() = listOf("light", "dark")
    }

    private val dark = variant == "dark"
    private fun phone(heightDp: Int) = DeviceConfig.PIXEL_6.copy(screenWidth = 822, screenHeight = heightDp * 2, density = Density.XHIGH, xdpi = 320, ydpi = 320,
        nightMode = if (dark) NightMode.NIGHT else NightMode.NOTNIGHT)

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = phone(2000), theme = "android:Theme.Material.Light.NoActionBar", maxPercentDifference = 0.5, useDeviceResolution = true)

    private val f = Fixtures
    private val insights = f.insights()

    private fun page(name: String, tab: Tab, heightDp: Int, nav: Boolean = true, content: @Composable () -> Unit) {
        paparazzi.unsafeUpdateConfig(deviceConfig = phone(heightDp))
        paparazzi.snapshot(name) { PankoTheme(dark = dark) { CompositionLocalProvider(LocalStill provides true) { PankoScaffold(tab, showNav = nav, onTab = {}) { content() } } } }
    }

    @Test fun today() = page("today", Tab.TODAY, 2300) {
        TodayScreen(insights.todayState(null, null, null), f.live, f.evening, f.zone, TodayActions(whyReady = {}), userName = "Sam")
    }

    @Test fun sleep() = page("sleep", Tab.SLEEP, 4100) { SleepScreen(insights.sleepState(f.today), f.today, f.zone, {}, {}, onTrends = {}, onWhy = {}) }

    @Test fun activity() = page("activity", Tab.ACTIVITY, 2100) {
        ActivityScreen(insights.activityState(f.today, null, null, null), f.today, f.zone, nudgesOn = true, 480 to 1320, ActivityActions(trends = {}))
    }

    @Test fun body() = page("body", Tab.BODY, 5000) {
        HeartScreen(insights.heartState(f.today, 76, false), f.live, f.today, f.zone, batteryGuard = true, HeartActions(trends = {}), nowUtc = f.evening)
    }

    @Test fun ring() = page("ring", Tab.TODAY, 2850, nav = false) {
        RingScreen(f.app, f.live, f.evening, true, RingActions(), battery = insights.heartState(f.today, 76, false).battery)
    }
}
