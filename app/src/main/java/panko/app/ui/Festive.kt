package panko.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import panko.app.ui.theme.Panko
import java.time.LocalDate
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * A small seasonal surprise: [start] lets it snow for a moment, or sets off fireworks around New Year, with a tune on
 * the app's own chime.
 */
object Festive {
    enum class Kind { SNOW, FIREWORKS }

    private val runs = mutableIntStateOf(0)
    val run: Int get() = runs.intValue
    var kind = Kind.SNOW
        private set
    fun start(today: LocalDate = LocalDate.now()) { kind = kindOn(today); runs.intValue++ }
    fun stop() { runs.intValue = 0 }

    /** Fireworks from 27 December to 7 January, snow for the rest of the year. */
    fun kindOn(day: LocalDate): Kind =
        if ((day.monthValue == 12 && day.dayOfMonth >= 27) || (day.monthValue == 1 && day.dayOfMonth <= 7)) Kind.FIREWORKS else Kind.SNOW

    /** The year being welcomed: the one about to start in December, the one that just started in January. */
    fun newYear(day: LocalDate): Int = if (day.monthValue == 12) day.year + 1 else day.year

    /** The first bars of "Jingle Bells" (public domain, 1857) as pitch against the chime's own note, and beats. */
    val TUNE = listOf(1f to 1, 1f to 1, 1f to 2, 1f to 1, 1f to 1, 1f to 2, 1f to 1, 1.189f to 1, 0.794f to 1, 0.891f to 1, 1f to 4)
    const val BEAT_MS = 230L
    const val SNOW_MS = 14_000L

    /** The first line of "Auld Lang Syne" (traditional, 18th century), the same way, in half beats. */
    val NEW_YEAR_TUNE = listOf(0.749f to 2, 1f to 3, 1f to 1, 1f to 2, 1.26f to 2, 1.122f to 3, 1f to 1, 1.122f to 2, 1.26f to 2,
        1f to 3, 1f to 1, 1.26f to 2, 1.498f to 2, 1.682f to 6)
    const val HALF_BEAT_MS = 210L
    const val FIREWORKS_MS = 12_000L
}

private class Flake(val x: Float, val size: Float, val speed: Float, val sway: Float, val phase: Float, val start: Float)

/** One rocket: where it bursts (as a share of the screen), when it leaves the ground, its colour and its sparks. */
private class Shell(val x: Float, val y: Float, val launch: Float, val colour: Int, val reach: Float, val angles: FloatArray, val speeds: FloatArray)

private const val RISE_S = 0.8f
private const val BURN_S = 1.9f
private const val EVERY_S = 0.55f

private fun shells(seed: Int): List<Shell> {
    val r = Random(seed)
    return List((Festive.FIREWORKS_MS / 1000f / EVERY_S).toInt()) { i ->
        val n = 44
        Shell(0.12f + r.nextFloat() * 0.76f, 0.12f + r.nextFloat() * 0.34f, i * EVERY_S - r.nextFloat() * 0.25f, i % 5, 0.16f + r.nextFloat() * 0.12f,
            FloatArray(n) { it * 6.2832f / n + r.nextFloat() * 0.12f }, FloatArray(n) { if (it % 2 == 0) 1f else 0.55f + r.nextFloat() * 0.25f })
    }
}

/** The fireworks at [t] seconds: each rocket climbs as a streak, then its sparks fly out, slow, sink and fade. */
private fun DrawScope.fireworks(shells: List<Shell>, colours: List<Color>, t: Float, fade: Float) {
    for (s in shells) {
        val age = t - s.launch
        if (age < 0f || age > RISE_S + BURN_S) continue
        val c = colours[s.colour]
        val top = Offset(s.x * size.width, s.y * size.height)
        if (age < RISE_S) {
            val k = age / RISE_S
            val eased = 1f - (1f - k) * (1f - k)
            val y = size.height + (top.y - size.height) * eased
            drawLine(c.copy(alpha = 0.8f * fade), Offset(top.x, y + 26f * density * (1f - k)), Offset(top.x, y), 2.2f * density, StrokeCap.Round)
            continue
        }
        val k = (age - RISE_S) / BURN_S
        val out = 1f - (1f - k) * (1f - k) * (1f - k)
        val alpha = ((1f - k) * 1.4f).coerceAtMost(1f) * fade
        val reach = s.reach * size.width
        val sink = 46f * density * k * k
        for (i in s.angles.indices) {
            val d = reach * out * s.speeds[i]
            val at = Offset(top.x + cos(s.angles[i]) * d, top.y + sin(s.angles[i]) * d + sink)
            val tail = Offset(top.x + cos(s.angles[i]) * d * 0.86f, top.y + sin(s.angles[i]) * d * 0.86f + sink * 0.8f)
            drawLine(c.copy(alpha = alpha * 0.55f), tail, at, 1.6f * density, StrokeCap.Round)
            drawCircle(c.copy(alpha = alpha), 1.9f * density, at)
        }
        if (k < 0.12f) drawCircle(Color.White.copy(alpha = (1f - k / 0.12f) * 0.8f * fade), 10f * density * (1f + k * 6f), top)
    }
}

