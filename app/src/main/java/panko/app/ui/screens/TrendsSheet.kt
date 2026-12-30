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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import panko.app.data.TrendsState
import panko.app.ui.components.CardTitle
import panko.app.ui.components.LegendDot
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Pill
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.Trends
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Trends: each measure over 30, 90 or 365 days with the period before it drawn faintly behind, and last month in
 * short. The days are read once (the first open can take a moment) and kept by the screen engine.
 */
@Composable
fun TrendsSheet(load: suspend () -> TrendsState?, onDismiss: () -> Unit) {
    val c = Panko.colors
    var state by remember { mutableStateOf<TrendsState?>(null) }
    var loading by remember { mutableStateOf(true) }
    var period by remember { mutableIntStateOf(30) }
    LaunchedEffect(Unit) { state = load(); loading = false }
    DetailsSheet("Trends", onDismiss) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            for (p in listOf(30, 90, 365)) Pill(if (p == 365) "Year" else "$p days", color = if (p == period) c.onPrimary else c.text,
                background = if (p == period) c.primary else c.surfaceRaised, onClick = { period = p })
        }
        val s = state
        when {
            loading -> Text("Reading your history…", style = Panko.type.body, color = c.textMuted)
            s == null || s.byDate.isEmpty() -> Text("Nothing recorded yet. Trends fill in as nights and days come in.", style = Panko.type.body, color = c.textMuted)
            else -> {
                s.month?.let { MonthCard(it) }
                SleepTimingCard(s.timing, s.today, period)
                val all = remember(s, period) { Trends.Metric.values().map { Trends.series(s.byDate, s.today, period, it) } }
                for (series in all) if (series.days > 0) TrendCard(series, colorOf(series.metric))
                Text("Each line is a daily value" + (if (Trends.bucketDays(period) > 1) " averaged over ${Trends.bucketDays(period)} days" else "") +
                    "; the faint line is the $period days before. Changes are compared with how much the measure usually moves " +
                    "from day to day. Patterns, not proof.", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(horizontal = Space.xs))
            }
        }
    }
}

@Composable
private fun colorOf(m: Trends.Metric): Color {
    val c = Panko.colors
    return when (m) {
        Trends.Metric.SLEEP_SCORE, Trends.Metric.SLEEP_MIN -> c.sleep
        Trends.Metric.RESTING_HR, Trends.Metric.HRV -> c.heart
        Trends.Metric.STEPS -> c.accent
        Trends.Metric.TEMPERATURE -> c.text
    }
}

private fun fmt(m: Trends.Metric, v: Double): String = when (m) {
    Trends.Metric.SLEEP_MIN -> "${v.roundToInt() / 60}h ${"%02d".format(v.roundToInt() % 60)}m"
    Trends.Metric.STEPS -> "%,d".format(v.roundToInt())
    Trends.Metric.TEMPERATURE -> "%.1f °C".format(v)
    else -> "${v.roundToInt()}${if (m.unit.isEmpty()) "" else " " + m.unit}"
}

@Composable
private fun TrendCard(s: Trends.Series, color: Color) {
    val c = Panko.colors
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardTitle(s.metric.label, Modifier.weight(1f))
            s.mean?.let { Text(fmt(s.metric, it), style = Panko.type.bodyStrong, color = c.text) }
        }
        val ch = s.change
        val line = when {
            s.mean == null -> "Not measured in these ${s.period} days"
            ch == null || s.previousDays < Trends.MIN_DAYS -> "Average over ${s.days} days; not enough before it to compare"
            else -> {
                val d = abs(ch)
                val small = d < s.metric.minChange
                if (small) "Average over ${s.days} days, about the same as the ${s.period} before"
                else "Average over ${s.days} days, ${if (ch > 0) "up" else "down"} ${fmt(s.metric, d).removePrefix("+")} on the ${s.period} before"
            }
        }
        Text(line, style = Panko.type.caption, color = c.textMuted)
        Spacer(Modifier.height(Space.s))
        OverlayChart(s.points, s.previous, color, "${s.metric.label}, this period against the one before")
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(top = Space.xs)) {
            LegendDot(color, "This period")
            LegendDot(c.textFaint, "The one before", hollow = true)
        }
    }
}

/** Two lines on one scale: [now] solid, [before] faint and dashed; gaps where a point is missing. */
@Composable
private fun OverlayChart(now: List<Double?>, before: List<Double?>, color: Color, description: String) {
    val faint = Panko.colors.textFaint
    Canvas(Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = description }) {
        val all = (now + before).filterNotNull()
        if (all.isEmpty()) return@Canvas
        val lo = all.min(); val hi = all.max()
        val span = if (hi - lo < 1e-9) 1.0 else hi - lo
        val top = 6.dp.toPx(); val bottom = size.height - 6.dp.toPx()
        fun x(i: Int, n: Int) = if (n <= 1) 0f else i * size.width / (n - 1)
        fun y(v: Double) = (bottom - (v - lo) / span * (bottom - top)).toFloat()
        drawSeries(before, faint, ::x, ::y, dashed = true)
        drawSeries(now, color, ::x, ::y, dashed = false)
    }
}

private fun DrawScope.drawSeries(values: List<Double?>, color: Color, x: (Int, Int) -> Float, y: (Double) -> Float, dashed: Boolean) {
    val stroke = Stroke(if (dashed) 1.5.dp.toPx() else 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
        pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())) else null)
    var path: Path? = null
    for (i in values.indices) {
        val v = values[i]
        if (v == null) { path?.let { drawPath(it, color, style = stroke) }; path = null; continue }
        val pt = Offset(x(i, values.size), y(v))
        val p = path
        if (p == null) { path = Path().apply { moveTo(pt.x, pt.y) }; if (!dashed) drawCircle(color, 1.5.dp.toPx(), pt) } else p.lineTo(pt.x, pt.y)
    }
    path?.let { drawPath(it, color, style = stroke) }
}

/** Last month in short: the three biggest changes on the month before, and tags that went with different nights. */
@Composable
private fun MonthCard(m: Trends.MonthSummary) {
    val c = Panko.colors
    PankoCard {
        CardTitle("${m.month.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} in short")
        Spacer(Modifier.height(Space.xs))
        if (m.changes.isEmpty()) Text("Much like the month before: nothing moved more than it usually does.", style = Panko.type.body, color = c.text)
        for (ch in m.changes) Text("• " + Trends.describe(ch) + when (ch.better) { true -> " (better)"; false -> " (worse)"; null -> "" } +
            " on ${m.month.minusMonths(1).month.getDisplayName(TextStyle.FULL, Locale.getDefault())}", style = Panko.type.body, color = c.text)
        if (m.tags.isNotEmpty()) {
            Spacer(Modifier.height(Space.s))
            Text("Tags that went with different nights", style = Panko.type.label, color = c.textMuted)
            for (f in m.tags) Text("• After “${f.tag}”: ${f.summary}", style = Panko.type.body, color = c.text)
        }
        Text("From ${m.days} days with the ring. Other things may explain a change.", style = Panko.type.caption, color = c.textMuted,
            modifier = Modifier.padding(top = Space.s))
    }
}

/** The way into Trends from a tab's Details. */
@Composable
fun TrendsRow(onClick: () -> Unit) {
    PankoCard(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = Space.xl, vertical = Space.xs)) {
        panko.app.ui.components.SettingRow("Trends", null, "30 days, 90 days or a year, against the period before", onClick = onClick)
    }
}
