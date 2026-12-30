package panko.app.ui.components

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import panko.app.ui.components.RingWater.Companion.SPAN
import panko.app.ui.theme.Panko
import panko.app.ui.theme.PankoColors
import panko.app.ui.theme.PankoType
import panko.core.DayShape
import panko.core.SleepScorer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The three measurements on the ring, clockwise from the top; each is also a tab. */
enum class LoopPart { SLEEP, HEART, STEPS }

/** What one part of the ring says, beside it and in the middle. */
class RingPart(
    /** Beside the ring: "~7h 2m". */
    val value: String,
    /** In the middle while a finger is on it: a big figure, what it is, and what is left or around it. */
    val big: String, val what: String, val more: String,
)

/** Today, ready to draw as one ring in three parts, its thickness from [shape]. */
class DayRingModel(
    val sleep: RingPart, val heart: RingPart, val steps: RingPart, val shape: DayShape.Shape,
    val score: String, val scoreName: String, val scoreNote: String,
) {
    operator fun get(part: LoopPart) = when (part) { LoopPart.SLEEP -> sleep; LoopPart.HEART -> heart; LoopPart.STEPS -> steps }

    private val raw = shape.sleep + shape.heart + shape.steps
    /** Where something was measured; the ring is open anywhere else. */
    internal val known = BooleanArray(RingWater.N) { !raw[it].isNaN() }
    /** The three parts run into each other: a few degrees of smoothing all the way round makes them one body. */
    internal val body = FloatArray(RingWater.N) { i ->
        var sum = 0f; var weight = 0f
        for (k in -4..4) { val q = (i + k + RingWater.N) % RingWater.N; val w = exp(-k * k / 5f); weight += w; if (known[q]) sum += w * raw[q] }
        if (known[i]) sum / weight else 0f
    }
}

/** What a finger points at: the part, and how far along it (0..1). [spot] is in ring units, from the centre. */
internal class RingTouch(val part: LoopPart, val x: Float, val spot: Offset)

/** Shared by the ring and the tabs, so a page can open out of its own colour and fall back into it. */
class RingStage {
    internal val water = RingWater()
    /** The ring's centre on screen, and how many pixels one ring unit is. */
    internal var centre by mutableStateOf<Offset?>(null)
    internal var unit by mutableFloatStateOf(0f)
    internal var model by mutableStateOf<DayRingModel?>(null)
    /** A page is opening or closing: the ring is drawn larger for that, so where it is then isn't where it rests. */
    internal var flying = false
    /** Where the page now opening was touched; forgotten once it is open. */
    internal var touched: Pair<LoopPart, Offset>? = null

    /** Where [part]'s page opens from and falls back to, on screen; null until the ring has been drawn. */
    internal fun spot(part: LoopPart): Offset? {
        val c = centre ?: return null
        touched?.takeIf { it.first == part }?.let { return c + it.second * unit }
        return c + onRing(part, middle(part), INNER + FULL / 2) * unit
    }
    internal fun middle(part: LoopPart): Float = 0.5f
}

/** False while the page it is read in is kept ready behind another: nothing on it needs to move. */
val LocalPageShown = compositionLocalOf { true }

/** True for a test picture: it is one moment, so the ring has its shape in it from the start. */
val LocalStill = compositionLocalOf { false }

/** Ring units: the drawing is [RING_WIDTH] wide and [RING_HEIGHT] high, so these are about dp on a phone. */
internal const val RING_WIDTH = 392f
internal const val RING_HEIGHT = 396f
private const val CENTRE_Y = 188f
/** The ring's inner edge, which never moves, and how thick a full day is. */
private const val INNER = 104f
private const val FULL = 47f
/** Half the distance over which two parts' colours run into each other, in turns. */
private const val MELT = 0.028f
private const val HOLD_MS = 170L

private fun onRing(part: LoopPart, x: Float, r: Float): Offset = (RingWater.START.getValue(part) + x * SPAN).let { Offset(r * cos(it), r * sin(it)) }