/** The fireworks with their card, at one moment. Apart from the overlay so a test can draw one still frame. */
@Composable
fun FireworksScene(run: Int, t: Float, year: Int) {
    val shells = remember(run) { shells(run) }
    val colours = listOf(Panko.colors.heart, Color(0xFFFFC857), Color(0xFF8FA2FF), Color(0xFFFF8A3D), Color.White)
    val fade = ((Festive.FIREWORKS_MS / 1000f - t) / 2f).coerceIn(0f, 1f)
    Box(Modifier.fillMaxSize().background(Color(0xFF070B1A).copy(alpha = 0.82f * fade)), contentAlignment = Alignment.BottomCenter) {
        Canvas(Modifier.fillMaxSize()) { fireworks(shells, colours, t, fade) }
        Column(Modifier.padding(start = 36.dp, end = 36.dp, bottom = 96.dp).background(Panko.colors.surface, RoundedCornerShape(24.dp)).padding(horizontal = 28.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("\uD83C\uDF86", style = Panko.type.headline)
            Text("Happy New Year", style = Panko.type.headline, color = Panko.colors.text, modifier = Modifier.padding(top = 6.dp))
            Text("You found it. Here's to $year, one good day at a time.", style = Panko.type.body, color = Panko.colors.textMuted,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

/** The moment shown when animations are off: snow well down the screen, the first shells open. */
private const val STILL_S = 3.6f

/** Drawn over everything while [Festive] runs; a tap ends it. Nothing is composed otherwise. */
@Composable
fun FestiveOverlay() {
    val run = Festive.run
    if (run == 0) return
    val fireworks = Festive.kind == Festive.Kind.FIREWORKS
    val lasts = if (fireworks) Festive.FIREWORKS_MS else Festive.SNOW_MS
    val year = remember(run) { Festive.newYear(LocalDate.now()) }
    val sfx = rememberSfx()
    val moving = panko.app.ui.components.animationsOn()
    // with animations off it is one still picture, until a tap or the usual time
    var t by remember(run) { mutableFloatStateOf(if (moving) 0f else STILL_S) }
    val flakes = remember(run) {
        val r = Random(run)
        List(110) { Flake(r.nextFloat(), 2f + r.nextFloat() * 5f, 0.07f + r.nextFloat() * 0.12f, 6f + r.nextFloat() * 18f, r.nextFloat() * 6.28f, -r.nextFloat() * 1.2f) }
    }
    LaunchedEffect(run) {
        sfx.awaitLoaded()
        if (fireworks) for ((rate, halves) in Festive.NEW_YEAR_TUNE) { sfx.play(Sfx.Sound.CHIME, rate); delay(Festive.HALF_BEAT_MS * halves) }
        else for ((rate, beats) in Festive.TUNE) { sfx.play(Sfx.Sound.CHIME, rate); delay(Festive.BEAT_MS * beats) }
    }
    LaunchedEffect(run) {
        if (!moving) { delay(lasts.toLong()); Festive.stop(); return@LaunchedEffect }
        val began = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            t = (now - began) / 1e9f
            if (t * 1000 > lasts) { Festive.stop(); break }
        }
    }
    Dialog(onDismissRequest = { Festive.stop() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null) { Festive.stop() }, contentAlignment = Alignment.Center) {
            if (fireworks) FireworksScene(run, t, year) else SnowScene(flakes, t)
        }
    }
}

@Composable
private fun SnowScene(flakes: List<Flake>, t: Float) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        run {
            Canvas(Modifier.fillMaxSize()) {
                val fade = ((Festive.SNOW_MS / 1000f - t) / 2f).coerceIn(0f, 1f)
                for (f in flakes) {
                    val y = ((f.start + t * f.speed) % 1.15f) * size.height
                    if (y < 0f) continue
                    val x = f.x * size.width + sin(t * 1.3f + f.phase) * f.sway * density
                    drawCircle(Color.White.copy(alpha = (0.55f + 0.4f * sin(f.phase + t).coerceAtLeast(0f)).coerceAtMost(0.95f) * fade), f.size * density / 2f, Offset(x, y))
                }
            }
            Column(Modifier.background(Panko.colors.surface, RoundedCornerShape(24.dp)).padding(horizontal = 28.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("\uD83C\uDF84", style = Panko.type.headline)
                Text("Merry Christmas", style = Panko.type.headline, color = Panko.colors.text, modifier = Modifier.padding(top = 6.dp))
                Text("You found it. Take the day off: your ring will keep count.", style = Panko.type.body, color = Panko.colors.textMuted,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
