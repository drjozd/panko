package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.BodySignals
import panko.core.DayTension
import panko.core.HeartZones

/** Last night against your own baseline: one row per signal, the verdict in the corner. */
@Composable
fun SignalsCard(r: BodySignals.Result?) {
    val c = Panko.colors
    PankoCard {
        // one mild oddity doesn't make a level, but the header shouldn't say "as usual" over an amber row
        CardTitle("Body signals", trailing = r?.takeIf { !it.learning }?.let {
            if (it.level == BodySignals.Level.CLEAR && it.raised.isNotEmpty()) "Mostly as usual" else it.level.label })
        Spacer(Modifier.height(Space.s))
        when {
            r == null -> Text("Appears after a night with the ring on, for the morning it ends.", style = Panko.type.body, color = c.textMuted)
            r.learning -> {
                val left = BodySignals.MIN_NIGHTS - r.baselineNights
                Text("Panko is learning your usual nights: $left more ${if (left == 1) "night" else "nights"} with the ring on.",
                    style = Panko.type.body, color = c.textMuted)
            }
            else -> {
                r.signals.forEachIndexed { i, s ->
                    if (i > 0) Hairline()
                    Row(Modifier.fillMaxWidth().padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                        val tint = when (s.points) { 0 -> c.good; 1 -> c.warn; else -> c.bad }
                        Box(Modifier.size(10.dp).clip(CircleShape).background(tint))
                        Spacer(Modifier.width(Space.m))
                        Column(Modifier.weight(1f)) {
                            Text(s.kind.label, style = Panko.type.bodyStrong, color = c.text)
                            Text(s.detail.replaceFirstChar { it.uppercase() }, style = Panko.type.caption, color = c.textMuted)
                        }
                        Text(when { s.points == 0 -> "In range"; s.kind == BodySignals.Kind.SLEEP -> "Lower"
                            s.kind == BodySignals.Kind.HRV -> if (s.points == 1) "Lower" else "Low"; s.points == 1 -> "Raised"; else -> "High" }, style = Panko.type.label,
                            color = if (s.points == 0) c.textMuted else c.text)
                    }
                }
                Spacer(Modifier.height(Space.s))
                Text("The night against your own recent weeks. Alcohol, a hard workout, a warm room and a short night move " +
                    "these just as a cold does, so this is a prompt to notice, not a diagnosis. All in range doesn't mean nothing is wrong.", style = Panko.type.caption, color = c.textMuted)
            }
        }
    }
}

/** The waking day hour by hour: calm, steady or tense, from heart rate while still. */
@Composable
fun TensionCard(day: DayTension.Day?, learning: Boolean) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Calm and tension", trailing = if (day?.hrv != null) "From variability" else "Estimate")
        Spacer(Modifier.height(Space.s))
        when {
            learning -> Text("Panko is learning your heart rate at rest during the day. This appears after a few days of wear.",
                style = Panko.type.body, color = c.textMuted)
            day == null || day.total == 0 -> Text("No still time with a heart rate on this day yet. It fills in after each sync.", style = Panko.type.body, color = c.textMuted)
            else -> {
                fun tint(s: DayTension.State?): Color = when (s) {
                    DayTension.State.CALM -> c.good
                    DayTension.State.STEADY -> c.good.copy(alpha = 0.35f)
                    DayTension.State.TENSE -> c.warn
                    null -> c.outline
                }
                // height says it too, for anyone who can't tell the colours apart: low = calm, tall = tense, a line = no data
                fun height(s: DayTension.State?) = when (s) { DayTension.State.CALM -> 12.dp; DayTension.State.STEADY -> 22.dp; DayTension.State.TENSE -> 32.dp; null -> 3.dp }
                val spoken = DayTension.State.entries.joinToString(", ") { "${it.label} ${day.percent(it)} percent" }
                Row(Modifier.fillMaxWidth().height(32.dp).semantics { contentDescription = spoken }, horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.Bottom) {
                    day.hourly.forEach { s -> Box(Modifier.weight(1f).height(height(s)).clip(RoundedCornerShape(3.dp)).background(tint(s))) }
                }
                Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                    listOf("00", "06", "12", "18").forEach { Text(it, style = Panko.type.caption, color = c.textFaint, modifier = Modifier.weight(1f)) }
                }
                Spacer(Modifier.height(Space.s))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                    DayTension.State.entries.forEach { s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).clip(CircleShape).background(tint(s)))
                            Spacer(Modifier.width(Space.xs))
                            Text("${s.label} ${day.percent(s)}%", style = Panko.type.label, color = c.text)
                        }
                    }
                }
                Spacer(Modifier.height(Space.s))
                Text(if (day.hrv != null) "Hour by hour: low bars calm, tall bars tense. Shares are of the ring's readings while you sat still. Heart-rate variability, " +
                    "against your own last two weeks of waking readings: the lowest fifth count as tense, the top 30 % as calm. Coffee, a meal, heat " +
                    "and a hard session still being paid for lower variability just as stress does."
                    else "Hour by hour: low bars calm, tall bars tense. Shares are of your time sitting still. Heart rate while still, against your own last two weeks: the slowest third " +
                    "of readings count as calm, the fastest fifth as tense. From heart rate alone this is cruder than a reading from heart-rate " +
                    "variability, which takes over once the ring's rest readings (firmware 1.209) have a few days behind them. Coffee, a meal or heat can read as tension.", style = Panko.type.caption, color = c.textMuted)
            }
        }
    }
}

/** Minutes in each heart-rate zone for the day. */
@Composable
fun ZonesCard(z: HeartZones.Day?) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Heart-rate zones", trailing = z?.takeIf { it.total > 0 }?.let { "${Format.duration(it.trainingMin)} steady or harder" })
        Spacer(Modifier.height(Space.s))
        if (z == null || z.total == 0) {
            Text("No time above ${HeartZones.floor(HeartZones.Zone.WARM_UP, z?.maxHr ?: HeartZones.maxHr(null))} bpm on this day.",
                style = Panko.type.body, color = c.textMuted)
        } else {
            val most = z.minutes.max().coerceAtLeast(1)
            val zones = HeartZones.Zone.entries
            zones.reversed().forEach { zone ->
                val min = z.minutes[zone.ordinal]
                val from = HeartZones.floor(zone, z.maxHr)
                val to = zones.getOrNull(zone.ordinal + 1)?.let { HeartZones.floor(it, z.maxHr) - 1 }
                Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.width(112.dp)) {
                        Text(zone.label, style = Panko.type.bodyStrong, color = c.text)
                        Text(if (to != null) "$from–$to bpm" else "$from+ bpm", style = Panko.type.caption, color = c.textMuted)
                    }
                    Box(Modifier.weight(1f).height(10.dp).clip(CircleShape).background(c.surfaceSunken)) {
                        if (min > 0) Box(Modifier.fillMaxWidth(min.toFloat() / most).height(10.dp).clip(CircleShape)
                            .background(c.heart.copy(alpha = 0.35f + 0.65f * zone.ordinal / (zones.size - 1))))
                    }
                    Text(Format.duration(min), style = Panko.type.label, color = c.text,
                        modifier = Modifier.width(64.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                }
            }
            Spacer(Modifier.height(Space.s))
            Text("Shares of a maximum of ${z.maxHr} bpm, estimated from your age. That estimate can be 10 bpm out for any one " +
                "person, so treat the zones as a guide.", style = Panko.type.caption, color = c.textMuted)
        }
    }
}
