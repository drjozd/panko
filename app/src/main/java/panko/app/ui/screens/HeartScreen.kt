package panko.app.ui.screens

import panko.core.ChargeTracker
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import panko.app.ui.components.TabHeader
import panko.app.ui.components.Sparkline
import panko.app.ui.components.Pill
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import panko.app.ui.components.DayStepper
import panko.app.ui.components.HeartDayChart
import panko.app.ui.components.LegendDot
import panko.app.ui.components.Overline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.ScreenHeader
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
 * Body on one screen: the day's heart rate, a spot check, and (from firmware V120) temperature. Body signals, the
 * trends and your own readings are listed under "More about this day", each row opening its own sheet.
 */
@Composable
fun HeartScreen(state: HeartState?, live: LiveRing, today: LocalDate, zone: ZoneId, batteryGuard: Boolean, actions: HeartActions,
                nowUtc: Long = System.currentTimeMillis() / 1000) {
    // the row of "More about this day" whose sheet is open
    var open by remember { mutableStateOf<String?>(null) }
    var notWorn by remember { mutableStateOf(false) }
    val more = if (state != null) moreAboutBody(state, zone, nowUtc, actions) { open = null } else emptyList()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = panko.app.ui.components.floatingNavClearance()),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        TabHeader("Body", state?.let { Format.day(it.date, today) }, state?.date?.takeIf { it >= today.minusDays(1) }?.let { Format.shortDate(it) },
            state != null && state.date < today, actions.previous, actions.next)
        if (state == null) return@Column
        DayCard(state, zone)
        NotWornRow(state.notWorn.size) { notWorn = true }
        state.feel?.let { FeelCard(it, actions.setFeel, actions.resetTuning) }
        state.energy?.let { EnergyCard(it, zone, nowUtc) }
        if (state.date == today) MeasureCard(live, actions)
        TemperatureCard(state.temperature, live, state.yours, state.date == today, actions, nowUtc)
        MoreCard("More about this day", more, actions.trends) { open = it }
    }
    MoreSheet(more, open) { open = null }
    if (notWorn && state != null) NotWornSheet(state, zone, nowUtc, actions) { notWorn = false }
}

/**
 * The rows under the day's cards: each with the one line that says whether it's worth opening. [close] shuts the
 * open sheet, for "Add" in Your readings, which opens the reading sheet instead.
 */
internal fun moreAboutBody(s: HeartState, zone: ZoneId, nowUtc: Long, actions: HeartActions, close: () -> Unit): List<MoreItem> = buildList {
    val signals = s.signals
    add(MoreItem("Body signals", when {
        signals == null -> "After a night with the ring on"
        signals.learning -> "Learning your usual nights"
        signals.level == panko.core.BodySignals.Level.CLEAR && signals.raised.isNotEmpty() -> "Mostly as usual"
        else -> signals.level.label
    }) { SignalsCard(signals) })
    s.hrvStatus?.let { r -> add(MoreItem("Variability status", r.status?.label ?: if (r.learning) "Learning your usual" else null) { HrvStatusCard(r) }) }
    s.nightDip?.let { t ->
        add(MoreItem("Night heart-rate dip", t.nights.lastOrNull { it.date == s.date }?.let { "${it.dipPct.roundToInt()} % on this night" }
            ?: "No figure for this night") { NightDipCard(t, s.date) })
    }
    val tension = s.tension
    add(MoreItem("Calm and tension", when {
        s.tensionLearning -> "Learning your heart rate at rest"
        tension == null || tension.total == 0 -> "No still time with a heart rate yet"
        else -> panko.core.DayTension.State.entries.joinToString(" · ") { "${it.label} ${tension.percent(it)}%" }
    }) { TensionCard(tension, s.tensionLearning) })
    add(MoreItem("Cardio fitness", s.cardio?.let { "VO2 max ${oneDecimal(it.vo2)}, an estimate" }
        ?: "After ${panko.core.CardioFitness.MIN_NIGHTS} nights with the ring on in two weeks") { CardioCard(s.cardio) })
    add(MoreItem("Resting heart rate · 30 nights", s.restingRange?.let { "Your usual: ${it.low.toInt()}–${it.high.toInt()} bpm" }
        ?: "After a few nights with the ring on") { RestingTrendCard(s) })
    val n = s.yours.recent.size
    add(MoreItem("Your readings", when (n) { 0 -> "From your thermometer, cuff, scale or oximeter"; 1 -> "1 in the last 30 days"; else -> "$n in the last 30 days" }) {
        YourReadingsCard(s.yours, zone, nowUtc, onAdd = { close(); actions.addReading(panko.core.ManualReading.Kind.TEMPERATURE) },
            onRemove = actions.removeReading)
    })
}

@Composable
private fun DayCard(s: HeartState, zone: ZoneId) {
    val c = Panko.colors
    // the reading under the finger while the chart is being explored; it lingers a moment after the finger lifts
    var picked by remember(s.dayStartUtc) { mutableStateOf<Pair<Long, Int>?>(null) }
    var touching by remember { mutableStateOf(false) }
    LaunchedEffect(touching, picked) { if (!touching && picked != null) { delay(3_000); picked = null } }
    PankoCard {
        CardTitle("Heart rate")
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(s.restingHr?.toString() ?: s.lowest?.toString() ?: "–", style = Panko.type.display, color = c.heart)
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
        if (s.minutes.isEmpty() && s.spots.isEmpty()) {
            Box(Modifier.fillMaxWidth().heightIn(min = 120.dp), contentAlignment = Alignment.Center) {
                Text("No heart rate recorded this day.", style = Panko.type.body, color = c.textMuted)
            }
        } else {
            HeartDayChart(s.dayStartUtc, s.minutes, s.spots, restingBand = s.restingRange, selected = picked,
                onExplore = { picked = it; touching = true }, onExploreEnd = { touching = false })
            Row(Modifier.padding(top = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.l)) {
                if (s.spots.isNotEmpty()) LegendDot(c.heart, "Spot checks", hollow = true)
                if (s.restingRange != null) LegendDot(c.ready.copy(alpha = 0.5f), "Your usual resting")
            }
        }
        Spacer(Modifier.height(Space.m))
        // the day's last blood-oxygen check sits beside the heart figures rather than on a row of its own
        val spo2 = s.spo2.lastOrNull()?.second
        StatRow(*listOfNotNull(
            Triple(s.lowest?.toString() ?: "–", "lowest", null),
            Triple(s.average?.toString() ?: "–", "average", null),
            Triple(s.highest?.toString() ?: "–", "highest", null),
            spo2?.let { Triple("$it%", "SpO₂", c.oxygen) },
        ).toTypedArray())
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
    val version = live.firmware?.filter(Char::isDigit)?.takeLast(3)?.toIntOrNull()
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
    val version = live.firmware?.filter(Char::isDigit)?.takeLast(3)?.toIntOrNull()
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
