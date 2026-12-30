package panko.app

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import panko.app.ui.Festive
import panko.app.ui.FireworksScene
import panko.app.ui.theme.PankoTheme
import java.time.LocalDate

class FestiveTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "android:Theme.Material.Light.NoActionBar", maxPercentDifference = 0.5)

    @Test fun fireworksAroundNewYearSnowOtherwise() {
        assertEquals(Festive.Kind.SNOW, Festive.kindOn(LocalDate.of(2026, 12, 25)))
        assertEquals(Festive.Kind.SNOW, Festive.kindOn(LocalDate.of(2026, 12, 26)))
        assertEquals(Festive.Kind.FIREWORKS, Festive.kindOn(LocalDate.of(2026, 12, 27)))
        assertEquals(Festive.Kind.FIREWORKS, Festive.kindOn(LocalDate.of(2026, 12, 31)))
        assertEquals(Festive.Kind.FIREWORKS, Festive.kindOn(LocalDate.of(2027, 1, 7)))
        assertEquals(Festive.Kind.SNOW, Festive.kindOn(LocalDate.of(2027, 1, 8)))
        assertEquals(Festive.Kind.SNOW, Festive.kindOn(LocalDate.of(2027, 7, 1)))
    }

    @Test fun theYearBeingWelcomed() {
        assertEquals(2027, Festive.newYear(LocalDate.of(2026, 12, 31)))
        assertEquals(2027, Festive.newYear(LocalDate.of(2027, 1, 1)))
    }

    @Test fun fireworks() = paparazzi.snapshot("fireworks") { PankoTheme(dark = false) { FireworksScene(run = 1, t = 3.6f, year = 2027) } }
}
