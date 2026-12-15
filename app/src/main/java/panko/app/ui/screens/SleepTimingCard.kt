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
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.LegendDot
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.SleepTiming
import java.time.LocalDate
import kotlin.math.abs

/**
 * When you sleep, night by night ([SleepTiming]): how many nights fell asleep in each hour (bars on top), each night
 * as a line from sleep to wake on a 21:00–11:00 axis (weekend nights in a second colour), how many woke in each hour
 * (bars underneath), the weekend shift, and runs worth noticing. Thirty or ninety days; the year shows ninety.
 */
@Composable
fun SleepTimingCard(nights: List<SleepTiming.Night>, today: LocalDate, period: Int) {
    val c = Panko.colors
    val days = period.coerceAtMost(90)
    val m = remember(nights, today, days) { SleepTiming.map(nights, today, days) } ?: return
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    PankoCard {
        CardTitle("When you sleep", trailing = "$days days")
        Text(shiftLine(m), style = Panko.type.caption, color = c.textMuted)
        Spacer(Modifier.height(Space.s))
        val rows = m.nights.size
        val strip = (rows * 4).coerceIn(60, 150).dp
        Canvas(Modifier.fillMaxWidth().height(strip + 96.dp).semantics {
            contentDescription = "Sleep and wake times of ${m.nights.size} nights between 21:00 and 11:00"
        }) {
            val hist = 34.dp.toPx(); val gap = 6.dp.toPx()
            val stripTop = hist + gap; val stripH = strip.toPx(); val wakeTop = stripTop + stripH + gap
            val w = size.width
            fun x(axisMin: Int) = axisMin / SleepTiming.AXIS_LEN_MIN.toFloat() * w
            val colW = w / SleepTiming.AXIS_HOURS
            val most = maxOf(m.asleepByHour.maxOrNull() ?: 1, m.wakeByHour.maxOrNull() ?: 1, 1)
            for (h in 0 until SleepTiming.AXIS_HOURS) {
                val a = m.asleepByHour[h] / most.toFloat() * hist
                if (a > 0) drawRoundRect(c.sleep, Offset(h * colW + colW * 0.2f, hist - a), Size(colW * 0.6f, a), CornerRadius(3.dp.toPx()))
                val b = m.wakeByHour[h] / most.toFloat() * hist
                if (b > 0) drawRoundRect(c.ready, Offset(h * colW + colW * 0.2f, wakeTop), Size(colW * 0.6f, b), CornerRadius(3.dp.toPx()))
            }
            // hour lines every three hours
            for (h in 0..SleepTiming.AXIS_HOURS step 3) drawLine(c.outline, Offset(x(h * 60), stripTop), Offset(x(h * 60), stripTop + stripH), 1f)
            val rowH = stripH / rows.coerceAtLeast(1)
            m.nights.forEachIndexed { i, n ->
                val y = stripTop + rowH * (i + 0.5f)
                val col = if (n.weekend) c.accent else c.sleep
                val x0 = x(SleepTiming.axis(n.onsetMin)); val x1 = x(SleepTiming.axis(n.wakeMin))
                drawLine(col.copy(alpha = 0.35f), Offset(x0, y), Offset(x1, y), (rowH * 0.5f).coerceIn(1f, 3.dp.toPx()), cap = StrokeCap.Round)
                val r = (rowH * 0.45f).coerceIn(1.2f, 2.5f.dp.toPx())
                drawCircle(col, r, Offset(x0, y)); drawCircle(col, r, Offset(x1, y))
            }
            val labelY = wakeTop + hist + 2.dp.toPx()
            for (h in 0 until SleepTiming.AXIS_HOURS step 3) {
                val t = tm.measure(Format.clock(SleepTiming.AXIS_START_MIN + h * 60), caption)
                drawText(t, topLeft = Offset((x(h * 60) - t.size.width / 2f).coerceIn(0f, w - t.size.width), labelY))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), modifier = Modifier.padding(top = Space.xs)) {
            LegendDot(c.sleep, "Fell asleep")
            LegendDot(c.ready, "Woke")
            LegendDot(c.accent, "Weekend night")
        }
        for (f in m.flags) Text("• " + f.text, style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.xs))
        Text("From Panko's sleep and wake estimates, not when you went to bed.", style = Panko.type.caption, color = c.textMuted,
            modifier = Modifier.padding(top = Space.s))
    }
}

private fun shiftLine(m: SleepTiming.TimeMap): String {
    val a = m.weekendAsleepShiftMin; val w = m.weekendWakeShiftMin
    if (a == null || w == null) return "${m.nights.size} nights. Weekends and weekdays are compared once there are two of each."
    fun part(what: String, d: Int) = if (abs(d) < 10) "$what about the same" else "$what ${Format.duration(abs(d))} ${if (d > 0) "later" else "earlier"}"
    return "At weekends: " + part("asleep", a) + ", " + part("up", w) + " than on weekdays."
}
