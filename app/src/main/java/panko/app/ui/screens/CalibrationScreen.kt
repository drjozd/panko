package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.withTimeoutOrNull
import panko.app.R
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.ProgressBar
import panko.app.ui.components.RoundIconButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.PoseEngine
import panko.core.Vec3
import kotlin.math.sqrt

private data class Step(val pose: PoseEngine.Pose, val how: String) {
    val title: String get() = PoseNames.of(pose)
}

/** The six poses in order; what each will do comes from your current mapping, so the copy always matches it. */
private fun steps(actions: Map<PoseEngine.Command, String>): List<Step> {
    fun does(cmd: PoseEngine.Command): String {
        val id = actions[cmd] ?: panko.app.ring.Actions.NONE
        return if (id == panko.app.ring.Actions.NONE) "This pose isn't used yet." else "This will be ${panko.app.ring.Actions.label(id)}."
    }
    return listOf(
        Step(PoseEngine.Pose.NEUTRAL, "Hold your hand the way it rests most of the time, for example palm down on your lap. " +
            (actions[PoseEngine.Command.CLICK]?.takeIf { it != panko.app.ring.Actions.NONE }
                ?.let { "A knock with your hand here will be ${panko.app.ring.Actions.label(it)}." } ?: "A tilt from here aims at the others.")),
        Step(PoseEngine.Pose.LEFT, "Tilt your hand to the left and hold it there. ${does(PoseEngine.Command.LEFT)}"),
        Step(PoseEngine.Pose.RIGHT, "Tilt your hand to the right and hold it there. ${does(PoseEngine.Command.RIGHT)}"),
        Step(PoseEngine.Pose.UP, "Point your fingers up. ${does(PoseEngine.Command.SELECT)}"),
        Step(PoseEngine.Pose.DOWN, "Point your fingers down. ${does(PoseEngine.Command.BACK)}"),
        Step(PoseEngine.Pose.START, "Turn your palm up. With a knock or a finger snap, it switches gesture control on and off."),
    )
}

/**
 * Six poses, one at a time: get into the pose, tap Capture, hold still. Each capture is checked (you held still, the
 * reading looks like gravity, it's distinct from the poses already captured) before moving on.
 */
@Composable
fun CalibrationScreen(samples: Flow<Vec3>, slowStream: Boolean, actions: Map<PoseEngine.Command, String> = emptyMap(), onCapture: () -> Unit = {},
                      onDone: (Map<PoseEngine.Pose, Vec3>) -> Unit, onCancel: () -> Unit) {
    val c = Panko.colors
    val STEPS = remember(actions) { steps(actions) }
    var index by remember { mutableIntStateOf(0) }
    val result = remember { mutableStateMapOf<PoseEngine.Pose, Vec3>() }
    var capturing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val holdMs = if (slowStream) 4000L else 2000L
    var progress by remember { mutableStateOf(0f) }
    // live feedback before you capture: is your hand still enough right now?
    var steady by remember { mutableStateOf<Boolean?>(null) }
    var latest by remember { mutableStateOf<Vec3?>(null) }
    LaunchedEffect(samples) {
        val recent = ArrayDeque<Pair<Long, Vec3>>()
        samples.collect { a ->
            val t = System.currentTimeMillis()
            latest = a
            recent.addLast(t to a)
            while (recent.isNotEmpty() && t - recent.first().first > 1500) recent.removeFirst()
            steady = if (recent.size < 2) null else spread(recent.map { it.second }) <= STILL_SPREAD
        }
    }

    LaunchedEffect(capturing) {
        if (!capturing) return@LaunchedEffect
        val got = ArrayList<Vec3>()
        val start = System.currentTimeMillis()
        progress = 0f
        // collect until the hold time is over; give up if the ring stops sending
        withTimeoutOrNull(holdMs + 3000) {
            samples.takeWhile { System.currentTimeMillis() - start < holdMs }.collect { a ->
                got += a
                progress = ((System.currentTimeMillis() - start).toFloat() / holdMs).coerceAtMost(1f)
            }
        }
        capturing = false
        message = check(got, result)
        if (message == null) {
            result[STEPS[index].pose] = mean(got).unit()
            if (index == STEPS.lastIndex) onDone(result.toMap()) else index++
        }
    }

    val step = STEPS[index]
    Column(Modifier.fillMaxSize().background(c.background).padding(Space.gutter)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(R.drawable.ic_close, "Cancel calibration", onClick = onCancel)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Calibrate gestures", style = Panko.type.bodyStrong, color = c.text)
                Text("Pose ${index + 1} of ${STEPS.size}", style = Panko.type.caption, color = c.textMuted)
            }
            Spacer(Modifier.size(48.dp)) // balances the close button so the title sits in the middle
        }
        Spacer(Modifier.weight(1f))
        TiltTarget(latest, steady, result, Modifier.size(220.dp).align(Alignment.CenterHorizontally))
        Spacer(Modifier.height(Space.m))
        Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            val (dot, words) = when (steady) {
                null -> c.textFaint to "Waiting for the ring"
                true -> c.good to "Steady"
                false -> c.warn to "Moving"
            }
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(Space.s))
            Text(words, style = Panko.type.label, color = c.textMuted)
        }
        Spacer(Modifier.height(Space.xl))
        Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
            PankoIcon(PoseNames.icon(step.pose), null, tint = c.text, size = 26.dp)
            Spacer(Modifier.width(Space.s))
            Text(step.title, style = Panko.type.headline, color = c.text)
        }
        Spacer(Modifier.height(Space.s))
        Text(step.how, style = Panko.type.body, color = c.textMuted, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.l))
        Text(message ?: when {
                capturing -> "Hold still…"
                steady == null -> "Keep Panko open with the ring on and nearby; this starts once its motion sensor streams."
                else -> "Get into the pose, then tap Capture and keep still for ${holdMs / 1000} seconds."
            },
            style = Panko.type.label, color = if (message != null) c.warn else c.textMuted, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            for ((i, s) in STEPS.withIndex()) {
                // one indicator: done steps filled, the current one fills while you hold still
                val fill = if (s.pose in result) 1f else if (i == index && capturing) progress else 0f
                ProgressBar(fill, c.primary, Modifier.weight(1f), height = 4.dp, track = c.outline) // on the page background, not a card
            }
        }
        Spacer(Modifier.height(Space.l))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            // redo the previous pose without starting over
            if (index > 0) SecondaryButton("Previous", Modifier.weight(1f), enabled = !capturing) {
                message = null; index--; result.remove(STEPS[index].pose)
            }
            // nothing to capture until the ring streams: a tap now could only fail
            PrimaryButton(if (capturing) "Capturing…" else "Capture", Modifier.weight(if (index > 0) 2f else 1f), enabled = !capturing && steady != null) {
                message = null; onCapture(); capturing = true
            }
        }
    }
}

