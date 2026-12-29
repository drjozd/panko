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
 * One colour per meaning: indigo = sleep, pink = heart, orange = steps ([accent]). Everything that isn't one of those
 * is ink on paper, buttons and our own scores ([ready]) included, so a colour always says which measurement it is.
 * Light-mode hues reach at least 3:1 against the page; dark mode uses lighter tints.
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
    /** Our own scores: ink, since a score isn't a measurement. */
    val ready: Color,
    /** Your usual range: a quiet grey. */
    val usual: Color,
    val good: Color,
    val warn: Color,
    val bad: Color,
    /** Text-safe versions of the light-sleep and awake colours (the fills are too pale for text in light mode). */
    val sleepLightText: Color,
    val awakeText: Color,
    /** The main action colour: ink. */
    val primary: Color,
    val onPrimary: Color,
    val isDark: Boolean,
)

val DarkPanko = PankoColors(
    background = Color(0xFF131219), surface = Color(0xFF1D1B26), surfaceRaised = Color(0xFF262433), surfaceSunken = Color(0xFF191822),
    outline = Color(0xFF2F2D3A), text = Color(0xFFF3F2F8), textMuted = Color(0xFFA9A7B8), textFaint = Color(0xFF858396),
    accent = Color(0xFFFF9A45), onAccent = Color(0xFF241205), accentSoft = Color(0xFF3A2614),
    sleep = Color(0xFF8A86FF), sleepDeep = Color(0xFF6F69F0), sleepLight = Color(0xFFB0ACFF), sleepRem = Color(0xFF6CB8F0), awake = Color(0xFFF5C46B),
    heart = Color(0xFFFF5C93), heartSoft = Color(0xFF3B1826), oxygen = Color(0xFF6CC4F0),
    ready = Color(0xFFF3F2F8), usual = Color(0xFF55536A), good = Color(0xFF3DD6B5), warn = Color(0xFFF5C46B), bad = Color(0xFFFF8A73),
    sleepLightText = Color(0xFFB0ACFF), awakeText = Color(0xFFF5C46B),
    primary = Color(0xFFF3F2F8), onPrimary = Color(0xFF131219),
    isDark = true,
)

val LightPanko = PankoColors(
    background = Color(0xFFF2F4F6), surface = Color(0xFFFFFFFF), surfaceRaised = Color(0xFFE3E5EA), surfaceSunken = Color(0xFFE9EBEF),
    outline = Color(0xFFD8DAE0), text = Color(0xFF1B1A22), textMuted = Color(0xFF595866), textFaint = Color(0xFF6E6C7C),
    accent = Color(0xFFDB6500), onAccent = Color(0xFFFFFFFF), accentSoft = Color(0xFFF7E3D1),
    sleep = Color(0xFF4B47C9), sleepDeep = Color(0xFF4B47C9), sleepLight = Color(0xFF8480E8), sleepRem = Color(0xFF3C8FCB), awake = Color(0xFFBF7A12),
    heart = Color(0xFFDB1F64), heartSoft = Color(0xFFF9DCE7), oxygen = Color(0xFF1672A8),
    ready = Color(0xFF1B1A22), usual = Color(0xFFB9BCC8), good = Color(0xFF0B7A66), warn = Color(0xFF855900), bad = Color(0xFFB23A20),
    sleepLightText = Color(0xFF4B47C9), awakeText = Color(0xFF855900),
    primary = Color(0xFF1B1A22), onPrimary = Color(0xFFF2F4F6),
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
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(20.dp),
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
