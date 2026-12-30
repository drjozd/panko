package panko.app.ui.screens

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import panko.app.data.FeelState
import panko.app.ui.components.CardTitle
import panko.app.ui.components.LinkText
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.ReadinessTuning
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** The 1–5 answers, worst first: how much air is in the tyre. */
internal val FEELS = listOf("Flat", "Low", "Okay", "Good", "Great")

/**
 * "How do you feel?": one tap each morning, 1 (flat) to 5 (great), shown as a tyre with that much air in it. After
 * [ReadinessTuning.MIN_ANSWERS] answers Ready's weights are tuned to agree with you more often, within bounds; the
 * line underneath says how far that has got, and the tuning can be reset.
 */
@Composable
fun FeelCard(state: FeelState, onFeel: (Int) -> Unit, onReset: () -> Unit) {
    val c = Panko.colors
    PankoCard {
        CardTitle("How do you feel?")
        Tyre(state.today, Modifier.align(Alignment.CenterHorizontally).padding(top = Space.m).width(190.dp)
            // a tap pumps it up one step; past full it starts again
            .clickable(interactionSource = null, indication = null, role = Role.Button, onClickLabel = "Pump it up one step") { onFeel(((state.today ?: 0) % 5) + 1) })
        Row(Modifier.fillMaxWidth().padding(top = Space.s).selectableGroup()) {
            FEELS.forEachIndexed { i, name ->
                val on = state.today == i + 1
                Box(Modifier.weight(1f).heightIn(min = 48.dp).selectable(on, role = Role.RadioButton) { onFeel(i + 1) }, contentAlignment = Alignment.Center) {
                    Text(name, style = Panko.type.bodyStrong, color = if (on) c.onPrimary else c.text, maxLines = 1,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (on) c.primary else androidx.compose.ui.graphics.Color.Transparent)
                            .padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
        }
        Text(feelLine(state), style = Panko.type.label, color = c.text, modifier = Modifier.padding(top = Space.s))
        Text("After ${ReadinessTuning.MIN_ANSWERS} answered mornings Panko checks how often Ready told the same story (under ${ReadinessTuning.LOW_BELOW} on a flat or low one, " +
            "${ReadinessTuning.HIGH_FROM} or more on a good or great one) and tries giving each part of Ready up to 30% more or less weight, and the score up to " +
            "${ReadinessTuning.MAX_BIAS} points either way. It keeps the change only if Ready then agrees with you clearly more often.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        if (state.tuning?.changed == true) LinkText("Reset to plain Ready", onClick = onReset)
    }
}

/** The tyre at [level] 1–5, settling as the air changes; no answer yet is a faint, half-full one. */
@Composable
private fun Tyre(level: Int?, modifier: Modifier) {
    val c = Panko.colors
    val air by animateFloatAsState((level ?: 3) - 1f, panko.app.ui.components.motion(spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessLow)), label = "air")
    Canvas(modifier.aspectRatio(236f / 201f).alpha(if (level == null) 0.35f else 1f).semantics { contentDescription = level?.let { "A tyre: ${FEELS[it - 1]}" } ?: "A tyre, waiting for your answer" }) {
        val u = size.width / 236f
        val shape = TyreShape.at(air)
        val hub = Offset(118f * u, (200f - shape.hub) * u)
        val rubber = Path()
        rubber.fillType = PathFillType.EvenOdd
        for (i in shape.radius.indices) {
            val a = 2 * Math.PI * i / shape.radius.size
            val x = hub.x + shape.radius[i] * u * sin(a).toFloat(); val y = hub.y - shape.radius[i] * u * cos(a).toFloat()
            if (i == 0) rubber.moveTo(x, y) else rubber.lineTo(x, y)
        }
        rubber.close()
        rubber.addOval(Rect(hub, 60f * u))
        drawPath(rubber, c.heart)
        drawCircle(c.text, 54f * u, hub, style = Stroke(13f * u))
    }
}

/**
 * The outline of a tyre losing air, in units where the full tyre has a radius of 100. The rim stays round and sinks;
 * the rubber is a circle cut by the ground, smoothly joined to a rounded foot that spreads as the air goes.
 */
internal class TyreShape(/** Height of the rim's centre above the ground. */ val hub: Float, /** Distance from there to the rubber's edge, clockwise from the top. */ val radius: FloatArray) {
    companion object {
        private const val N = 180
        /** Per level: how far the rim has dropped, then the foot's half width, height, corner radius and blend. */
        private val LEVELS = arrayOf(floatArrayOf(33f, 112f, 54f, 27f, 20f), floatArrayOf(23f, 94f, 50f, 25f, 24f), floatArrayOf(13f, 58f, 22f, 11f, 24f),
            floatArrayOf(5f, 30f, 6f, 3f, 14f), floatArrayOf(0f, 0f, 0f, 0f, 0f))
        private val shapes by lazy { LEVELS.map(::outline) }

        /** The shape at [air] 0 (flat) to 4 (full), in between by blending; a little past either end while it bounces. */
        fun at(air: Float): TyreShape {
            val i = air.toInt().coerceIn(0, 3); val f = (air - i).coerceIn(-0.15f, 1.15f)
            val a = shapes[i]; val b = shapes[i + 1]
            // past full there is nowhere further to go: the ground holds the hub
            val hub = (a.hub + (b.hub - a.hub) * f).coerceAtMost(100f)
            return TyreShape(hub, FloatArray(N) { k ->
                val r = a.radius[k] + (b.radius[k] - a.radius[k]) * f
                val down = -cos(2 * Math.PI * k / N).toFloat()
                if (down > 0.01f) minOf(r, hub / down) else r
            })
        }

        private fun outline(l: FloatArray): TyreShape {
            val (drop, w, t, c, k) = l
            val h = 100f - drop
            if (drop == 0f) return TyreShape(h, FloatArray(N) { 100f })
            fun outside(x: Float, y: Float): Boolean {
                val circle = hypot(x, y) - 100f
                val qx = abs(x) - w + c; val qy = abs(y - (h - t / 2)) - t / 2 + c
                val foot = hypot(maxOf(qx, 0f), maxOf(qy, 0f)) + minOf(maxOf(qx, qy), 0f) - c
                val e = (0.5f + 0.5f * (foot - circle) / k).coerceIn(0f, 1f)
                return maxOf(foot * (1 - e) + circle * e - k * e * (1 - e), y - h) > 0f
            }
            return TyreShape(h, FloatArray(N) { i ->
                val a = 2 * Math.PI * i / N; val sx = sin(a).toFloat(); val sy = -cos(a).toFloat()
                var r = 150f
                while (r > 20f && outside(r * sx, r * sy)) r -= 0.1f
                r
            })
        }
    }
}

private fun pct(v: Double) = "${(v * 100).roundToInt()}%"

private fun feelLine(s: FeelState): String {
    val t = s.tuning
    return when {
        t == null -> "Ready learns from your answers: ${s.answers} of ${ReadinessTuning.MIN_ANSWERS} so far."
        t.changed -> "Tuned to you: Ready matches how you feel on ${pct(t.agreementAfter)} of ${t.answers} mornings (${pct(t.agreementBefore)} before)"
        else -> "Ready already matches how you feel on ${pct(t.agreementBefore)} of ${t.answers} mornings: left as it is"
    }
}