/** Tilting or shaking the phone pushes the water. The sensor only runs while the ring is on screen. */
@Composable
private fun Slosh(water: RingWater) {
    if (LocalInspectionMode.current) return
    val ctx = LocalContext.current
    LifecycleResumeEffect(water) {
        val sensors = runCatching { ctx.getSystemService(SensorManager::class.java) }.getOrNull()
        val listener = object : SensorEventListener {
            private var gx = Float.NaN; private var gy = 0f
            override fun onSensorChanged(e: SensorEvent) {
                val x = e.values[0]; val y = e.values[1]
                if (gx.isNaN()) { gx = x; gy = y }
                // held still at any angle the water lies flat; only a change moves it
                gx += (x - gx) * 0.06f; gy += (y - gy) * 0.06f
                fun calm(d: Float) = if (abs(d) < 0.2f) 0f else d.coerceIn(-6f, 6f)
                water.pushX = calm(gx - x); water.pushY = calm(y - gy)
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        onPauseOrDispose { sensors?.unregisterListener(listener); water.pushX = 0f; water.pushY = 0f }
    }
}

/**
 * Today as one ring of water ([RingWater]) in three parts, sleep, heart and steps, as thick at each place as the day
 * made it ([DayShape]). The pale band behind it is a full day. Press a part to read it and stir it, let go to open its
 * tab ([onOpen]). A quick up or down swipe still scrolls the page.
 */
@Composable
fun DayRing(model: DayRingModel, stage: RingStage, onOpen: (LoopPart) -> Unit, modifier: Modifier = Modifier) {
    val c = Panko.colors
    val type = Panko.type
    val tm = rememberTextMeasurer()
    val water = stage.water
    val still = LocalStill.current
    val moving = animationsOn()
    val shown = LocalPageShown.current
    if (still) remember(model) { model.body.copyInto(water.target); water.settle() }
    LaunchedEffect(model, moving) {
        model.body.copyInto(water.target)
        if (!moving) water.settle()
    }
    LaunchedEffect(water, moving && shown) {
        if (!moving || !shown) return@LaunchedEffect
        var last = 0L
        while (true) withInfiniteAnimationFrameNanos { now -> if (last != 0L) water.advance((now - last) / 1e9f); last = now }
    }
    if (moving && shown) Slosh(water)
    DisposableEffect(water) { onDispose { water.finger = null } }
    var touch by remember { mutableStateOf<RingTouch?>(null) }
    fun point(t: RingTouch?) { touch = t; water.finger = t?.let { it.part to it.x } }
    val ink = remember(model, c) { RingInk(model, c) }
    val open by rememberUpdatedState(onOpen)
    Canvas(
        modifier.widthIn(max = 460.dp).fillMaxWidth().aspectRatio(RING_WIDTH / RING_HEIGHT)
            .semantics { contentDescription = "Your day as a ring: sleep ${model.sleep.value}, heart ${model.heart.value}, steps ${model.steps.value}. " +
                "${model.scoreName} ${model.score}, ${model.scoreNote}. The rows below open the same pages." }
            .onGloballyPositioned { if (stage.flying && stage.centre != null) return@onGloballyPositioned; stage.unit = it.size.width / RING_WIDTH; stage.centre = it.positionInRoot() + Offset(it.size.width / 2f, CENTRE_Y * stage.unit) }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val unit = size.width / RING_WIDTH
                    fun find(p: Offset): RingTouch? = touchAt((p - Offset(size.width / 2f, CENTRE_Y * unit)) / unit)
                    point(find(down.position) ?: return@awaitEachGesture)
                    // a tap or a hold belongs to the ring; an early up or down drag belongs to the page
                    var up: PointerInputChange? = null
                    var scrolls = false
                    withTimeoutOrNull(HOLD_MS) {
                        while (up == null && !scrolls) {
                            val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                            if (ch == null) { scrolls = true; break }
                            val d = ch.position - down.position
                            if (!ch.pressed) up = ch
                            else if (ch.isConsumed) scrolls = true
                            else if (d.getDistance() > viewConfiguration.touchSlop) { if (abs(d.y) > abs(d.x)) scrolls = true else break }
                        }
                    }
                    if (scrolls) { point(null); return@awaitEachGesture }
                    while (up == null) {
                        val ch = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                        if (ch == null) { point(null); return@awaitEachGesture }
                        if (!ch.pressed) { up = ch; break }
                        ch.consume()
                        point(find(ch.position))
                    }
                    up?.consume()
                    val t = touch
                    point(null)
                    if (t != null) { stage.touched = t.part to t.spot; open(t.part) }
                }
            },
    ) {
        water.frame
        drawRing(ink, type, tm, Offset(size.width / 2, CENTRE_Y * size.width / RING_WIDTH), size.width / RING_WIDTH, water, moving, touch?.part)
    }
}

