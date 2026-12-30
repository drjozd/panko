package panko.app.ui.screens

import panko.core.ChargeTracker
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import panko.app.ui.components.TabHeader
import panko.app.ui.components.Sparkline
import panko.app.ui.components.Pill
import panko.app.ui.components.Kind
import panko.app.ui.components.HowWeKnow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import panko.app.R
import panko.app.data.BatteryOutlook
import panko.app.data.HeartState
import panko.app.ring.LiveRing
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.HeartDayChart
import panko.app.ui.components.HeartSpan
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.StatRow
import panko.app.ui.components.SwitchRow
import panko.app.ui.components.TrendLine
import panko.app.ui.theme.Panko
import panko.core.HeartRateProfile
import java.time.LocalDate
import java.time.ZoneId

data class HeartActions(
    val previous: () -> Unit = {},
    val next: () -> Unit = {},
    val measureHeartRate: () -> Unit = {},
    val measureSpo2: () -> Unit = {},
    val setProfile: (HeartRateProfile) -> Unit = {},
    val setBatteryGuard: (Boolean) -> Unit = {},
    val measureTemperature: () -> Unit = {},
    /** Opens the sheet for a reading from another device, starting on this kind. */
    val addReading: (panko.core.ManualReading.Kind) -> Unit = {},
    /** Deletes one of your readings (after the card has asked). */
    val removeReading: (panko.core.ManualReading) -> Unit = {},
    /** The raw pulse of the manual heart-rate reading in progress, read where it is drawn (empty when there is none). */
    val pulseLine: () -> IntArray = { IntArray(0) },
    /** Opens Trends; null in previews. */
    val trends: (() -> Unit)? = null,
    /** "How do you feel?" (1–5) and resetting Ready's tuning. */
    val setFeel: (Int) -> Unit = {},
    val resetTuning: () -> Unit = {},
    /** "I wasn't wearing the ring" from, to (UTC seconds), and taking such a mark away again. */
    val markNotWorn: (Long, Long) -> Unit = { _, _ -> },
    val removeNotWorn: (panko.app.data.NotWorn) -> Unit = {},
)

/**
 * The body today: heart rate, how you feel, energy, a spot check and (from firmware V120) temperature; then the
 * slower signals: your own readings, resting heart rate, the night dip, variability, tension and fitness.
 */
@Composable
fun HeartScreen(state: HeartState?, live: LiveRing, today: LocalDate, zone: ZoneId, batteryGuard: Boolean, actions: HeartActions,
                nowUtc: Long = System.currentTimeMillis() / 1000) {
    var notWorn by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = panko.app.ui.components.bottomNavClearance()),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        TabHeader("Body", state?.let { Format.day(it.date, today) }, state?.date?.takeIf { it >= today.minusDays(1) }?.let { Format.shortDate(it) },
            state != null && state.date < today, actions.previous, actions.next)
        if (state == null) return@Column
        // what you can start by hand comes first, so it is never buried under the day's figures
        if (state.date == today) MeasureCard(live, actions)
        DayCard(state, zone)
        NotWornRow(state.notWorn.size) { notWorn = true }
        state.feel?.let { FeelCard(it, actions.setFeel, actions.resetTuning) }
        state.energy?.let { EnergyCard(it, zone, nowUtc) }
        TemperatureCard(state.temperature, live, state.yours, state.date == today, actions, nowUtc)
        YourReadingsCard(state.yours, zone, nowUtc, onAdd = { actions.addReading(panko.core.ManualReading.Kind.TEMPERATURE) }, onRemove = actions.removeReading)
        SignalsCard(state.signals)
        RestingTrendCard(state)
        state.nightDip?.let { NightDipCard(it, state.date) }
        state.hrvStatus?.let { HrvStatusCard(it) }
        TensionCard(state.tension, state.tensionLearning)
        CardioCard(state.cardio)
        actions.trends?.let { TrendsRow(it) }
    }
    if (notWorn && state != null) NotWornSheet(state, zone, nowUtc, actions) { notWorn = false }
}

