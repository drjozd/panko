package panko.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import panko.app.ui.theme.Panko

/** The part of the day the backdrop paints. */
enum class DayPhase { MORNING, DAY, EVENING, NIGHT;
    companion object {
        fun of(hour: Int): DayPhase = when (hour) { in 5..10 -> MORNING; in 11..16 -> DAY; in 17..20 -> EVENING; else -> NIGHT }
    }
}

private class Scene(val top: Color, val mid: Color, val disc: Color, val far: Color, val middle: Color, val near: Color)

private fun scene(phase: DayPhase, dark: Boolean): Scene = if (!dark) when (phase) {
    DayPhase.MORNING -> Scene(Color(0xFFF6D8C6), Color(0xFFFBEDE2), Color(0xFFFFD9AE), Color(0xFFE3D6E6), Color(0xFFD4CBE2), Color(0xFFC6C2DD))
    DayPhase.DAY -> Scene(Color(0xFFCDE2EC), Color(0xFFE9F1EF), Color(0xFFFFF1D2), Color(0xFFD6E5D7), Color(0xFFC4DACA), Color(0xFFB2CFBC))
    DayPhase.EVENING -> Scene(Color(0xFFE6C8D7), Color(0xFFF6DFD1), Color(0xFFF7B98D), Color(0xFFDCC7D8), Color(0xFFCBB5CE), Color(0xFFB9A3C3))
    DayPhase.NIGHT -> Scene(Color(0xFFC7CBE8), Color(0xFFE4E4F0), Color(0xFFFFFFFF), Color(0xFFC3C6E1), Color(0xFFB3B7D8), Color(0xFFA3A8CE))
} else when (phase) {
    DayPhase.MORNING -> Scene(Color(0xFF3B2D36), Color(0xFF26201F), Color(0xFFE6A97F), Color(0xFF302834), Color(0xFF2A232E), Color(0xFF241F28))
    DayPhase.DAY -> Scene(Color(0xFF203039), Color(0xFF181D20), Color(0xFFE8D6A6), Color(0xFF21302B), Color(0xFF1C2925), Color(0xFF18211E))
    DayPhase.EVENING -> Scene(Color(0xFF3B2739), Color(0xFF241A1E), Color(0xFFE29C70), Color(0xFF302434), Color(0xFF291E2D), Color(0xFF221926))
    DayPhase.NIGHT -> Scene(Color(0xFF151B36), Color(0xFF13131B), Color(0xFFE9E6F5), Color(0xFF1C2036), Color(0xFF181B2D), Color(0xFF151726))
}

/** Fixed star positions (fractions of the width and height), so the picture is the same on every draw. */
private val STARS = listOf(0.08f to 0.16f, 0.17f to 0.34f, 0.27f to 0.11f, 0.36f to 0.27f, 0.45f to 0.08f, 0.52f to 0.31f,
    0.61f to 0.18f, 0.69f to 0.06f, 0.88f to 0.12f, 0.93f to 0.33f, 0.12f to 0.46f, 0.58f to 0.43f, 0.41f to 0.47f)

/**
 * A quiet landscape behind Today's greeting: a sky that follows the time of day, a soft sun (or moon and stars at
 * night) and three layers of low hills, fading into the page background so the cards sit on it naturally.
 * Drawn, not a photo: nothing to license, sharp at any size, and it follows light and dark mode.
 */
@Composable
fun CalmBackdrop(phase: DayPhase, modifier: Modifier = Modifier) {
    val c = Panko.colors
    val s = scene(phase, c.isDark)
    val page = c.background
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(0f to s.top, 0.55f to s.mid, 1f to page))
        if (phase == DayPhase.NIGHT) for ((x, y) in STARS) drawCircle(s.disc.copy(alpha = if (c.isDark) 0.7f else 0.9f), radius = w * 0.0035f, center = Offset(x * w, y * h))
        // the sun or moon, with a wide soft glow
        val disc = Offset(w * 0.8f, h * 0.5f)   // low on the right: clear of the greeting and the status pill
        val r = w * 0.075f
        drawCircle(Brush.radialGradient(listOf(s.disc.copy(alpha = 0.45f), s.disc.copy(alpha = 0f)), center = disc, radius = r * 3.2f), r * 3.2f, disc)
        drawCircle(s.disc, r, disc)
        hill(w, h, 0.56f, 0.07f, 0.0f, s.far)
        hill(w, h, 0.64f, 0.06f, 0.35f, s.middle)
        hill(w, h, 0.73f, 0.05f, 0.7f, s.near)
        // the last band dissolves into the page, so the first card isn't sitting on a hard edge
        drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.62f to page.copy(alpha = 0f), 1f to page))
    }
}

/** One band of rolling hills: a smooth wave whose crest sits at [crest] of the height. */
private fun DrawScope.hill(w: Float, h: Float, crest: Float, swell: Float, shift: Float, color: Color) {
    val p = Path()
    val y0 = h * crest
    val a = h * swell
    p.moveTo(0f, y0 + a * kotlin.math.sin(shift * 6.28f))
    val steps = 4
    for (i in 1..steps) {
        val x1 = w * (i - 0.5f) / steps
        val x2 = w * i / steps
        val dir = if ((i + (shift * 10).toInt()) % 2 == 0) -1f else 1f
        p.quadraticTo(x1, y0 + dir * a, x2, y0 + a * 0.2f * dir)
    }
    p.lineTo(w, h); p.lineTo(0f, h); p.close()
    drawPath(p, color)
}
