package panko.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import panko.app.R

/** Funnel Sans for reading and Funnel Display for headings and numbers; both free (OFL). */
val AppFont = FontFamily(
    Font(R.font.funnel_sans_400, FontWeight.Normal),
    Font(R.font.funnel_sans_500, FontWeight.Medium),
    Font(R.font.funnel_sans_600, FontWeight.SemiBold),
    Font(R.font.funnel_sans_700, FontWeight.Bold),
)

val Heading = FontFamily(
    Font(R.font.funnel_display_500, FontWeight.Medium),
    Font(R.font.funnel_display_600, FontWeight.SemiBold),
    Font(R.font.funnel_display_700, FontWeight.Bold),
)

/** Formulas, and nothing else. */
val Mono = FontFamily(Font(R.font.spline_sans_mono_400, FontWeight.Normal))

/**
 * The whole type scale. Numbers use tabular figures so values don't jitter as they update.
 */
@Immutable
data class PankoType(
    /** The hero number on a screen (a step count, a duration). */
    val display: TextStyle,
    /** Screen titles. */
    val headline: TextStyle,
    /** Card titles. */
    val title: TextStyle,
    /** A medium number inside a card. */
    val number: TextStyle,
    /** A small number in a stat tile. */
    val numberSmall: TextStyle,
    val body: TextStyle,
    val bodyStrong: TextStyle,
    val label: TextStyle,
    val caption: TextStyle,
    /** Small caps-style section labels. */
    val overline: TextStyle,
    /** How a number is worked out, written as a formula. */
    val formula: TextStyle,
)

private const val TNUM = "tnum"

val PankoTypeDefault = PankoType(
    display = TextStyle(fontFamily = Heading, fontWeight = FontWeight.SemiBold, fontSize = 44.sp, lineHeight = 48.sp, letterSpacing = (-0.02).em, fontFeatureSettings = TNUM),
    headline = TextStyle(fontFamily = Heading, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 34.sp, letterSpacing = (-0.015).em),
    title = TextStyle(fontFamily = Heading, fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 25.sp, letterSpacing = (-0.01).em),
    number = TextStyle(fontFamily = Heading, fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 30.sp, letterSpacing = (-0.01).em, fontFeatureSettings = TNUM),
    numberSmall = TextStyle(fontFamily = Heading, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 22.sp, fontFeatureSettings = TNUM),
    body = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 23.sp),
    bodyStrong = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 23.sp),
    label = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 19.sp),
    caption = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 19.sp, fontFeatureSettings = TNUM),
    overline = TextStyle(fontFamily = AppFont, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 0.08.em),
    formula = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp),
)

val LocalPankoType = staticCompositionLocalOf { PankoTypeDefault }

/** Material components (buttons, dialogs, sheets) pick up the same families. */
fun materialTypography(): Typography {
    val t = PankoTypeDefault
    return Typography(
        displayLarge = t.display, displayMedium = t.display, displaySmall = t.number,
        headlineLarge = t.headline, headlineMedium = t.headline, headlineSmall = t.title.copy(fontSize = 22.sp, lineHeight = 28.sp),
        titleLarge = t.title.copy(fontSize = 20.sp, lineHeight = 26.sp), titleMedium = t.title, titleSmall = t.bodyStrong,
        bodyLarge = t.body, bodyMedium = t.body.copy(fontSize = 14.sp, lineHeight = 20.sp), bodySmall = t.caption,
        labelLarge = t.bodyStrong.copy(fontSize = 14.sp), labelMedium = t.label, labelSmall = t.overline,
    )
}