@Composable
private fun DayCard(s: HeartState, zone: ZoneId) {
    val c = Panko.colors
    // the reading under the finger while the chart is being explored; it lingers a moment after the finger lifts
    var picked by remember(s.dayStartUtc) { mutableStateOf<Pair<Long, Int>?>(null) }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(touching, picked) { if (!touching && picked != null) { delay(3_000); picked = null } }
    PankoCard {
        CardTitle("Heart rate", kind = Kind.MEASURED)
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(s.restingHr?.toString() ?: s.lowest?.toString() ?: "–", style = Panko.type.display, color = c.text)
                    Spacer(Modifier.width(Space.s))
                    Text(if (s.restingHr != null) "resting" else "lowest", style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                // the latest reading, which Today leads with, so the two screens connect
                picked?.let { p ->
                    Text("${p.second} bpm", style = Panko.type.label, color = c.heart)
                    Text("at ${Format.time(p.first, zone)}" + if (p in s.spots) " · spot check" else "", style = Panko.type.caption, color = c.textMuted)
                } ?: (s.minutes + s.spots).maxByOrNull { it.first }?.let { (t, bpm) ->
                    Text("Latest $bpm bpm", style = Panko.type.label, color = c.text)
                    Text("at ${Format.time(t, zone)} · ${s.minutes.size + s.spots.size} readings", style = Panko.type.caption, color = c.textMuted)
                } ?: Text("No readings", style = Panko.type.caption, color = c.textMuted)
            }
        }
        Spacer(Modifier.height(Space.m))
        if (s.minutes.isEmpty() && s.spots.isEmpty() && s.moving.isEmpty() && s.phoneMoving.isEmpty() && s.activities.all { it.line.isEmpty() }) {
            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
                Text("No heart rate recorded this day.", style = Panko.type.body, color = c.textMuted)
            }
        } else {
            HeartDayChart(s.dayStartUtc, s.minutes, s.spots, restingBand = s.restingRange, moving = s.moving, phoneMoving = s.phoneMoving,
                activities = s.activities.map { HeartSpan(it.startUtc, it.endUtc, it.line, band = !it.stream) }, selected = picked,
                onExplore = { picked = it; touching = true }, onExploreEnd = { touching = false })
        }
        Spacer(Modifier.height(Space.m))
        HeartKey(s, zone)
        Spacer(Modifier.height(Space.m))
        // the day's last blood-oxygen check sits beside the heart figures rather than on a row of its own
        val spo2 = s.spo2.lastOrNull()?.second
        StatRow(*listOfNotNull(
            Triple(s.lowest?.toString() ?: "–", "lowest", null),
            Triple(s.average?.toString() ?: "–", "average", null),
            Triple(s.highest?.toString() ?: "–", "highest", null),
            spo2?.let { Triple("$it%", "SpO₂", c.oxygen) },
        ).toTypedArray())
        HowWeKnow(null,
            "Resting" to "The lowest heart rate you held for a few readings in a row while asleep. It is measured from pulses of green light on your finger, not from the heart's electrical signal.",
            "Left out" to "Readings taken while your hand moved, and lone jumps far from the readings around them.",
            "Code" to "core/HeartFilter.kt")
    }
}

private enum class KeyMark { LINE, RING, FAINT, PHONE_DOT, ACTIVITY, STREAM, BAND }

/**
 * What every mark on the day's chart is, how many there are and whether it counts in lowest, average and highest:
 * always on the card, never behind a tap. The four kinds of reading are listed even on a day without any, so the
 * difference between a single reading and an activity is there to read before you need it.
 */
@Composable
private fun HeartKey(s: HeartState, zone: ZoneId) {
    val c = Panko.colors
    // an activity has a start and a stop of your own; a stream (continuous reading) runs by itself in half-hour pieces
    val acts = s.activities.filter { !it.stream }
    val streamed = s.activities.filter { it.stream }.sumOf { it.line.size }
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text("What's on this graph", style = Panko.type.label, color = c.text)
        // one box for each answer to "does it count?", so the answer belongs to the box and not to a word beside the text
        KeyGroup("Counted in lowest, average and highest", c.good) {
            KeyRow(KeyMark.LINE, "Automatic readings", "The ring measures by itself while your hand is still.", s.minutes.size)
            KeyRow(KeyMark.RING, "Readings you started", "From Measure, on this page.", s.spots.size)
        }
        KeyGroup("Shown, not counted", c.textMuted) {
            KeyRow(KeyMark.FAINT, "Read while moving", "Your hand was moving: this can be your arm's swing, not your pulse.", s.moving.size)
            if (s.phoneMoving.isNotEmpty()) KeyRow(KeyMark.PHONE_DOT, "Moving readings, new method",
                "Worked out by your phone from the ring's signal while your hand moved. On trial.", s.phoneMoving.size)
            if (streamed > 0) KeyRow(KeyMark.STREAM, "Continuous reading",
                "The ring streams all day and your phone follows your heart rate. One value a minute, only when it is sure.", streamed)
            KeyRow(KeyMark.ACTIVITY, "Activities you started",
                if (acts.isEmpty()) "Start one on Activity: the ring streams its signal and your phone follows your heart rate through the movement."
                else acts.joinToString("\n") { a ->
                    val min = ((a.endUtc - a.startUtc) / 60).toInt()
                    "${a.label} ${Format.time(a.startUtc, zone)}, $min min: " +
                        (if (a.average != null) "average ${a.average}, highest ${a.highest}" else "no heart rate found")
                }, acts.size)
            if (s.restingRange != null) KeyRow(KeyMark.BAND, "Your usual resting", "Where your resting heart rate has sat over the last 90 days.", null)
        }
        if (s.spikes > 0) Text("Left out: ${s.spikes} lone ${if (s.spikes == 1) "jump" else "jumps"} far from the readings around ${if (s.spikes == 1) "it" else "them"}.",
            style = Panko.type.caption, color = c.textMuted)
        Text("A single reading can't be trusted while you move. To follow your heart rate on the move, start an activity.",
            style = Panko.type.caption, color = c.textMuted)
    }
}

