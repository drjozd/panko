package panko.app

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import panko.app.ui.PankoScaffold
import panko.app.ui.Tab
import panko.app.ui.screens.ActivityActions
import panko.app.ui.screens.ActivityScreen
import panko.app.ui.screens.CalibrationScreen
import panko.app.ui.screens.DeveloperScreen
import panko.app.ui.screens.GesturesScreen
import panko.app.ui.screens.GestureActions
import panko.app.ui.screens.HeartActions
import panko.app.ui.screens.HeartScreen
import panko.app.ui.screens.SignalsCard
import panko.app.ui.screens.TensionCard
import panko.app.ui.screens.ZonesCard
import panko.app.ui.screens.RingActions
import panko.app.ui.screens.RingScreen
import panko.app.ui.screens.SettingsScreen
import panko.app.ui.screens.SleepScreen
import panko.app.ui.screens.TodayActions
import panko.app.ui.screens.TodayScreen
import panko.app.ui.theme.PankoTheme
import panko.app.data.Db
import panko.app.ring.LiveRing
import panko.app.ui.screens.DeveloperActions

/**
 * Every screen, rendered on the JVM with realistic data, in light and dark, at phone size and as a tall "whole page"
 * render. CI records these and publishes them so the design can be reviewed without a phone.
 */
