package panko.app.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import panko.app.R
import panko.app.ui.theme.Panko
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Full-screen dial pickers: giant discs coming in from the screen edges with the values around their rim, spun with a
 * thumb, a tick of vibration per step, the chosen value big in the middle.
 */

private enum class Side { LEFT, RIGHT }

/** A wheel's position in items (fractional while spinning), and how it behaves at its ends. */
private class Wheel(val labels: List<String>, initial: Int, val wrap: Boolean) {
    val pos = Animatable(initial.toFloat())
    /** False with animations off: the wheel jumps to where it was sent instead of spinning there. */
    var moving = true
    suspend fun go(target: Float, spec: androidx.compose.animation.core.AnimationSpec<Float> = spring(), velocity: Float = 0f) {
        if (moving) pos.animateTo(target, spec, initialVelocity = velocity) else pos.snapTo(target)
    }
    val count get() = labels.size
    fun bound(p: Float) = if (wrap) p else p.coerceIn(0f, (count - 1).toFloat())
    /** The value it's on now (or settling towards). */
    fun index(): Int = Math.floorMod(pos.targetValue.roundToInt(), count)
}

/** Picks one of [labels] on a single disc from the right edge; [unit] sits to its left. */
@Composable
fun DialPicker(title: String, note: String?, labels: List<String>, initial: Int, unit: String, onSave: (Int) -> Unit, onDismiss: () -> Unit) {
    DialWindow(onDismiss) { DialPage(title, note, labels, initial, unit, onSave, onDismiss) }
}

/** Hours on a disc from the left, minutes (in [stepMin] steps) on one from the right. */
@Composable
fun TimeDialPicker(title: String, note: String?, minuteOfDay: Int, onSave: (Int) -> Unit, onDismiss: () -> Unit, stepMin: Int = 5) {
    DialWindow(onDismiss) { TimeDialPage(title, note, minuteOfDay, onSave, onDismiss, stepMin) }
}

@Composable
private fun DialWindow(onDismiss: () -> Unit, content: @Composable () -> Unit) =
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) { content() }

@Composable
fun DialPage(title: String, note: String?, labels: List<String>, initial: Int, unit: String, onSave: (Int) -> Unit, onDismiss: () -> Unit) {
    val wheel = remember { Wheel(labels, initial.coerceIn(0, labels.lastIndex), wrap = false) }
    wheel.moving = animationsOn()
    DialFrame(title, note, "Spin to choose", onDismiss, { onSave(wheel.index()) }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = constraints.maxWidth.toFloat()
            Disc(wheel, Side.RIGHT, rimX = w * 0.30f, Modifier.fillMaxSize(), unit = unit, name = title)
        }
    }
}

@Composable
fun TimeDialPage(title: String, note: String?, minuteOfDay: Int, onSave: (Int) -> Unit, onDismiss: () -> Unit, stepMin: Int = 5) {
    val hours = remember { Wheel((0..23).map { "%02d".format(it) }, minuteOfDay / 60, wrap = true) }
    val mins = remember { Wheel((0 until 60 step stepMin).map { "%02d".format(it) }, ((minuteOfDay % 60) / stepMin.toFloat()).roundToInt() % (60 / stepMin), wrap = true) }
    animationsOn().let { hours.moving = it; mins.moving = it }
    DialFrame(title, note, "Spin to choose", onDismiss, { onSave(hours.index() * 60 + mins.index() * stepMin) }) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val w = constraints.maxWidth.toFloat()
            Disc(hours, Side.LEFT, rimX = w * 0.53f, Modifier.fillMaxSize(), touch = 0f..0.5f, name = "Hours")
            Disc(mins, Side.RIGHT, rimX = w * 0.47f, Modifier.fillMaxSize(), touch = 0.5f..1f, name = "Minutes")
            // a colon between the two discs, so 22 30 reads as one time
            Text(":", style = Panko.type.display.copy(fontSize = 52.sp), color = Panko.colors.text, modifier = Modifier.align(Alignment.Center))
        }
    }
}

/** Title at the top, the dial filling the middle, cancel / hint / confirm along the bottom, like the alarm app it copies. */
@Composable
private fun DialFrame(title: String, note: String?, hint: String, onDismiss: () -> Unit, onConfirm: () -> Unit, dial: @Composable () -> Unit) {
    val c = Panko.colors
    Column(Modifier.fillMaxSize().background(c.background).statusBarsPadding().navigationBarsPadding()) {
        Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp)) {
            Text(title, style = Panko.type.headline, color = c.text)
            if (note != null) Text(note, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = 2.dp))
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { dial() }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClick = onDismiss).semantics { contentDescription = "Cancel" }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_close), null, tint = c.text)
            }
            Text(hint, style = Panko.type.body, color = c.textMuted, modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            Box(Modifier.size(56.dp).clip(CircleShape).background(c.primary).clickable(onClick = onConfirm).semantics { contentDescription = "Save" },
                contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_check), null, tint = c.onPrimary)
            }
        }
    }
}

/**
 * One giant disc. Its centre sits off-screen on [side]; its rim reaches [rimX] px across at mid-height. Values ride
 * just inside the rim, larger values higher up; only the part of the screen in [touch] (fractions of the width) spins it.
 */
