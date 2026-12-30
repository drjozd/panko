package panko.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import panko.app.data.EnergyState
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.HowWeKnow
import panko.app.ui.components.Kind
import panko.core.EnergyCurve
import panko.app.ui.components.LegendDot
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.components.StatRow
import panko.app.ui.theme.Panko
import java.time.ZoneId
import kotlin.math.abs

/**
 * Energy today: the predicted curve for the day (dashed) with the live level drawn over it up to now, the level now,
 * and the three times worth planning around. An estimate, and the card says so.
 */
@Composable
fun EnergyCard(e: EnergyState, zone: ZoneId, nowUtc: Long) {
    val c = Panko.colors
    val p = e.prediction
    val g = e.gauge
    PankoCard {
        CardTitle("Energy today", kind = Kind.ESTIMATED)
        Row(verticalAlignment = Alignment.Bottom) {
            Text("${g.level}", style = Panko.type.display, color = c.ready)
            Spacer(Modifier.width(Space.s))
            Column(Modifier.padding(bottom = 8.dp)) {
                Text("now, of 100", style = Panko.type.label, color = c.textMuted)
                Text("+${g.charged} charged · −${g.drained} used since waking", style = Panko.type.caption, color = c.textMuted)
            }
        }
        Spacer(Modifier.height(Space.s))
        val first = p.points.first().utc
        val last = p.points.last().utc
        val describe = "Predicted energy from ${Format.time(first, zone)} to ${Format.time(last, zone)}, now ${g.level} of 100"
        Canvas(Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = describe }) {
            fun x(t: Long) = ((t - first).toFloat() / (last - first)).coerceIn(0f, 1f) * size.width
            fun y(v: Int) = size.height - v.coerceIn(0, 100) / 100f * size.height
            val predicted = Path()
            p.points.forEachIndexed { i, pt -> if (i == 0) predicted.moveTo(x(pt.utc), y(pt.level)) else predicted.lineTo(x(pt.utc), y(pt.level)) }
            drawPath(predicted, c.textFaint, style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))))
            if (g.series.size >= 2) {
                val live = Path()
                g.series.forEachIndexed { i, pt -> if (i == 0) live.moveTo(x(pt.utc), y(pt.level)) else live.lineTo(x(pt.utc), y(pt.level)) }
                drawPath(live, c.ready, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            for (t in listOf(p.peakUtc, p.dipUtc, p.windDownUtc)) drawCircle(c.textMuted, 3.dp.toPx(), Offset(x(t), y(p.levelAt(t) ?: 0)))
            if (nowUtc in first..last) {
                val nx = x(nowUtc)
                drawLine(c.text, Offset(nx, 0f), Offset(nx, size.height), 1.dp.toPx())
                drawCircle(c.ready, 5.dp.toPx(), Offset(nx, y(g.level)))
            }
        }
        Row(Modifier.padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
            LegendDot(c.ready, "Your day so far")
            LegendDot(c.textFaint, "Predicted")
        }
        Spacer(Modifier.height(Space.m))
        StatRow(
            Triple(Format.time(round5(p.peakUtc), zone), "best focus", null),
            Triple(Format.time(round5(p.dipUtc), zone), "afternoon dip", null),
            Triple(Format.time(round5(p.windDownUtc), zone), "wind down", null),
        )
        val recent = g.events.takeLast(3).reversed()
        if (recent.isNotEmpty()) {
            Spacer(Modifier.height(Space.s))
            for (ev in recent) Text("${Format.time(ev.fromUtc, zone)}–${Format.time(ev.toUtc, zone)} · ${ev.kind.label} · " +
                (if (ev.delta >= 0) "+${ev.delta}" else "−${abs(ev.delta)}"), style = Panko.type.caption,
                color = if (ev.kind.charges) c.text else c.textMuted)
        }
        Text("Starts at " + (if (e.startAssumed) "a middling ${g.start}" else "this morning's Ready (${g.start})") + ". The dashed curve comes from when you woke, your body clock and " +
            (if (p.debtMin >= 20) "your sleep debt (${Format.duration(p.debtMin)})." else "your sleep."),
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
        HowWeKnow("every 10 min\n−%.1f  awake\n−%.2f  per bpm over resting + %d\n−%.1f  per 1,000 steps\n−%.1f  tense stretch\n+%.1f  calm rest\n+%.1f  nap".format(
            EnergyCurve.AWAKE_DRAIN, EnergyCurve.HR_DRAIN_PER_BPM, EnergyCurve.HR_FREE_BPM, EnergyCurve.STEP_DRAIN, EnergyCurve.TENSE_DRAIN, EnergyCurve.CALM_CHARGE, EnergyCurve.NAP_CHARGE),
            "Weights" to "A first guess, not fitted to anyone. No ring can measure energy; this adds up what usually costs it.",
            "Code" to "core/EnergyCurve.kt")
    }
}

private fun round5(utc: Long) = (utc + 150) / 300 * 300