@RunWith(Parameterized::class)
class ScreensTest(private val variant: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun variants() = listOf("light", "dark", "dark-2", "dark-3")
    }

    private val dark = variant.startsWith("dark")
    /** "-2" and "-3" variants show the same screen scrolled down, so every card gets reviewed at full size. */
    private val scrollTo = when { variant.endsWith("-2") -> 3; variant.endsWith("-3") -> 6; else -> 0 }

    @Composable private fun list() = rememberLazyListState(initialFirstVisibleItemIndex = scrollTo)

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.let { d ->
            val night = d.copy(nightMode = if (dark) NightMode.NIGHT else NightMode.NOTNIGHT)
            night
        },
        theme = "android:Theme.Material.Light.NoActionBar",
        maxPercentDifference = 0.5,
    )

    private val f = Fixtures
    private val STORED = "Stored: 132,408 minute values, 1,920 readings."
    private val insights = f.insights()

    private fun shot(name: String, tab: Tab, nav: Boolean = true, content: @Composable () -> Unit) =
        paparazzi.snapshot(name) { PankoTheme(dark = dark) { PankoScaffold(tab, showNav = nav, onTab = {}, onAdd = if (name != "today-first-run") ({}) else null) { content() } } }

    @Test fun today() = shot("today", Tab.TODAY) {
        TodayScreen(insights.todayState(null, null, null), f.live, f.evening, f.zone, TodayActions(), userName = "Sam")
    }

    @Test fun ringStyles() = shot("ring-styles", Tab.TODAY, nav = false) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) {
            for (st in panko.app.ui.components.RingStyle.values()) {
                androidx.compose.material3.Text(st.label, style = panko.app.ui.theme.Panko.type.title, color = panko.app.ui.theme.Panko.colors.text)
                androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceEvenly) {
                    val c = panko.app.ui.theme.Panko.colors
                    for ((v, col) in listOf(83 to c.ready, 85 to c.sleep, 74 to c.accent)) panko.app.ui.components.ScoreRing(v, col, 88.dp, 8.dp, style = st) {
                        androidx.compose.material3.Text("$v", style = panko.app.ui.theme.Panko.type.number, color = c.text)
                    }
                }
            }
        }
    }

    @Test fun dialWeight() = shot("dial-weight", Tab.TODAY, nav = false) {
        panko.app.ui.components.DialPage("Weight", null, (30..250).map { "$it" }, 42, "kg", {}, {})
    }

    @Test fun dialTime() = shot("dial-time", Tab.TODAY, nav = false) {
        panko.app.ui.components.TimeDialPage("Night starts", "Night readings and overnight motion", 22 * 60 + 30, {}, {})
    }

    @Test fun todayNoProfile() = shot("today-no-profile", Tab.TODAY) {
        TodayScreen(insights.todayState(null, null, null), f.live, f.evening, f.zone, TodayActions(), profileComplete = false)
    }

    @Test fun todayWithoutHistory() = shot("today-no-history", Tab.TODAY) {
        val i = f.insights(noStepHistory = setOf(f.today, f.today.minusDays(1)))
        TodayScreen(i.todayState(6240, 4500, 260), f.live.copy(historyMissing = true), f.evening, f.zone, TodayActions())
    }

    @Test fun todayFirstRun() = shot("today-first-run", Tab.TODAY) {
        TodayScreen(null, panko.app.ring.LiveRing(), f.evening, f.zone, TodayActions(), hasRing = false)
    }

    @Test fun sleep() = shot("sleep", Tab.SLEEP) { SleepScreen(insights.sleepState(f.today), f.today, f.zone, {}, {}) }

    @Test fun sleepNoNight() = shot("sleep-none", Tab.SLEEP) {
        SleepScreen(f.insights(noStepHistory = setOf(f.today, f.today.minusDays(1))).sleepState(f.today), f.today, f.zone, {}, {})
    }

    @Test fun heart() = shot("heart", Tab.BODY) {
        HeartScreen(insights.heartState(f.today, 76, false), f.live, f.today, f.zone, batteryGuard = true, HeartActions(), nowUtc = f.evening)
    }

    /** Learnt from a week of ear readings: Body reads the chip as °C, with its ±. */
    @Test fun heartCalibrated() = shot("heart-calibrated", Tab.BODY) {
        HeartScreen(f.insights(typedIn = f.typedIn).heartState(f.today, 76, false), f.live.copy(firmware = "000A002BV123"), f.today, f.zone,
            batteryGuard = true, HeartActions(), nowUtc = f.evening)
    }

    /** Body › More about this day › Your readings: what the readings taught, then the readings. */
    @Test fun yourReadings() = shot("your-readings", Tab.BODY, nav = false) {
        val h = f.insights(typedIn = f.typedIn).heartState(f.today, 76, false)
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
            panko.app.ui.screens.YourReadingsCard(h.yours, f.zone, f.evening, {}, {})
        }
    }

    @Test fun yourReadingsEmpty() = shot("your-readings-empty", Tab.BODY, nav = false) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
            panko.app.ui.screens.YourReadingsCard(panko.app.data.YourReadings(), f.zone, f.evening, {}, {})
        }
    }

    /** The sheet for a reading from another device, as a page (a bottom sheet doesn't render in a snapshot). */
    @Test fun readingSheet() = shot("reading-sheet", Tab.BODY, nav = false) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.background(panko.app.ui.theme.Panko.colors.surface).padding(16.dp)) {
            panko.app.ui.screens.ReadingForm(panko.core.ManualReading.Kind.TEMPERATURE, f.zone, f.evening, {})
        }
    }

    /** Cards that open from "More about this day" on Body and Activity, from the synthetic month. */
    @Test fun bodyDetails() = shot("body-details", Tab.BODY, nav = false) {
        val h = insights.heartState(f.today, 76, false)
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            SignalsCard(h.signals); TensionCard(h.tension, h.tensionLearning); ZonesCard(insights.activityState(f.today, null, null, null).zones)
        }
    }

    /** Strong signs: the states a healthy synthetic month never shows. */
    @Test fun bodySignalsRaised() = shot("body-signals-raised", Tab.BODY, nav = false) {
        val nights = (1..14).map { d -> panko.core.NightSummary(f.today.minusDays(d.toLong()), 0, 27_000, 430, 80, 20, 80, 51 + d % 3, 58) } +
            panko.core.NightSummary(f.today, 0, 27_000, 380, 50, 45, 55, 61, 68)
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
            SignalsCard(panko.core.BodySignals.assess(f.today, nights, 33.8, listOf(33.0, 33.1, 32.9, 33.0, 33.2, 33.0)))
        }
    }

    /** Rest mode suggested on Today, and running. */
    @Test fun restMode() = shot("rest-mode", Tab.TODAY, nav = false) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            panko.app.ui.screens.RestModeCard(panko.app.data.RestCard(false, panko.core.RestMode.Advice.SUGGEST_START,
                "heart-rate variability 34 ms, 18 below your usual 52; breathing rate 16.5 a minute, 2.3 above your usual"), {})
            panko.app.ui.screens.RestModeCard(panko.app.data.RestCard(true, panko.core.RestMode.Advice.NONE, "resting heart rate 58 bpm, 5 above your usual 53"), {})
            panko.app.ui.screens.RestModeCard(panko.app.data.RestCard(true, panko.core.RestMode.Advice.SUGGEST_END, null), {})
        }
    }

    /** Night vitals with dips and an irregular night, cardio fitness with a trend: states the synthetic month doesn't reach. */
    @Test fun vitals() = shot("vitals", Tab.SLEEP, nav = false) {
        val d = insights.sleepState(f.today).night!!
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            panko.app.ui.screens.NightVitalsCard(d.copy(vitals = panko.core.NightVitals.Night(44, 39, 41, 15.8, 94, 88, 3, 14, 15, true), usualHrv = 52, usualBreaths = 14.1))
            panko.app.ui.screens.CardioCard(panko.core.CardioFitness.Result(48.8, 58, 185, 14, 1.6,
                (7 downTo 0).map { f.today.minusDays(7L * it) to 46.4 + (7 - it) * 0.35 }))
            panko.app.ui.screens.CardioCard(null)
        }
    }

    @Test fun activity() = shot("activity", Tab.ACTIVITY) {
        ActivityScreen(insights.activityState(f.today, null, null, null), f.today, f.zone, nudgesOn = true, 480 to 1320, ActivityActions())
    }

    /** The rows that replaced Details: what each tab keeps off its one screen, with a status line for each. */
    @Test fun moreSleepActivity() = shot("more-sleep-activity", Tab.SLEEP, nav = false) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            panko.app.ui.screens.MoreCard("More about this night", panko.app.ui.screens.moreAboutNight(insights.sleepState(f.today), f.today, f.zone), onTrends = {}) {}
            panko.app.ui.screens.MoreCard("More about this day", panko.app.ui.screens.moreAboutDay(insights.activityState(f.today, null, null, null), f.zone, 480 to 1320, true)) {}
        }
    }

    @Test fun moreBody() = shot("more-body", Tab.BODY, nav = false) {
        androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(16.dp)) {
            panko.app.ui.screens.MoreCard("More about this day",
                panko.app.ui.screens.moreAboutBody(f.insights(typedIn = f.typedIn).heartState(f.today, 76, false), f.zone, f.evening, HeartActions()) {}) {}
        }
    }

    @Test fun gestures() = shot("gestures", Tab.GESTURES) { GesturesScreen(f.app, f.live, false, GestureActions(), list(), asTab = true) }

    @Test fun gesturesFirstRun() = shot("gestures-first-run", Tab.GESTURES) {
        GesturesScreen(f.app.copy(gesturesOn = false, calibrated = false), f.live.copy(inputOn = false, pose = null, lastCommand = null), false, GestureActions(), list(), asTab = true)
    }

    @Test fun ring() = shot("ring", Tab.TODAY, nav = false) { RingScreen(f.app, f.live, f.evening, true, RingActions(), list(), battery = insights.heartState(f.today, 76, false).battery) }

    @Test fun ringNoRing() = shot("ring-none", Tab.TODAY, nav = false) {
        RingScreen(f.app.copy(ringName = null, ringAddress = null, user = f.settings.copy(age = null, heightCm = null, weightKg = null)),
            LiveRing(), f.evening, false, RingActions(), list())
    }

    @Test fun ringCharging() = shot("ring-charging", Tab.TODAY, nav = false) {
        RingScreen(f.app, f.live.copy(battery = 64, charging = true), f.evening, true, RingActions(), list(), battery = insights.heartState(f.today, 64, true).battery)
    }
    @Test fun ringCharged() = shot("ring-charged", Tab.TODAY, nav = false) {
        RingScreen(f.app, f.live.copy(battery = 100, docked = true), f.evening, true, RingActions(), list(), battery = insights.heartState(f.today, 100, true).battery)
    }
    /** A firmware update two thirds of the way through: packets, speed graph, the packet stream. */
    @Test fun firmwareSending() = shot("firmware-sending", Tab.TODAY, nav = false) {
        val speed = List(110) { i -> 2600f + 500f * kotlin.math.sin(i / 6.0).toFloat() + (if (i < 8) -2200f + i * 270f else 0f) }
        val recent = List(6) { k -> val n = 1325 + k; panko.app.ring.FirmwareUpdate.Packet(n, (n - 1) * 20,
            List(20) { b -> "%02x".format((n * 31 + b * 17) and 0xFF) }.joinToString(" ")) }
        panko.app.ui.screens.FirmwareScreen(panko.app.ring.FirmwareUpdate(panko.app.ring.FirmwareUpdate.Phase.SENDING, "1.209", "1.211",
            26_500, 39_841, 1_330, 1_993, 2_740f, speed, recent, 0, 22_000, "Sending 1.211"), panko.app.ui.screens.FirmwareActions())
    }

    /** Every byte sent, the ring checking the file: the page says what is happening during the wait. */
    @Test fun firmwareChecking() = shot("firmware-checking", Tab.TODAY, nav = false) {
        val speed = List(55) { i -> 3_900f + 500f * kotlin.math.sin(i / 5.0).toFloat() } + listOf(2_000f, 600f, 100f, 0f, 0f, 0f)
        val recent = List(5) { k -> val n = 2336 + k; panko.app.ring.FirmwareUpdate.Packet(n, (n - 1) * 20, List(20) { "ff" }.joinToString(" ")) } +
            panko.app.ring.FirmwareUpdate.Packet(2341, 46_800, "00")
        panko.app.ui.screens.FirmwareScreen(panko.app.ring.FirmwareUpdate(panko.app.ring.FirmwareUpdate.Phase.CHECKING, "1.219", "1.221",
            46_801, 46_801, 2_341, 2_341, 0f, speed, recent, 0, 14_000, "The ring is checking the image"), panko.app.ui.screens.FirmwareActions())
    }

    @Test fun firmwareFailed() = shot("firmware-failed", Tab.TODAY, nav = false) {
        panko.app.ui.screens.FirmwareScreen(panko.app.ring.FirmwareUpdate(panko.app.ring.FirmwareUpdate.Phase.FAILED, "1.209", "1.211",
            9_600, 39_841, 480, 1_993, 0f, List(40) { 2400f }, emptyList(), 0, 9_000,
            "The link to the ring dropped. Nothing was installed: the ring keeps the firmware it had."),
            panko.app.ui.screens.FirmwareActions(retry = {}))
    }

    @Test fun ringDisconnected() = shot("ring-disconnected", Tab.TODAY, nav = false) { RingScreen(f.app, f.disconnected, f.evening, true, RingActions(), list()) }

    @Test fun settings() = shot("settings", Tab.TODAY, nav = false) { SettingsScreen(f.app, STORED, RingActions(), list(),
        storage = panko.app.data.StorageUse(10_600_000, 40_000, 8_100_000, 2_460_000, 136_921, null), version = "0.2.73") }

    @Test fun calibration() = shot("calibration", Tab.TODAY, nav = false) { CalibrationScreen(emptyFlow(), false, actions = f.app.gestureActions, onDone = {}, onCancel = {}) }

    @Test fun developer() = shot("developer", Tab.TODAY, nav = false) {
        val t = f.evening * 1000
        DeveloperScreen(listOf(
            Db.Packet(t, "rx", "0b4c00000000000000000000000000000000000000"),
            Db.Packet(t - 1000, "tx", "0b00000000000000000000000000000000000000"),
            Db.Packet(t - 5000, "rx", "16a0a8f3e96a0000404040404040404040404040"),
            Db.Packet(t - 6000, "tx", "1601000000000000000000000000000000000000"),
        ), listOf(t to "Sync finished — d0: 38 step, 0 sleep, 412 HR", t - 60_000 to "Automatic heart rate every 5 min (Detailed)"), DeveloperActions(), list())
    }
}