/** The part at [p] (ring units from the centre), or null beside the ring and in its middle. */
internal fun touchAt(p: Offset): RingTouch? {
    if (p.getDistance() !in 82f..186f) return null
    val a = atan2(p.y, p.x)
    for (part in LoopPart.entries) {
        var d = (a - RingWater.START.getValue(part)).rem(2 * PI.toFloat())
        if (d < 0) d += 2 * PI.toFloat()
        if (d < SPAN) return RingTouch(part, (d / SPAN).coerceIn(0f, 1f), p)
    }
    return null
}

/** Everything about drawing [m] that doesn't move, worked out once: the water then costs little on every frame. */
internal class RingInk(val m: DayRingModel, val c: PankoColors) {
    val color: Map<LoopPart, Color> = mapOf(LoopPart.SLEEP to c.sleep, LoopPart.HEART to c.heart, LoopPart.STEPS to c.accent)
    /** The band of a full day, behind the water. */
    val band: Color = c.text.copy(alpha = if (c.isDark) 0.09f else 0.07f).compositeOver(c.background)
    /** Its stretches, as (start, sweep) in degrees: everywhere something was measured. */
    val bands: List<Pair<Float, Float>> = buildList {
        val n = RingWater.N; val deg = 360f / n
        if (m.known.all { it }) add(0f to 360f)
        else for (i in 0 until n) if (m.known[i] && !m.known[(i + n - 1) % n]) { var k = 1; while (m.known[(i + k) % n]) k++; add(-90f + i * deg to k * deg) }
    }
    /** The three colours, running into each other where the parts meet. */
    val fill: Brush = Brush.sweepGradient(*Array(361) { i ->
        // a sweep starts at three o'clock, the ring at the top
        val x = (i / 360f + 0.25f) % 1f * 3
        val part = min(2, x.toInt()); val f = x - part; val melt = MELT * 3
        val here = color.getValue(LoopPart.entries[part])
        i / 360f to when {
            f < melt -> lerp(color.getValue(LoopPart.entries[(part + 2) % 3]), here, 0.5f + f / melt / 2)
            f > 1 - melt -> lerp(here, color.getValue(LoopPart.entries[(part + 1) % 3]), 0.5f - (1 - f) / melt / 2)
            else -> here
        }
    }, center = Offset.Zero)
    val path = Path()
    /** The inner edge, drawn through the same places as the water, so where there is none nothing shows. */
    val inside = Path().apply { loop { INNER } }
}

/** A closed line at [r] from the centre at each cell, rounded through the middle of every two. */
private inline fun Path.loop(r: (Int) -> Float) {
    val n = RingWater.N
    val first = r(0)
    var qx = r(n - 1) * RingWater.COS[n - 1]; var qy = r(n - 1) * RingWater.SIN[n - 1]
    moveTo((qx + first * RingWater.COS[0]) / 2, (qy + first * RingWater.SIN[0]) / 2)
    qx = first * RingWater.COS[0]; qy = first * RingWater.SIN[0]
    for (i in 1..n) {
        val k = i % n; val at = if (k == 0) first else r(k)
        val x = at * RingWater.COS[k]; val y = at * RingWater.SIN[k]
        quadraticTo(qx, qy, (qx + x) / 2, (qy + y) / 2)
        qx = x; qy = y
    }
    close()
}

