package panko.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import panko.app.R
import panko.app.ui.Sfx
import panko.app.ui.components.PankoIcon
import panko.app.ui.theme.Panko
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * The first-launch intro, about four seconds: the pink P is sprayed on (shake, psssht, mist), the letters of "anko"
 * pop up one by one with rising pops, then the wordmark bounces, sparkles and chimes, and the tagline fades in.
 * Tap anywhere to skip; the speaker button mutes it.
 *
 * Everything is a function of one clock, [IntroTimeline.LENGTH] seconds long, so a screenshot test can render any
 * frame with [frozenAt].
 */
@Composable
fun IntroAnimation(sfx: Sfx?, onDone: () -> Unit, frozenAt: Float? = null) {
    val done by rememberUpdatedState(onDone)
    val clock = remember { Animatable(frozenAt ?: 0f) }
    var muted by remember { mutableStateOf(sfx?.muted ?: false) }
    if (frozenAt == null) LaunchedEffect(Unit) {
        sfx?.awaitLoaded()
        // the soundtrack runs beside the clock, cue by cue
        launch {
            if (sfx == null) return@launch
            var at = 0f
            for ((cue, sound, rate) in IntroTimeline.cues) {
                delay(((cue - at) * 1000).toLong()); at = cue
                sfx.play(sound, rate)
            }
        }
        clock.animateTo(IntroTimeline.LENGTH, tween((IntroTimeline.LENGTH * 1000).toInt(), easing = LinearEasing))
        done()
    }
    val t = clock.value
    val pink = ImageBitmap.imageResource(R.drawable.logo_pink)
    val ink = ImageBitmap.imageResource(R.drawable.logo_ink)
    val mist = remember { Mist.make() }
    Box(Modifier.fillMaxSize().background(IntroTimeline.BACKGROUND)
        .clickable(remember { MutableInteractionSource() }, indication = null) { if (frozenAt == null) done() }
        .semantics { contentDescription = "Welcome to Panko. Tap to skip." }) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }) {
            drawIntro(t, pink, ink, mist)
        }
        // the tagline, under the wordmark
        val tag = IntroTimeline.ease((t - 2.25f) / 0.6f)
        Text("Your ring, your data.", Modifier.align(Alignment.Center).padding(top = 170.dp)
            .graphicsLayer { alpha = tag; translationY = (1 - tag) * 18.dp.toPx() },
            style = Panko.type.title.copy(fontSize = 19.sp), color = Color(0xFFE9DFE3), textAlign = TextAlign.Center)
        if (sfx != null) Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(12.dp).clip(CircleShape)
            .clickable { muted = !muted; sfx.muted = muted }.padding(12.dp)) {
            PankoIcon(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up, if (muted) "Sound off" else "Sound on",
                tint = Color(0x99FFFFFF), size = 22.dp)
        }
        Text("Tap to skip", Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp)
            .graphicsLayer { alpha = 0.45f * IntroTimeline.ease((t - 0.6f) / 0.5f) },
            style = Panko.type.label, color = Color.White)
    }
}

/** When things happen, in seconds from the start. */
object IntroTimeline {
    const val LENGTH = 4.0f
    val BACKGROUND = Color(0xFF141012)
    val PINK = Color(0xFFFC0A6E)

    const val SPRAY_FROM = 0.28f
    const val SPRAY_TO = 1.05f
    /** The four letters of "anko" land at these times. */
    val LETTERS = floatArrayOf(1.10f, 1.22f, 1.34f, 1.46f)
    const val BOUNCE = 1.72f

    val cues = listOf(
        Triple(0.00f, Sfx.Sound.SPRAY, 1f),
        Triple(LETTERS[0], Sfx.Sound.POP, 1.00f), Triple(LETTERS[1], Sfx.Sound.POP, 1.12f),
        Triple(LETTERS[2], Sfx.Sound.POP, 1.26f), Triple(LETTERS[3], Sfx.Sound.POP, 1.42f),
        Triple(BOUNCE, Sfx.Sound.CHIME, 1f),
    )