@Composable
private fun KeyGroup(title: String, color: androidx.compose.ui.graphics.Color, rows: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Panko.colors.surfaceRaised).padding(Space.m),
        verticalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(title, style = Panko.type.label, color = color)
        rows()
    }
}

@Composable
private fun KeyRow(mark: KeyMark, name: String, what: String, count: Int?) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Canvas(Modifier.padding(top = 3.dp).size(width = 22.dp, height = 12.dp)) {
            val mid = Offset(size.width / 2, size.height / 2)
            when (mark) {
                KeyMark.LINE -> drawLine(c.heart, Offset(0f, mid.y), Offset(size.width, mid.y), 2.dp.toPx(), cap = StrokeCap.Round)
                KeyMark.RING -> drawCircle(c.heart, 4.dp.toPx(), mid, style = Stroke(2.5.dp.toPx()))
                KeyMark.FAINT -> drawCircle(c.heart.copy(alpha = if (c.isDark) 0.45f else 0.75f), 2.5.dp.toPx(), mid)
                KeyMark.PHONE_DOT -> drawCircle(c.accent, 3.dp.toPx(), mid)
                KeyMark.STREAM -> drawLine(c.accent, Offset(0f, mid.y), Offset(size.width, mid.y), 2.dp.toPx(), cap = StrokeCap.Round)
                KeyMark.ACTIVITY -> {
                    drawRect(c.accent.copy(alpha = if (c.isDark) 0.22f else 0.16f))
                    drawLine(c.accent, Offset(2.dp.toPx(), mid.y), Offset(size.width - 2.dp.toPx(), mid.y), 2.dp.toPx(), cap = StrokeCap.Round)
                }
                KeyMark.BAND -> drawRect(c.usual.copy(alpha = 0.6f), Offset(0f, 2.dp.toPx()), Size(size.width, size.height - 4.dp.toPx()))
            }
        }
        Spacer(Modifier.width(Space.s))
        Column(Modifier.weight(1f)) {
            Text(name, style = Panko.type.label, color = c.text)
            Text(what, style = Panko.type.caption, color = c.textMuted)
        }
        // the count in a column of its own, clear of the words
        Text(count?.toString() ?: "", style = Panko.type.label, color = c.text, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.padding(start = Space.l).width(36.dp))
    }
}

/**
 * Temperature from the ring's chip. With your thermometer readings it reads as your temperature, learnt by
 * [panko.core.BodyTemperature], with its ± and how sure Panko is; a fever is only flagged when the whole range is
 * warm. Without them it shows last night against your usual night. Today has "Add" for a thermometer reading.
 */
