package panko.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/**
 * Panko's palette, built on the logo: hot pink (#FC0A6E) as the one brand colour (main buttons and the heart),
 * warm ink and paper neutrals with a faint pink undertone, and one fixed colour per kind of data around the pink on
 * the colour wheel: jade = readiness, violet = sleep, tangerine = activity (the old "accent"), sky = oxygen.
 * Light-mode hues are darkened to at least 3:1 against the page; dark mode uses lighter tints.
 */
@Immutable
data class PankoColors(
    val background: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val surfaceSunken: Color,
    val outline: Color,
    val text: Color,
    val textMuted: Color,
    val textFaint: Color,
    val accent: Color,
    val onAccent: Color,
    val accentSoft: Color,
    val sleep: Color,
    val sleepDeep: Color,
    val sleepLight: Color,
    /** REM, estimated: a cooler tone than the sleep purples. */
    val sleepRem: Color,
    val awake: Color,
    val heart: Color,
    val heartSoft: Color,
    val oxygen: Color,
    val ready: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    /** Text-safe versions of the light-sleep and awake colours (the fills are too pale for text in light mode). */
    val sleepLightText: Color,
    val awakeText: Color,
    /** The main action colour: the logo's pink. */
    val primary: Color,
    val onPrimary: Color,
    val isDark: Boolean,
)

val DarkPanko = PankoColors(
    background = Color(0xFF141012), surface = Color(0xFF1E191C), surfaceRaised = Color(0xFF292226), surfaceSunken = Color(0xFF181316),
    outline = Color(0xFF3A3236), text = Color(0xFFFBF6F3), textMuted = Color(0xFFADA2A7), textFaint = Color(0xFF80767B),
    accent = Color(0xFFFFA05C), onAccent = Color(0xFF241205), accentSoft = Color(0xFF3A2614),
    sleep = Color(0xFF9C97FF), sleepDeep = Color(0xFF7A74F5), sleepLight = Color(0xFFC3C0FF), sleepRem = Color(0xFF6CB8F0), awake = Color(0xFFF5C46B),
    heart = Color(0xFFFF4D8D), heartSoft = Color(0xFF3B1826), oxygen = Color(0xFF6CC4F0),
    ready = Color(0xFF3DD6B5), good = Color(0xFF3DD6B5), warn = Color(0xFFF5C46B), bad = Color(0xFFFF8A73),
    sleepLightText = Color(0xFFC3C0FF), awakeText = Color(0xFFF5C46B),
    primary = Color(0xFFFF6FA5), onPrimary = Color(0xFF161214),
    isDark = true,
)

val LightPanko = PankoColors(
    background = Color(0xFFFBF6F3), surface = Color(0xFFFFFFFF), surfaceRaised = Color(0xFFF5EDEC), surfaceSunken = Color(0xFFF0E7E6),
    outline = Color(0xFFEADFDF), text = Color(0xFF161214), textMuted = Color(0xFF675B60), textFaint = Color(0xFF85797E),
    accent = Color(0xFFD46500), onAccent = Color(0xFFFFFFFF), accentSoft = Color(0xFFFCE8D6),
    sleep = Color(0xFF5A54E0), sleepDeep = Color(0xFF4842C9), sleepLight = Color(0xFF8C87F2), sleepRem = Color(0xFF1C7FC0), awake = Color(0xFFBF8420),
    heart = Color(0xFFE0045F), heartSoft = Color(0xFFFFE2EC), oxygen = Color(0xFF1672A8),
    ready = Color(0xFF0C9A80), good = Color(0xFF0C9A80), warn = Color(0xFF8C5F05), bad = Color(0xFFB23A20),
    sleepLightText = Color(0xFF5A54E0), awakeText = Color(0xFF8C5F05),
    primary = Color(0xFFD6005C), onPrimary = Color(0xFFFFFFFF),
    isDark = false,
)

val LocalPanko = staticCompositionLocalOf { DarkPanko }

/** Shorthand used everywhere: `Panko.colors.heart`, `Panko.type.number`. */
object Panko {
    val colors: PankoColors @Composable get() = LocalPanko.current
    val type: PankoType @Composable get() = LocalPankoType.current
}

private val PankoShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun PankoTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val c = if (dark) DarkPanko else LightPanko
    val scheme = if (dark) darkColorScheme(
        primary = c.primary, onPrimary = c.onPrimary, primaryContainer = c.surfaceRaised, onPrimaryContainer = c.text,
        secondary = c.sleep, tertiary = c.heart, background = c.background, onBackground = c.text,
        surface = c.surface, onSurface = c.text, surfaceVariant = c.surfaceRaised, onSurfaceVariant = c.textMuted,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceRaised, surfaceContainerHighest = c.surfaceRaised,
        surfaceContainerLow = c.surface, surfaceContainerLowest = c.background,
        outline = c.outline, outlineVariant = c.outline, error = c.bad,
    ) else lightColorScheme(
        primary = c.primary, onPrimary = c.onPrimary, primaryContainer = c.surfaceRaised, onPrimaryContainer = c.text,
        secondary = c.sleep, tertiary = c.heart, background = c.background, onBackground = c.text,
        surface = c.surface, onSurface = c.text, surfaceVariant = c.surfaceRaised, onSurfaceVariant = c.textMuted,
        surfaceContainer = c.surface, surfaceContainerHigh = c.surfaceRaised, surfaceContainerHighest = c.surfaceRaised,
        surfaceContainerLow = c.surface, surfaceContainerLowest = c.background,
        outline = c.outline, outlineVariant = c.outline, error = c.bad,
    )
    CompositionLocalProvider(LocalPanko provides c, LocalPankoType provides PankoTypeDefault) {
        MaterialTheme(colorScheme = scheme, typography = materialTypography(), shapes = PankoShapes, content = content)
    }
}