@Composable
private fun Disc(wheel: Wheel, side: Side, rimX: Float, modifier: Modifier, touch: ClosedFloatingPointRange<Float> = 0f..1f,
                 unit: String = "", name: String = "") {
    val c = Panko.colors
    val measurer = rememberTextMeasurer()
    val display = Panko.type.display
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    LaunchedEffect(wheel) {
        snapshotFlow { wheel.pos.value.roundToInt() }.distinctUntilChanged().drop(1)
            .collect { view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val r = h * 0.62f
        val inset = w * 0.16f
        val spacing = h * 0.105f
        val step = spacing / (r - inset)          // radians between neighbouring values
        val pxPerItem = spacing
        val centre = if (side == Side.RIGHT) Offset(rimX + r, h / 2) else Offset(rimX - r, h / 2)
        val base = if (side == Side.RIGHT) Math.PI.toFloat() else 0f
        val dir = if (side == Side.RIGHT) -1f else 1f   // larger values come up from below, like any phone wheel
        fun at(d: Float): Offset {
            val a = base + dir * d * step
            return Offset(centre.x + (r - inset) * cos(a), centre.y + (r - inset) * sin(a))
        }
        val value = wheel.labels[wheel.index()]
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(if (c.isDark) c.surfaceRaised else c.outline, r, centre)
            val p = wheel.pos.value
            val k = ceil(1.9f / step).toInt()
            for (j in (floor(p).toInt() - k)..(ceil(p).toInt() + k)) {
                if (!wheel.wrap && (j < 0 || j >= wheel.count)) continue
                val d = j - p
                val at = at(d)
                if (at.y < -spacing || at.y > h + spacing) continue
                val near = 1f - min(abs(d), 3f) / 3f
                val style = display.copy(
                    fontSize = (26 + 30 * near * near).sp,
                    fontWeight = if (abs(d) < 0.5f) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (abs(d) < 0.5f) c.text else c.textMuted.copy(alpha = 0.35f + 0.65f * near),
                )
                val m = measurer.measure(wheel.labels[Math.floorMod(j, wheel.count)], style)
                drawText(m, topLeft = Offset(at.x - m.size.width / 2f, at.y - m.size.height / 2f))
                // the unit sits right after the chosen value
                if (unit.isNotEmpty() && abs(d) < 0.5f) {
                    val u = measurer.measure(unit, display.copy(fontSize = 22.sp, fontWeight = FontWeight.Normal, color = c.textMuted))
                    drawText(u, topLeft = Offset(at.x + m.size.width / 2f + 6.dp.toPx(), at.y + m.size.height / 2f - u.size.height - 6.dp.toPx()))
                }
            }
        }
        // the touch area is its own box: the two time discs overlap, and a drawn shape on top would take every touch
        val left = touch.start * w
        Box(Modifier.fillMaxHeight().width(with(androidx.compose.ui.platform.LocalDensity.current) { ((touch.endInclusive - touch.start) * w).toDp() })
            .offset { androidx.compose.ui.unit.IntOffset(left.roundToInt(), 0) }
            .dialDrag(wheel, pxPerItem, scope, 0f..1f, (touch.endInclusive - touch.start) * w)
            // tap a value you can see to jump to it
            .pointerInput(wheel, step) {
                detectTapGestures { local ->
                    val tap = local + Offset(left, 0f)
                    val p = wheel.pos.value
                    var best = Float.MAX_VALUE; var target = p
                    for (j in (floor(p).toInt() - 4)..(ceil(p).toInt() + 4)) {
                        if (!wheel.wrap && (j < 0 || j >= wheel.count)) continue
                        val dist = (at(j - p) - tap).getDistance()
                        if (dist < best) { best = dist; target = j.toFloat() }
                    }
                    if (best < spacing * 0.8f) scope.launch { wheel.go(target, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessMediumLow)) }
                }
            }
            .semantics {
                contentDescription = name
                stateDescription = listOf(value, unit).filter { it.isNotEmpty() }.joinToString(" ")
                customActions = listOf(
                    CustomAccessibilityAction("Next") { scope.launch { wheel.go(wheel.bound(wheel.pos.targetValue.roundToInt() + 1f)) }; true },
                    CustomAccessibilityAction("Previous") { scope.launch { wheel.go(wheel.bound(wheel.pos.targetValue.roundToInt() - 1f)) }; true },
                )
            })
    }
}

private fun Modifier.dialDrag(wheel: Wheel, pxPerItem: Float, scope: CoroutineScope, touch: ClosedFloatingPointRange<Float>, width: Float) =
    pointerInput(wheel, pxPerItem) {
        val vt = VelocityTracker()
        var mine = false
        fun settle(velocity: Float) {
            // a hard fling carries far (ranges run to 221 values); a gentle release just settles on the nearest
            val carry = velocity * (0.3f + min(abs(velocity) / 40f, 1.2f))
            val target = wheel.bound((wheel.pos.value + carry).roundToInt().toFloat())
            scope.launch { wheel.go(target, spring(dampingRatio = 0.9f, stiffness = Spring.StiffnessLow), velocity) }
        }
        detectVerticalDragGestures(
            onDragStart = { o ->
                mine = (o.x / width) in touch
                vt.resetTracking()
                if (mine) scope.launch { wheel.pos.stop() }
            },
            onVerticalDrag = { change, dy ->
                if (mine) {
                    vt.addPosition(change.uptimeMillis, change.position)
                    // the values follow the finger along the rim
                    scope.launch { wheel.pos.snapTo(wheel.bound(wheel.pos.value - dy / pxPerItem)) }
                    change.consume()
                }
            },
            onDragEnd = { if (mine) settle(-vt.calculateVelocity().y / pxPerItem) },
            onDragCancel = { if (mine) settle(0f) },
        )
    }