    fun ease(x: Float): Float { val c = x.coerceIn(0f, 1f); return 1 - (1 - c) * (1 - c) * (1 - c) }

    /** A springy 0 → 1 with one overshoot, for things that pop. */
    fun pop(x: Float): Float {
        if (x <= 0f) return 0f
        if (x >= 1f) return 1f
        return (1 - exp(-6.5 * x) * cos(2 * PI * 1.15 * x)).toFloat()
    }
}

/** The spray's mist: dots that land around the P as the nozzle passes, then fade. Fixed seed, the same every time. */
private class Mist(val x: FloatArray, val y: FloatArray, val r: FloatArray, val dx: FloatArray, val dy: FloatArray) {
    companion object {
        fun make(n: Int = 90): Mist {
            val rnd = Random(11)
            return Mist(
                FloatArray(n) { (rnd.nextFloat() * 0.36f - 0.03f) }, FloatArray(n) { rnd.nextFloat() * 0.95f },
                FloatArray(n) { 0.003f + rnd.nextFloat() * rnd.nextFloat() * 0.008f },
                FloatArray(n) { (rnd.nextFloat() - 0.5f) * 0.05f }, FloatArray(n) { (rnd.nextFloat() - 0.3f) * 0.04f },
            )
        }
    }
}

// letter columns in logo_ink.png (767 × 328): a, n, k, o
private val LETTER_X = intArrayOf(185, 342, 487, 620, 767)
private const val LOGO_W = 767f
private const val LOGO_H = 328f

