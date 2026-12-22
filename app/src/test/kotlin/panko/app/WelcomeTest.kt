package panko.app

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.NightMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import panko.app.data.UserSettings
import panko.app.ring.RingScanner
import panko.app.ui.screens.Grant
import panko.app.ui.screens.IntroAnimation
import panko.app.ui.screens.RingLink
import panko.app.ui.screens.SetupActions
import panko.app.ui.screens.SetupState
import panko.app.ui.screens.SetupStep
import panko.app.ui.screens.SetupWizard
import panko.app.ui.theme.PankoTheme

/** The first-run intro (a few frames of it) and every page of the setup wizard, light and dark. */
@RunWith(Parameterized::class)
class WelcomeTest(private val variant: String) {
    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun variants() = listOf("light", "dark")
    }

    private val dark = variant == "dark"

    @get:Rule
    val paparazzi = Paparazzi(
        deviceConfig = DeviceConfig.PIXEL_6.copy(nightMode = if (dark) NightMode.NIGHT else NightMode.NOTNIGHT),
        theme = "android:Theme.Material.Light.NoActionBar",
        maxPercentDifference = 0.5,
    )

    private val ring = RingScanner.Found("C3:5A:10:7E:21:9B", "Panko Ring", "nearby · -58 dBm", true)

    private fun wizard(name: String, s: SetupState) = paparazzi.snapshot(name) {
        PankoTheme(dark = dark) { SetupWizard(s, SetupActions(), confettiAt = 0.55f) }
    }

    /** The intro looks the same on both themes, so only the dark run records it. */
    private fun intro(name: String, at: Float) {
        org.junit.Assume.assumeTrue(dark)
        paparazzi.snapshot(name) { PankoTheme(dark) { IntroAnimation(null, {}, frozenAt = at) } }
    }

    @Test fun introSpray() = intro("intro-spray", 0.75f)
    @Test fun introLetters() = intro("intro-letters", 1.38f)
    @Test fun introDone() = intro("intro-done", 2.9f)

    @Test fun welcome() = wizard("setup-welcome", SetupState())
    @Test fun permissions() = wizard("setup-permissions", SetupState(SetupStep.PERMISSIONS))
    @Test fun permissionsBlocked() = wizard("setup-permissions-blocked",
        SetupState(SetupStep.PERMISSIONS, bluetooth = Grant.BLOCKED, notifications = Grant.ALLOWED))
    @Test fun ringScanning() = wizard("setup-ring-scanning", SetupState(SetupStep.RING, bluetooth = Grant.ALLOWED,
        scan = RingScanner.State(scanning = true, found = listOf(ring), seenTotal = 7)))
    /** Three rings in one car: factory rings say their size and colour, one already on Panko's firmware only its name. */
    @Test fun ringSeveral() = wizard("setup-ring-several", SetupState(SetupStep.RING, bluetooth = Grant.ALLOWED,
        scan = RingScanner.State(scanning = true, seenTotal = 11, found = listOf(
            RingScanner.Found("02:00:00:00:00:01", "Anko43721207", "right here · -44 dBm", true),
            RingScanner.Found("02:00:00:00:00:02", "Anko43796311", "close · -61 dBm", true),
            RingScanner.Found("02:00:00:00:00:03", "Anko43796298", "nearby · -72 dBm", true),
            ring))))
    @Test fun ringNone() = wizard("setup-ring-none", SetupState(SetupStep.RING, bluetooth = Grant.ALLOWED,
        scan = RingScanner.State(scanning = false, seenTotal = 5)))
    @Test fun ringConnected() = wizard("setup-ring-connected", SetupState(SetupStep.RING, bluetooth = Grant.ALLOWED,
        chosen = ring, link = RingLink.CONNECTED, battery = 82))
    @Test fun profile() = wizard("setup-profile", SetupState(SetupStep.PROFILE))
    @Test fun extras() = wizard("setup-extras", SetupState(SetupStep.EXTRAS, healthConnect = true))
    @Test fun done() = wizard("setup-done", SetupState(SetupStep.DONE, chosen = ring, user = UserSettings(name = "Sam")))
}
