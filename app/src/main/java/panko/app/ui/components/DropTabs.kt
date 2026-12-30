package panko.app.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import panko.app.ui.theme.Panko
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private const val OPEN_S = 0.5f
private const val CLOSE_S = 0.4f

/** A page on its way out of the ring ([opening]) or back into it, at [from] in this box. */
private class Drop<T>(val tab: T, val opening: Boolean, val from: Offset)

/** How big the drop is at [p] (0 closed, 1 open): the page shows within [inner], its colour runs from there to [outer]. */
internal class DropShape(val inner: Float, val outer: Float, val wobble: Float)

internal fun dropShape(p: Float, far: Float, unit: Float): DropShape {
    val e = p * p * (3 - 2 * p)
    val outer = 14 * unit * min(1f, p * 8) + far * e.pow(1.25f)
    val rim = (12 + 40 * sin(PI.toFloat() * min(1f, e * 1.15f))) * unit * min(1f, p * 6)
    return DropShape(max(0f, outer - rim * 1.35f), outer, (2 + 13 * sin(PI.toFloat() * e)) * unit)
}

/** From [from] to the farthest corner of [size], and a bit more for the waves: a drop this big covers everything. */
internal fun reach(from: Offset, size: Size, unit: Float): Float =
    hypot(max(from.x, size.width - from.x), max(from.y, size.height - from.y)) + 110 * unit

private fun Path.blob(o: Offset, r: Float, wobble: Float, time: Float, seed: Float) {
    val n = 72
    // a small drop is nearly round
    val w = min(wobble, max(0f, r) * 0.09f)
    for (i in 0 until n) {
        val a = i * 2 * PI.toFloat() / n
        val d = max(0f, r + w * (sin(3 * a + time * 5 + seed) + 0.7f * sin(5 * a - time * 6.5f + seed) + 0.4f * sin(8 * a + time * 8)))
        val x = o.x + d * cos(a); val y = o.y + d * sin(a)
        if (i == 0) moveTo(x, y) else lineTo(x, y)
    }
    close()
}

/**
 * The tabs as pages that live in the ring: a page opens as a drop growing out of its own colour ([partOf]) and falls
 * back into it, and between two pages the ring comes into view. [isRing] marks the ring's own tab. A tab that isn't on
 * the ring opens from its place in the bar, [dock] (0..1 from the left).
 *
 * The pages on the ring are built once, while nothing else happens, and then kept: a page that is built during a
 * flight stops it. [content] is told whether its page is on show; one that isn't should read nothing that changes.
 */