/** The ring with its centre at [centre] and [unit] pixels per ring unit. [moving] false: still water, for a phone without animations. */
internal fun DrawScope.drawRing(ink: RingInk, type: PankoType, tm: TextMeasurer, centre: Offset, unit: Float, water: RingWater, moving: Boolean, touch: LoopPart?) {
    val m = ink.m; val c = ink.c; val path = ink.path
    withTransform({ translate(centre.x, centre.y); scale(unit, unit, Offset.Zero) }) {
        val mid = INNER + FULL / 2
        for ((from, sweep) in ink.bands) drawArc(ink.band, from, sweep, false, Offset(-mid, -mid), Size(2 * mid, 2 * mid), style = Stroke(FULL))
        /** The water from its fixed inner edge to [share] of its thickness, as one closed line through the middle of each pair of cells. */
        fun water(share: Float, lag: Int = 0, lift: Float = 1f): Path {
            path.rewind(); path.fillType = PathFillType.EvenOdd
            path.loop { i -> val t = water.body[i]; max(INNER, INNER + t * FULL * share + if (moving) water.at(i, lag) * min(1f, t * 2.2f) * lift else 0f) }
            path.addPath(ink.inside)
            return path
        }
        // paler water behind and a sheen along the inside give it depth
        if (moving) drawPath(water(1.03f, lag = 9, lift = 1.3f), ink.fill, 0.38f)
        drawPath(water(1f), ink.fill)
        drawPath(water(0.5f, lag = 17), Color.White, 0.15f)

        fun text(s: String, style: TextStyle, x: Float, y: Float, color: Color, anchor: Float = 0.5f) {
            val l = tm.measure(s, style, softWrap = false, maxLines = 1)
            scale(1f / unit, 1f / unit, Offset(x, y)) { drawText(l, color, Offset(x - l.size.width * anchor, y - l.size.height / 2f)) }
        }
        val name = type.label; val figure = type.number.copy(fontSize = 20.sp)
        text("Steps", name, -178f, -168f, c.accent, 0f); text(m.steps.value, figure, -178f, -147f, c.text, 0f)
        text("Sleep", name, 178f, -168f, if (c.isDark) c.sleepLight else c.sleep, 1f); text(m.sleep.value, figure, 178f, -147f, c.text, 1f)
        val label = tm.measure("Heart", name).size.width / unit; val shift = (label + 8 + tm.measure(m.heart.value, figure).size.width / unit) / 2
        text("Heart", name, -shift, 179f, c.heart, 0f); text(m.heart.value, figure, shift, 178f, c.text, 1f)
        if (touch != null) m[touch].let { p ->
            text(p.big, type.headline.copy(fontSize = 32.sp), 0f, -16f, c.text)
            text(p.what, type.bodyStrong, 0f, 13f, c.text)
            text(p.more, type.caption, 0f, 34f, c.textMuted)
        } else {
            text(m.score, type.display.copy(fontSize = 60.sp, lineHeight = 60.sp), 0f, -15f, c.text)
            text(m.scoreName, type.bodyStrong, 0f, 24f, c.text)
            text(m.scoreNote, type.caption, 0f, 44f, c.textMuted)
        }
    }
}

internal inline fun forRuns(stages: IntArray, run: (from: Int, to: Int, stage: Int) -> Unit) {
    var i = 0
    while (i < stages.size) { var j = i; while (j < stages.size && stages[j] == stages[i]) j++; run(i, j, stages[i]); i = j }
}

internal fun PankoColors.stage(stage: Int): Color = when (stage) { SleepScorer.REM -> sleepRem; SleepScorer.DEEP -> sleepDeep; else -> sleepLight }

/** (position 0..1, colour) through the night with each change of stage spread over [melt] minutes; awake keeps the colour before it. */
internal fun stageStops(stages: IntArray, c: PankoColors, melt: Int = 6): Array<Pair<Float, Color>> {
    val stops = ArrayList<Pair<Float, Color>>()
    var before = c.sleepLight
    forRuns(stages) { from, to, stage ->
        val col = if (stage == SleepScorer.AWAKE) before else c.stage(stage)
        before = col
        val soft = min(melt.toFloat(), (to - from) / 2f)
        stops += (from + soft) / stages.size to col
        stops += (to - soft) / stages.size to col
    }
    return stops.toTypedArray()
}

/** Settings › Animations. False stops everything that moves by itself; the phone's own switch does the same. */
val LocalAnimations = compositionLocalOf { true }

/**
 * False when animations are off: in Panko's settings ([LocalAnimations]) or on the phone (Developer options or Remove
 * animations; read once per screen visit). Everything that moves by itself asks here first.
 */
@Composable
fun animationsOn(): Boolean {
    val ctx = LocalContext.current
    val wanted = LocalAnimations.current
    return wanted && remember { runCatching { android.provider.Settings.Global.getFloat(ctx.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) > 0f }
}

/** [spec] while animations are on, otherwise a jump straight to the end. */
@Composable
fun <T> motion(spec: androidx.compose.animation.core.FiniteAnimationSpec<T>): androidx.compose.animation.core.FiniteAnimationSpec<T> =
    if (animationsOn()) spec else androidx.compose.animation.core.snap()