private fun DrawScope.drawIntro(t: Float, pink: ImageBitmap, ink: ImageBitmap, mist: Mist) {
    val T = IntroTimeline
    val w = min(size.width * 0.8f, 380.dp.toPx())
    val h = w * LOGO_H / LOGO_W
    val left = (size.width - w) / 2
    val top = (size.height - h) / 2 - 24.dp.toPx()
    val s = w / LOGO_W

    // a soft pink glow behind the wordmark that swells as the chime lands
    val glow = T.ease((t - 0.2f) / 1.2f) * 0.22f + 0.25f * max(0f, 1 - (t - T.BOUNCE) / 1.0f).let { if (t < T.BOUNCE) 0f else it }
    drawCircle(Brush.radialGradient(listOf(T.PINK.copy(alpha = glow), Color.Transparent),
        center = Offset(size.width / 2, top + h / 2), radius = w * 0.85f), radius = w * 0.85f, center = Offset(size.width / 2, top + h / 2))

    // the bounce after the last letter: a squash, then a stretch, settling
    val b = t - T.BOUNCE
    val squash = if (b in 0f..0.6f) (sin(b / 0.6f * 2 * PI) * exp(-b * 4.5) * 0.07).toFloat() else 0f
    withTransform({
        scale(1 + squash, 1 - squash, Offset(size.width / 2, top + h))
    }) {
        // the P: sprayed on from the top, behind a soft-edged mask that moves down
        val p = T.ease((t - T.SPRAY_FROM) / (T.SPRAY_TO - T.SPRAY_FROM))
        if (p > 0f) {
            val front = top + (p * 1.25f - 0.1f) * h
            // its own layer, so the mask cuts only the P and not the glow behind it
            val layer = Rect(0f, 0f, size.width, size.height)
            drawIntoCanvas { it.saveLayer(layer, Paint()) }
            drawImage(pink, srcOffset = IntOffset.Zero, srcSize = IntSize(pink.width, pink.height),
                dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = IntSize(w.toInt(), h.toInt()))
            // keep what is above the nozzle, fade the band at it, drop the rest
            drawRect(Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent, startY = front - h * 0.18f, endY = front),
                topLeft = Offset(0f, 0f), size = Size(size.width, size.height), blendMode = BlendMode.DstIn)
            drawIntoCanvas { it.restore() }
            // mist: each dot appears as the nozzle passes its height, drifts outward and fades
            for (i in mist.x.indices) {
                val my = top + mist.y[i] * h
                if (my > front) continue
                // seconds since the nozzle passed this dot (the sweep is near enough linear for this)
                val passedAt = T.SPRAY_FROM + (mist.y[i] + 0.1f) / 1.25f * (T.SPRAY_TO - T.SPRAY_FROM) * 0.6f
                val age = (t - passedAt).coerceAtLeast(0f)
                val a = (1 - age / 0.7f).coerceIn(0f, 1f) * 0.8f
                if (a <= 0f) continue
                drawCircle(T.PINK.copy(alpha = a), radius = mist.r[i] * w,
                    center = Offset(left + (mist.x[i] + mist.dx[i] * age * 2) * w, my + mist.dy[i] * age * 2 * w))
            }
        }
        // "anko": each letter pops up from below with an overshoot; once all have landed, the image is drawn whole
        if (t >= T.LETTERS[3] + 0.6f) {
            drawImage(ink, srcOffset = IntOffset.Zero, srcSize = IntSize(ink.width, ink.height),
                dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = IntSize(w.toInt(), h.toInt()))
        } else for (i in 0 until 4) {
            val k = T.pop((t - T.LETTERS[i]) / 0.55f)
            if (k <= 0f) continue
            val x0 = LETTER_X[i] * s
            val x1 = LETTER_X[i + 1] * s
            val pivot = Offset(left + (x0 + x1) / 2, top + h * 0.72f)
            withTransform({
                translate(0f, (1 - k) * h * 0.35f)
                scale(k, k, pivot)
            }) {
                clipRect(left + x0, top - h, left + x1, top + 2 * h) {
                    drawImage(ink, srcOffset = IntOffset.Zero, srcSize = IntSize(ink.width, ink.height),
                        dstOffset = IntOffset(left.toInt(), top.toInt()), dstSize = IntSize(w.toInt(), h.toInt()),
                        alpha = k.coerceIn(0f, 1f))
                }
            }
        }
    }

    // sparkles: little four-point stars that twinkle around the wordmark after the chime
    if (t > T.BOUNCE) {
        val spots = listOf(0.05f to -0.12f, 0.42f to -0.18f, 0.97f to -0.04f, 1.03f to 0.62f, 0.6f to 1.12f, -0.04f to 0.9f, 0.33f to 1.08f)
        spots.forEachIndexed { i, (fx, fy) ->
            val local = t - T.BOUNCE - i * 0.09f
            if (local <= 0f) return@forEachIndexed
            val life = (sin(local / 1.1f * PI).toFloat()).coerceAtLeast(0f) * if (local > 1.1f) 0f else 1f
            val tw = life * (0.75f + 0.25f * sin(local * 18f))
            if (tw > 0f) sparkle(Offset(left + fx * w, top + fy * h), (if (i % 2 == 0) 10.dp else 7.dp).toPx() * tw,
                if (i % 3 == 0) Color.White else T.PINK, tw)
        }
    }
}

private fun DrawScope.sparkle(c: Offset, r: Float, color: Color, alpha: Float) {
    val k = r * 0.22f
    val path = Path().apply {
        moveTo(c.x, c.y - r); quadraticTo(c.x + k * 0.3f, c.y - k * 0.3f, c.x + r, c.y)
        quadraticTo(c.x + k * 0.3f, c.y + k * 0.3f, c.x, c.y + r); quadraticTo(c.x - k * 0.3f, c.y + k * 0.3f, c.x - r, c.y)
        quadraticTo(c.x - k * 0.3f, c.y - k * 0.3f, c.x, c.y - r); close()
    }
    drawPath(path, color.copy(alpha = alpha.coerceIn(0f, 1f)))
}