/**
 * Where your hand points, live: a target seen from your resting position. The centre is rest (once captured), the
 * rim is upside down; captured poses stay as hollow dots, so you can see each new one land somewhere distinct.
 */
@Composable
private fun TiltTarget(current: Vec3?, steady: Boolean?, captured: Map<PoseEngine.Pose, Vec3>, modifier: Modifier) {
    val c = Panko.colors
    val ref = (captured[PoseEngine.Pose.NEUTRAL] ?: Vec3(0.0, 0.0, 1.0)).unit()
    val e1 = ref.cross(if (kotlin.math.abs(ref.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)).unit()
    val e2 = ref.cross(e1)
    fun place(v: Vec3, radius: Float): androidx.compose.ui.geometry.Offset {
        val u = v.unit()
        val r = (ref.angleDeg(u) / 180.0).toFloat() * radius
        val phi = kotlin.math.atan2(u.dot(e2), u.dot(e1))
        return androidx.compose.ui.geometry.Offset((kotlin.math.cos(phi) * r).toFloat(), (kotlin.math.sin(phi) * r).toFloat())
    }
    androidx.compose.foundation.Canvas(modifier.semantics { contentDescription = "Where your hand is pointing" }) {
        val center = androidx.compose.ui.geometry.Offset(size.width / 2, size.height / 2)
        val radius = size.minDimension / 2 - 8.dp.toPx()
        drawCircle(c.surfaceRaised, radius, center)
        drawCircle(c.textFaint.copy(alpha = 0.5f), radius, center, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
        drawCircle(c.textFaint.copy(alpha = 0.35f), radius / 2, center, style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
        drawLine(c.textFaint.copy(alpha = 0.35f), center.copy(x = center.x - radius), center.copy(x = center.x + radius), 1.dp.toPx())
        drawLine(c.textFaint.copy(alpha = 0.35f), center.copy(y = center.y - radius), center.copy(y = center.y + radius), 1.dp.toPx())
        for (v in captured.values) drawCircle(c.textMuted, 7.dp.toPx(), center + place(v, radius), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
        current?.let {
            val dot = when (steady) { true -> c.good; false -> c.warn; null -> c.textFaint }
            drawCircle(dot, 11.dp.toPx(), center + place(it, radius))
        }
    }
}

private fun mean(v: List<Vec3>): Vec3 = v.fold(Vec3(0.0, 0.0, 0.0)) { a, b -> a + b } * (1.0 / v.size)

/** How much the readings wander around their mean (g). */
private fun spread(v: List<Vec3>): Double { val m = mean(v); return sqrt(v.sumOf { (it - m).dot(it - m) } / v.size) }

/** Above this spread a capture counts as moving. */
private const val STILL_SPREAD = 0.08

/** Null when the capture is good, otherwise what to do differently. */
private fun check(samples: List<Vec3>, done: Map<PoseEngine.Pose, Vec3>): String? {
    if (samples.size < 2) return "Only ${samples.size} reading from the ring. Is it connected? Try again."
    val m = mean(samples)
    if (spread(samples) > STILL_SPREAD || m.norm() !in 0.8..1.2) return "You moved a little. Hold still and capture again."
    val clash = done.entries.firstOrNull { it.value.angleDeg(m) < PoseEngine.MIN_SEPARATION_DEG }
    if (clash != null) return "Too close to ${PoseNames.of(clash.key).lowercase()} (${clash.value.angleDeg(m).toInt()}°). Make this pose more distinct."
    return null
}