@Composable
private fun TemperatureCard(t: panko.app.data.TemperatureDay?, live: LiveRing, yours: panko.app.data.YourReadings, isToday: Boolean,
                            actions: HeartActions, nowUtc: Long) {
    val c = Panko.colors
    // the newest reading: one just asked for, or the last stored one of the day
    val fresh = live.chipTemp?.takeIf { isToday && nowUtc - live.chipTempAtUtc < 15 * 60 }
    val chip = fresh ?: t?.latest
    val chipAt = if (fresh != null) live.chipTempAtUtc else t?.readings?.lastOrNull()?.first
    val model = yours.temperature
    val est = chip?.let { model?.estimate(it) }
    val fever = est?.fever == true
    val offFinger = chip != null && chip < panko.core.BodyTemperature.WORN_MIN_C && model != null
    val version = live.firmwareNumber
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(36.dp).clip(CircleShape).background((if (fever) c.warn else c.accent).copy(alpha = if (c.isDark) 0.16f else 0.12f)),
                contentAlignment = Alignment.Center) {
                PankoIcon(R.drawable.ic_thermostat, null, tint = if (fever) c.warn else c.accent, size = 18.dp)
            }
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text("Temperature", style = Panko.type.label, color = c.textMuted)
                val dev = t?.deviation
                if (est != null) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("%.1f °C".format(est.value), style = Panko.type.numberSmall, color = if (fever) c.warn else c.text)
                        Spacer(Modifier.width(Space.xs))
                        Text("±%.1f".format(est.plusMinus), style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(bottom = 2.dp))
                    }
                    Text(listOfNotNull(
                        when {
                            fever -> "Possible fever"
                            est.confidence == panko.core.BodyTemperature.Confidence.LEARNING -> "Learning"
                            est.outside -> "Outside your readings"
                            else -> est.confidence.label
                        },
                        chipAt?.let { Format.ago(it, nowUtc) },
                        dev?.let { "night %+.1f°".format(it) },
                    ).joinToString(" · "), style = Panko.type.caption, color = if (fever) c.warn else c.textMuted, maxLines = 1)
                } else {
                    Text(when {
                        offFinger -> "Not on your finger"
                        dev != null -> "%+.1f° vs your usual night".format(dev)
                        t?.usual != null -> "No reading last night"
                        t != null -> "Learning your usual"
                        else -> "No readings yet"
                    }, style = Panko.type.bodyStrong, color = c.text)
                    Text(when {
                        // the reading you just asked for, raw, until a thermometer reading turns it into °C
                        chip != null -> "Ring chip %.1f °C".format(chip) + (chipAt?.let { " · " + Format.ago(it, nowUtc) } ?: "")
                        version != null && version < 120 -> "Needs ring firmware V120 or later"
                        else -> "Read every 5 minutes while you wear the ring"
                    }, style = Panko.type.caption, color = c.textMuted)
                }
            }
            if (t != null && t.readings.size >= 3) Sparkline(t.readings, if (fever) c.warn else c.accent, Modifier.width(80.dp), height = 32.dp)
        }
        if (isToday && (version == null || version >= 120)) Row(Modifier.padding(top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
            val n = model?.n ?: 0
            Text(when {
                n == 0 -> "Add a thermometer reading and Panko learns to read °C"
                n < panko.core.BodyTemperature.MIN_PAIRS -> "From $n thermometer reading${if (n == 1) "" else "s"}: ${panko.core.BodyTemperature.MIN_PAIRS - n} more to trust it"
                else -> "From $n thermometer readings. Cold fingers read low, even in a fever's first chills"
            }, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.weight(1f))
            Pill("Add", color = c.text, onClick = { actions.addReading(panko.core.ManualReading.Kind.TEMPERATURE) })
        }
    }
}

@Composable
private fun MeasureCard(live: LiveRing, actions: HeartActions) {
    val c = Panko.colors
    val spot = live.spot
    val version = live.firmwareNumber
    val temperature = version == null || version >= 120
    PankoCard {
        CardTitle("Measure now")
        Spacer(Modifier.height(Space.xs))
        val text = when {
            !live.connected -> "Connect the ring to measure."
            spot == null -> "Hand still, ring snug: up to a minute."
            spot.running -> "${if (spot.kind == panko.core.SessionScheduler.Spot.HEART_RATE) "Heart rate" else "Blood oxygen"}: ${spot.value?.let { v -> if (spot.kind == panko.core.SessionScheduler.Spot.SPO2) "$v%" else "$v bpm" } ?: ""} ${spot.message}"
            else -> spot.value?.let { v -> "Last result: ${if (spot.kind == panko.core.SessionScheduler.Spot.SPO2) "$v% blood oxygen" else "$v bpm"}" } ?: spot.message
        }
        // instructions read as a description; a measurement in progress or a result reads as content
        Text(text.trim(), style = if (spot?.running == true || spot?.value != null) Panko.type.body else Panko.type.caption,
            color = if (spot?.running == true) c.text else c.textMuted)
        // your pulse as the ring sees it, while a heart-rate reading runs (firmware V124 and later send it)
        if (spot?.running == true && spot.kind == panko.core.SessionScheduler.Spot.HEART_RATE) {
            val raw = actions.pulseLine()
            val line = remember(raw) { panko.core.PulseLine.heights(raw) }
            // once a second of signal is in, the space stays (a sensor restart empties the line for a moment)
            if (raw.size >= 24) {
                Spacer(Modifier.height(Space.s))
                panko.app.ui.components.PulseTrace(line, c.heart)
            }
        }
        Spacer(Modifier.height(Space.s))
        val busy = spot?.running == true
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            // equal choices, so equal buttons; temperature answers in a second, so it never waits on the others
            SecondaryButton("Heart", Modifier.weight(1f), icon = R.drawable.ic_favorite_fill, enabled = live.connected && !busy, onClick = actions.measureHeartRate)
            SecondaryButton("SpO₂", Modifier.weight(1f), icon = R.drawable.ic_water_drop, enabled = live.connected && !busy, onClick = actions.measureSpo2)
            // not on the charger: it warms the chip
            if (temperature) SecondaryButton("Temp", Modifier.weight(1f), icon = R.drawable.ic_thermostat, enabled = live.connected && !live.onCharger,
                onClick = actions.measureTemperature)
        }
    }
}

