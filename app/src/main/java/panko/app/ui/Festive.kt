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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import panko.app.ui.theme.Panko
import kotlin.math.sin
import kotlin.random.Random

/** A small seasonal surprise: [start] lets it snow for a moment, with a tune on the app's own chime. */
object Festive {
    private val runs = mutableIntStateOf(0)
    val run: Int get() = runs.intValue
    fun start() { runs.intValue++ }
    fun stop() { runs.intValue = 0 }

    /** The first bars of "Jingle Bells" (public domain, 1857) as pitch against the chime's own note, and beats. */
    val TUNE = listOf(1f to 1, 1f to 1, 1f to 2, 1f to 1, 1f to 1, 1f to 2, 1f to 1, 1.189f to 1, 0.794f to 1, 0.891f to 1, 1f to 4)
    const val BEAT_MS = 230L
    const val SNOW_MS = 14_000L
}

private class Flake(val x: Float, val size: Float, val speed: Float, val sway: Float, val phase: Float, val start: Float)

/** Drawn over everything while [Festive] runs; a tap ends it. Nothing is composed otherwise. */
@Composable
fun FestiveOverlay() {
    val run = Festive.run
    if (run == 0) return
    val sfx = rememberSfx()
    var t by remember(run) { mutableFloatStateOf(0f) }
    val flakes = remember(run) {
        val r = Random(run)
        List(110) { Flake(r.nextFloat(), 2f + r.nextFloat() * 5f, 0.07f + r.nextFloat() * 0.12f, 6f + r.nextFloat() * 18f, r.nextFloat() * 6.28f, -r.nextFloat() * 1.2f) }
    }
    LaunchedEffect(run) {
        sfx.awaitLoaded()
        for ((rate, beats) in Festive.TUNE) { sfx.play(Sfx.Sound.CHIME, rate); delay(Festive.BEAT_MS * beats) }
    }
    LaunchedEffect(run) {
        val began = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            t = (now - began) / 1e9f
            if (t * 1000 > Festive.SNOW_MS) { Festive.stop(); break }
        }
    }
    Dialog(onDismissRequest = { Festive.stop() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, indication = null) { Festive.stop() }, contentAlignment = Alignment.Center) {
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
