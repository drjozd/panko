package panko.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import panko.app.ui.components.CardTitle
import panko.app.ui.components.LegendDot
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.HrvStatus
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/** Variability status: the 7-night average as a line over your usual band (shaded), with each night as a dot. */
@Composable
fun HrvStatusCard(r: HrvStatus.Result) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Variability status", trailing = r.status?.label ?: if (r.learning) "Learning" else null)
        Spacer(Modifier.height(Space.s))
        val days = r.days
        val values = days.flatMap { listOfNotNull(it.nightly?.toDouble(), it.weekMean, it.band?.low, it.band?.high) }
        if (values.size >= 2) {
            val fmt = DateTimeFormatter.ofPattern("d MMM")
            val tm = rememberTextMeasurer()
            val caption = Panko.type.caption.copy(color = c.textMuted)
            val bandColor = c.ready.copy(alpha = if (c.isDark) 0.16f else 0.24f)
            Canvas(Modifier.fillMaxWidth().height(130.dp).semantics {
                contentDescription = "Variability, 7-night average against your usual band, last ${days.size} days"
            }) {
                val left = 28.dp.toPx(); val right = size.width - 8.dp.toPx(); val top = 8.dp.toPx(); val bottom = size.height - 22.dp.toPx()
                val lo = ((values.min() - 3) / 5).toInt() * 5f
                val hi = (((values.max() + 3) / 5).toInt() + 1) * 5f
                fun x(i: Int) = left + i * (right - left) / maxOf(1, days.size - 1)
                fun y(v: Double) = bottom - ((v.toFloat() - lo) / (hi - lo)) * (bottom - top)
                // the band, drawn as one shape per run of days that have one
                var i = 0
                while (i < days.size) {
                    if (days[i].band == null) { i++; continue }
                    var j = i
                    while (j + 1 < days.size && days[j + 1].band != null) j++
                    val p = Path()
                    p.moveTo(x(i), y(days[i].band!!.high))
                    for (k in i..j) p.lineTo(x(k), y(days[k].band!!.high))
                    for (k in j downTo i) p.lineTo(x(k), y(days[k].band!!.low))
                    p.close()
                    drawPath(p, bandColor)
                    i = j + 1
                }
                for (g in listOf(lo, (lo + hi) / 2, hi)) {
                    drawLine(c.outline, Offset(left, y(g.toDouble())), Offset(right, y(g.toDouble())), 1f)
                    val m = tm.measure("${g.roundToInt()}", caption)
                    drawText(m, topLeft = Offset(0f, y(g.toDouble()) - m.size.height / 2))
                }
                days.forEachIndexed { k, d -> d.nightly?.let { drawCircle(c.textFaint, 2.5.dp.toPx(), Offset(x(k), y(it.toDouble()))) } }
                var seg: Path? = null
                days.forEachIndexed { k, d ->
                    val m = d.weekMean
                    if (m == null) { seg?.let { drawPath(it, c.heart, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) }; seg = null }
                    else { val s = seg; if (s == null) seg = Path().apply { moveTo(x(k), y(m)) } else s.lineTo(x(k), y(m)) }
                }
                seg?.let { drawPath(it, c.heart, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) }
                val start = tm.measure(days.first().date.format(fmt), caption)
                drawText(start, topLeft = Offset(left, bottom + 6.dp.toPx()))
                val end = tm.measure(days.last().date.format(fmt), caption)
                drawText(end, topLeft = Offset(size.width - end.size.width, bottom + 6.dp.toPx()))
            }
            Row(Modifier.padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                LegendDot(c.heart, "7-night average")
                LegendDot(c.textFaint, "Each night")
                LegendDot(bandColor, "Your usual")
            }
            Spacer(Modifier.height(Space.s))
        }
        Text(HrvStatus.summary(r), style = Panko.type.body, color = c.text)
        Text("Variability (RMSSD) from the ring's rest windows while you sleep. One night swings a lot; the week's average against " +
            "your own band says more. Your band comes from the 7 weeks before this one.", style = Panko.type.caption, color = c.textMuted,
            modifier = Modifier.padding(top = Space.s))
    }
}

/** The night heart-rate dip: last night's figure, 30 nights as a line, and a note when several nights barely dipped. */
@Composable
fun NightDipCard(t: panko.core.NightDip.Trend, date: java.time.LocalDate) {
    val c = Panko.colors
    PankoCard {
        val last = t.nights.lastOrNull { it.date == date }
        CardTitle("Night heart-rate dip", trailing = last?.let { "${it.dipPct.roundToInt()} %" })
        Spacer(Modifier.height(Space.s))
        if (t.nights.isEmpty()) {
            Text("Appears after a day and a night with the ring on: your still daytime heart rate against the lowest half hour of your sleep.",
                style = Panko.type.body, color = c.textMuted)
            return@PankoCard
        }
        if (last != null) Text("Still by day ${last.dayStillHr} bpm, lowest half hour asleep ${last.sleepLowHr} bpm.",
            style = Panko.type.body, color = c.text)
        if (t.nights.size >= 2) {
            Spacer(Modifier.height(Space.s))
            val byDate = t.nights.associateBy { it.date }
            val dates = (29 downTo 0).map { date.minusDays(it.toLong()) }
            val fmt = DateTimeFormatter.ofPattern("d MMM")
            panko.app.ui.components.TrendLine(dates.map { d -> byDate[d]?.dipPct?.roundToInt() }, c.heart,
                description = "Night heart-rate dip over 30 nights, percent", startLabel = dates.first().format(fmt), endLabel = dates.last().format(fmt))
        }
        Spacer(Modifier.height(Space.s))
        Text(if (t.flagged) "${t.flatRecent} of the last ${panko.core.NightDip.LOOK_NIGHTS} nights dipped less than ${panko.core.NightDip.FLAT_PCT.roundToInt()} %. " +
                "A late meal, alcohol, a warm room, stress or a cold can all do this; tag your days to see which it is for you."
            else "Most people's heart rate falls 10 % or more at night." + (t.usual?.let { " Your usual: ${it.roundToInt()} %." } ?: ""),
            style = Panko.type.caption, color = if (t.flagged) c.text else c.textMuted)
        Text("Heart rate only: the ring doesn't measure blood pressure, and this says nothing about it.",
            style = Panko.type.caption, color = c.textFaint, modifier = Modifier.padding(top = Space.xs))
    }
}