@Composable
private fun RestingTrendCard(s: HeartState) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Resting heart rate · 30 nights", trailing = "bpm")
        Spacer(Modifier.height(Space.s))
        val values = s.restingTrend.map { it.second }
        if (values.count { it != null } < 2) {
            Text("Appears after a few nights with the ring on. Lower than your usual is usually a sign of good recovery.",
                style = Panko.type.body, color = c.textMuted)
        } else {
            val fmt = java.time.format.DateTimeFormatter.ofPattern("d MMM")
            TrendLine(values, c.heart, band = s.restingRange, description = "Resting heart rate over 30 nights",
                startLabel = s.restingTrend.first().first.format(fmt), endLabel = s.restingTrend.last().first.format(fmt))
            Spacer(Modifier.height(Space.s))
            Text(s.restingRange?.let { "Your usual: ${it.low.toInt()}–${it.high.toInt()} bpm (shaded). " }.orEmpty() +
                "A few bpm above it after alcohol, a late meal or a cold is common.", style = Panko.type.caption, color = c.textMuted)
        }
    }
}

/**
 * How often the ring measures heart rate, and what that costs in battery: one row on the Ring tab that opens the
 * choice, so the four options don't fill the screen.
 */
@Composable
fun ReadingsCard(profile: HeartRateProfile, b: BatteryOutlook, batteryGuard: Boolean,
                 setProfile: (HeartRateProfile) -> Unit, setBatteryGuard: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val outlook = when {
        b.percent == null -> "Battery unknown until the ring connects"
        b.charging -> if (b.percent >= ChargeTracker.FULL) "Ring charged, on the charger" else "Ring at ${b.percent}%, charging"
        b.fullChargeHours != null -> "About ${Format.hours(b.fullChargeHours)} per charge"
        else -> "Battery life shows after a few hours"
    }
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.xs)) {
        SettingRow("Heart-rate readings", profile.label, outlook, onClick = { open = true })
    }
    if (open) AlertDialog(
        onDismissRequest = { open = false }, containerColor = Panko.colors.surface,
        title = { Text("Heart-rate readings", style = Panko.type.title) },
        text = {
            Column {
                Text("More readings: better sleep stages and resting heart rate, less battery.", style = Panko.type.caption,
                    color = Panko.colors.textMuted, modifier = Modifier.padding(bottom = Space.m))
                for (p in HeartRateProfile.values()) {
                    ProfileOption(p, selected = p == profile) { setProfile(p) }
                    Spacer(Modifier.height(Space.s))
                }
                SwitchRow("Battery guard", batteryGuard, "Steps down if a charge wouldn't last a day", onChange = setBatteryGuard)
            }
        },
        confirmButton = { TextButton({ open = false }) { Text("Done", color = Panko.colors.text) } },
    )
}

@Composable
private fun ProfileOption(p: HeartRateProfile, selected: Boolean, onClick: () -> Unit) {
    val c = Panko.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            // the choice is shown in the neutral primary: red here would read as an error
            .background(c.surfaceRaised)
            .border(if (selected) 2.dp else 1.dp, if (selected) c.primary else c.surfaceRaised, RoundedCornerShape(16.dp))
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(p.label, style = Panko.type.bodyStrong, color = c.text)
            Text(p.summary, style = Panko.type.caption, color = c.textMuted)
        }
        Box(Modifier.size(22.dp).clip(CircleShape).border(2.dp, if (selected) c.primary else c.outline, CircleShape), contentAlignment = Alignment.Center) {
            if (selected) Box(Modifier.size(12.dp).clip(CircleShape).background(c.primary))
        }
    }
}