@Composable
fun <T : Any> DropTabs(tab: T, all: List<T>, stage: RingStage, isRing: (T) -> Boolean, partOf: (T) -> LoopPart?, dock: (T) -> Float,
                       content: @Composable (tab: T, shown: Boolean) -> Unit) {
    val c = Panko.colors
    val moving by rememberUpdatedState(animationsOn())
    val ring = remember { all.first(isRing) }
    val kept = remember { mutableStateListOf(tab) }
    var at by remember { mutableStateOf(tab) }
    var drop by remember { mutableStateOf<Drop<T>?>(null) }
    var p by remember { mutableFloatStateOf(0f) }
    var time by remember { mutableFloatStateOf(0f) }
    var size by remember { mutableStateOf(Size.Zero) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val saved = rememberSaveableStateHolder()
    val goal by rememberUpdatedState(tab)

    LaunchedEffect(Unit) {
        suspend fun fly(t: T, opening: Boolean) {
            val part = partOf(t)
            val spot = part?.let(stage::spot)?.minus(origin) ?: Offset(size.width * dock(t), size.height)
            // the ring may be scrolled out of sight: the page still opens from the edge nearest to it
            val from = Offset(spot.x.coerceIn(0f, size.width), spot.y.coerceIn(0f, size.height))
            stage.flying = true
            p = if (opening) 0f else 1f
            drop = Drop(t, opening, from)
            if (opening && part != null) stage.water.splash(part, 0.5f, 1.2f)
            // whatever still has to be built is built before the clock starts, not during the flight
            repeat(2) { withFrameNanos { } }
            var last = 0L
            var q = 0f
            while (q < 1f) withFrameNanos { now ->
                val dt = if (last == 0L) 0f else min((now - last) / 1e9f, 1f / 30)
                last = now; time += dt
                q = min(1f, q + dt / (if (opening) OPEN_S else CLOSE_S))
                p = if (opening) q else 1f - q
            }
            at = if (opening) t else ring
            drop = null
            stage.flying = false
            stage.touched = null
            if (!opening && part != null) stage.water.splash(part, stage.middle(part), 2.2f)
        }
        snapshotFlow { goal }.conflate().collect { to ->
            if (to == at) return@collect
            if (to !in kept) kept += to
            if (!moving) { at = to; return@collect }
            if (!isRing(at)) { if (ring !in kept) kept += ring; fly(at, opening = false) }
            if (!isRing(to)) fly(to, opening = true)
        }
    }
    LaunchedEffect(Unit) {
        delay(1200)
        for (t in all) if ((isRing(t) || partOf(t) != null) && t !in kept) { snapshotFlow { drop == null }.first { it }; kept += t; delay(250) }
    }
    // a page that isn't on the ring may do things while it is there, so it goes when you leave it
    LaunchedEffect(at) { kept.removeAll { it != at && it != goal && !isRing(it) && partOf(it) == null } }

    Box(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot(); size = Size(it.size.width.toFloat(), it.size.height.toFloat()) }) {
        val d = drop
        for (t in all) if (t in kept) key(t) {
            val top = d?.tab == t
            val shown = top || if (d != null) isRing(t) else t == at
            val shape = remember { Path() }
            val rim = remember { Path() }
            val colour = when (partOf(t)) { LoopPart.SLEEP -> c.sleep; LoopPart.HEART -> c.heart; LoopPart.STEPS -> c.accent; null -> c.text }
            Box(Modifier.fillMaxSize().zIndex(if (top) 1f else 0f)
                .layout { m, k -> val page = m.measure(k); layout(page.width, page.height) { if (shown) page.place(0, 0) } }
                .then(when {
                    d == null || !shown -> Modifier
                    top -> Modifier.drop(d.from, stage, { p }, { time }, colour, c.background, shape, rim)
                    // the ring leans towards the drop: the camera going in, and coming back out
                    else -> Modifier.graphicsLayer {
                        val e = p.let { it * it * (3 - 2 * it) }
                        scaleX = 1 + 0.5f * e; scaleY = scaleX
                        if (size.width > 0) transformOrigin = TransformOrigin(d.from.x / size.width, d.from.y / size.height)
                    }
                })) { Page(t, shown, saved, content) }
        }
        if (d != null) Box(Modifier.fillMaxSize().zIndex(2f).pointerInput(Unit) {
            // nothing on either page can be tapped mid-flight
            awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
        })
    }
}

/** Keeps a hidden page exactly as it was last shown: it isn't worked out again until it comes back. */
@Composable
private fun <T : Any> Page(tab: T, shown: Boolean, saved: SaveableStateHolder, content: @Composable (T, Boolean) -> Unit) {
    val held = remember { arrayOf(content) }
    if (shown) held[0] = content
    CompositionLocalProvider(LocalPageShown provides shown) { saved.SaveableStateProvider(tab.toString()) { held[0](tab, shown) } }
}

/** [read]'s value while [shown], and the last one after that, without following it: see [DropTabs]. */
@Composable
fun <V> whileShown(shown: Boolean, read: () -> V): V {
    val last = remember { mutableListOf<V>() }
    if (shown || last.isEmpty()) { val v = read(); last.clear(); last += v }
    return last[0]
}

private fun Modifier.drop(from: Offset, stage: RingStage, p: () -> Float, time: () -> Float, colour: Color, background: Color, shape: Path, rim: Path) = drawWithContent {
    val unit = stage.unit.takeIf { it > 0f } ?: (size.width / RING_WIDTH)
    val s = dropShape(p(), reach(from, size, unit), unit)
    val t = time()
    shape.rewind(); shape.blob(from, s.inner, s.wobble, t, 1f)
    clipPath(shape) { drawRect(background); this@drawWithContent.drawContent() }
    // the colour around it, thinner and thicker as it goes, with a paler edge
    for ((r, seed, alpha) in listOf(Triple(s.outer, 0f, 0.5f), Triple(s.outer - (s.outer - s.inner) * 0.4f, 0.6f, 1f))) {
        rim.rewind(); rim.fillType = PathFillType.EvenOdd
        rim.blob(from, r, s.wobble, t, seed); rim.blob(from, s.inner, s.wobble, t, 1f)
        drawPath(rim, colour, alpha)
    }
}
