package panko.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.YourReadings
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ConfirmDialog
import panko.app.ui.components.Hairline
import panko.app.ui.components.Overline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Pill
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.TimeDialog
import panko.app.ui.theme.Panko
import panko.core.BodyTemperature
import panko.core.ManualReading
import panko.core.ManualReading.Kind
import panko.core.RingAgreement
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A reading from another device, typed in with what was going on: the kind, the value, when (now unless you say
 * otherwise), how you were and anything that might have moved it. Temperature asks where it was taken; blood
 * pressure takes both numbers.
 */
@Composable
fun ReadingSheet(initialKind: Kind, zone: ZoneId, nowUtc: Long, onSave: (ManualReading) -> Unit, onDismiss: () -> Unit) =
    PankoSheet(onDismiss) { ReadingForm(initialKind, zone, nowUtc, onSave) }

/** [ReadingSheet]'s content, on its own so screenshots can show it (a bottom sheet doesn't render there). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReadingForm(initialKind: Kind, zone: ZoneId, nowUtc: Long, onSave: (ManualReading) -> Unit) {
    val c = Panko.colors
    var kind by remember { mutableStateOf(initialKind) }
    var text by remember { mutableStateOf("") }
    var text2 by remember { mutableStateOf("") }
    var site by remember { mutableStateOf(ManualReading.Site.EAR) }
    var agoS by remember { mutableLongStateOf(0L) }
    var pickedUtc by remember { mutableStateOf<Long?>(null) }
    var posture by remember { mutableStateOf<ManualReading.Posture?>(null) }
    var context by remember { mutableStateOf(emptySet<ManualReading.Context>()) }
    var note by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    var pickTime by remember { mutableStateOf(false) }

    val utc = pickedUtc ?: (nowUtc - agoS)
    val reading = ManualReading(utc = utc, kind = kind, value = number(text), value2 = if (kind == Kind.BLOOD_PRESSURE) number(text2) else null,
        site = if (kind == Kind.TEMPERATURE) site else null, posture = posture, context = context, note = note.trim(), enteredUtc = nowUtc)
    val problem = reading.problem(nowUtc)

    Column {
        Text("Add a reading", style = Panko.type.headline, color = c.text)
        Text("From a thermometer, cuff, scale or oximeter. Panko compares them with the ring and learns how your body reads.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        Spacer(Modifier.height(Space.l))
        Chips {
            for (k in Kind.values()) TagChip(k.label, selected = k == kind) { if (k != kind) { kind = k; text = ""; text2 = ""; tried = false } }
        }
        Spacer(Modifier.height(Space.l))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            NumberField(text, { text = it }, if (kind == Kind.BLOOD_PRESSURE) "Top (systolic)" else kind.label, kind.unit, Modifier.weight(1f),
                isError = tried && problem != null, decimals = kind.decimals > 0)
            if (kind == Kind.BLOOD_PRESSURE) NumberField(text2, { text2 = it }, "Bottom (diastolic)", kind.unit, Modifier.weight(1f),
                isError = tried && problem != null, decimals = false)
        }
        if (kind == Kind.TEMPERATURE) {
            Section("Where")
            Chips { for (s in ManualReading.Site.values()) TagChip(s.label, selected = s == site) { site = s } }
        }

        Section("When")
        Chips {
            for ((label, s) in listOf("Now" to 0L, "15 min ago" to 900L, "30 min ago" to 1800L, "1 h ago" to 3600L))
                TagChip(label, selected = pickedUtc == null && agoS == s) { agoS = s; pickedUtc = null }
            TagChip(pickedUtc?.let { whenLabel(it, zone, nowUtc) } ?: "Other time…", selected = pickedUtc != null) { pickTime = true }
        }

        Section("You were")
        Chips {
            for (p in ManualReading.Posture.values()) TagChip(p.label, selected = p == posture) { posture = if (p == posture) null else p }
        }

        Section("Anything that might matter")
        Chips {
            for (x in ManualReading.Context.values()) TagChip(x.label, selected = x in context) { context = if (x in context) context - x else context + x }
        }
        Spacer(Modifier.height(Space.m))
        OutlinedTextField(note, { note = it.take(200) }, Modifier.fillMaxWidth(), placeholder = { Text("Note (optional)") },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.primary, cursorColor = c.primary))

        Spacer(Modifier.height(Space.m))
        Text(when {
            tried && problem != null -> problem
            kind == Kind.TEMPERATURE && pickedUtc == null && agoS == 0L ->
                "Wear the ring for 10 minutes first and keep it connected: Panko reads it the moment you save."
            kind == Kind.TEMPERATURE -> "Panko pairs it with what the ring read around that time."
            kind == Kind.HEART_RATE || kind == Kind.SPO2 -> "Panko compares it with the ring's own reading from the same few minutes."
            else -> "Kept with your data and in backups."
        }, style = Panko.type.caption, color = if (tried && problem != null) c.warn else c.textMuted)
        Spacer(Modifier.height(Space.l))
        PrimaryButton("Save", Modifier.fillMaxWidth()) { tried = true; if (problem == null) onSave(reading) }
    }
    if (pickTime) {
        val local = Instant.ofEpochSecond(utc).atZone(zone)
        TimeDialog("When was it?", local.hour * 60 + local.minute, onSave = { m ->
            val today = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()
            var t = today.atStartOfDay(zone).plusMinutes(m.toLong()).toEpochSecond()
            if (t > nowUtc + 60) t -= 86_400 // a time later than now means yesterday
            pickedUtc = t; pickTime = false
        }, onDismiss = { pickTime = false })
    }
}

/** Typed numbers: a comma counts as the decimal point. Not a number = NaN, which [ManualReading.problem] names. */
private fun number(s: String): Double = s.trim().replace(',', '.').toDoubleOrNull() ?: Double.NaN

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, unit: String, modifier: Modifier, isError: Boolean, decimals: Boolean) {
    OutlinedTextField(value, { v -> onChange(v.filter { it.isDigit() || (decimals && (it == '.' || it == ',')) }.take(6)) }, modifier,
        singleLine = true, label = { Text(label, maxLines = 1) }, suffix = { Text(unit) }, isError = isError,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimals) KeyboardType.Decimal else KeyboardType.Number, imeAction = ImeAction.Next),
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Panko.colors.primary, cursorColor = Panko.colors.primary))
}

@Composable
private fun Section(title: String) {
    Spacer(Modifier.height(Space.l))
    Overline(title)
    Spacer(Modifier.height(Space.xs))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(content: @Composable () -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalArrangement = Arrangement.spacedBy(Space.xs)) { content() }

private fun whenLabel(utc: Long, zone: ZoneId, nowUtc: Long): String {
    val t = Instant.ofEpochSecond(utc).atZone(zone)
    val today = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()
    val time = t.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when (t.toLocalDate()) {
        today -> "Today $time"
        today.minusDays(1) -> "Yesterday $time"
        else -> t.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())) + " $time"
    }
}

/**
 * Body › More about this day › Your readings: what your readings taught Panko (the temperature line with its ±, and how the ring's heart rate and
 * oxygen compare with your devices), then the readings themselves. Tap one to delete it.
 */
@Composable
fun YourReadingsCard(y: YourReadings, zone: ZoneId, nowUtc: Long, onAdd: () -> Unit, onRemove: (ManualReading) -> Unit) {
    val c = Panko.colors
    var confirm by remember { mutableStateOf<ManualReading?>(null) }
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CardTitle("Your readings", Modifier.weight(1f))
            Pill("Add", color = c.text, icon = R.drawable.ic_add, onClick = onAdd)
        }
        if (y.recent.isEmpty() && y.temperature == null) {
            Spacer(Modifier.height(Space.xs))
            Text("Type in readings from your own thermometer, blood-pressure cuff, scale or oximeter, with what was going on. " +
                "Panko uses them to turn the ring's chip into your temperature, and to tell how far its heart rate and oxygen can be trusted.",
                style = Panko.type.body, color = c.textMuted)
            return@PankoCard
        }
        Spacer(Modifier.height(Space.s))
        TemperatureLearnt(y.temperature, y.unpairedTemperatures)
        y.heartRate?.let { AgreementLine("Heart rate", it, "bpm") }
        y.oxygen?.let { AgreementLine("Blood oxygen", it, "points") }
        if (y.recent.isNotEmpty()) {
            Spacer(Modifier.height(Space.m))
            Overline("Last 30 days")
            for (r in y.recent.take(MAX_LISTED)) {
                Hairline()
                ReadingRow(r, zone, nowUtc) { confirm = r }
            }
            if (y.recent.size > MAX_LISTED) Text("and ${y.recent.size - MAX_LISTED} more (all are in your backups)",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
        }
    }
    confirm?.let { r ->
        ConfirmDialog("Delete this reading?", "${r.kind.label} ${r.display}, ${whenLabel(r.utc, zone, nowUtc)}. Panko stops learning from it" +
            " and removes it from Health Connect too.", "Delete", destructive = true,
            onConfirm = { onRemove(r); confirm = null }, onDismiss = { confirm = null })
    }
}

private const val MAX_LISTED = 12

@Composable
private fun TemperatureLearnt(m: BodyTemperature.Model?, unpaired: Int) {
    val c = Panko.colors
    Text("Temperature", style = Panko.type.bodyStrong, color = c.text)
    val lines = buildList {
        if (m == null) add("No thermometer reading paired with the ring yet. Take one with the ring on and connected.")
        else {
            val where = m.site?.label?.lowercase()?.let { " $it" } ?: ""
            val mid = m.estimate(m.meanChip)
            add("From ${m.n}$where reading${if (m.n == 1) "" else "s"}" + (mid?.let { " · ${it.confidence.label}, ±%.1f °C".format(it.plusMinus) } ?: ""))
            if (m.n < BodyTemperature.MIN_PAIRS)
                add("${BodyTemperature.MIN_PAIRS - m.n} more before Panko trusts it. Spread them over the day, when your hands are warm and when they're cool, so it learns the whole range.")
            add("Your readings: %.1f–%.1f °C, with the ring at %.1f–%.1f °C".format(m.bodyRange.start, m.bodyRange.endInclusive,
                m.chipRange.start, m.chipRange.endInclusive))
            add("Each degree on the ring moves your estimate %.2f °C".format(m.slope) +
                if (m.slope < 0.15) ": the ring mostly sees your finger, so the estimate stays near your usual" else "")
            m.ringShare?.let { add("The ring accounts for about ${(it * 100).roundToInt()}% of how your readings vary") }
            m.typicalMiss?.let { add("Checked against itself: leaving each reading out, its estimate missed by %.1f °C on average".format(it)) }
        }
        if (unpaired > 0) add("$unpaired reading${if (unpaired == 1) "" else "s"} had no ring reading on the finger nearby, so they don't count")
    }
    for (l in lines) Text(l, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = 2.dp))
}

@Composable
private fun AgreementLine(name: String, a: RingAgreement.Result, unit: String) {
    val c = Panko.colors
    Spacer(Modifier.height(Space.s))
    Text(name, style = Panko.type.bodyStrong, color = c.text)
    val diff = a.meanDiff.roundToInt()
    Text((if (diff == 0) "The ring matches your device on average" else
        "The ring reads ${abs(diff)} $unit ${if (diff > 0) "higher" else "lower"} than your device on average") +
        " (${a.n} reading${if (a.n == 1) "" else "s"}" + (a.sd?.let { ", give or take %.0f".format(it) } ?: "") + ")",
        style = Panko.type.caption, color = c.textMuted)
}

@Composable
private fun ReadingRow(r: ManualReading, zone: ZoneId, nowUtc: Long, onClick: () -> Unit) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Delete", onClick = onClick).padding(vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(r.display + (r.site?.let { " · ${it.label.lowercase()}" } ?: ""), style = Panko.type.body, color = c.text)
            val about = listOfNotNull(r.posture?.label, r.context.joinToString(", ") { it.label.substringBefore(" (") }.ifEmpty { null },
                r.note.ifBlank { null }).joinToString(" · ")
            if (about.isNotEmpty()) Text(about, style = Panko.type.caption, color = c.textMuted, maxLines = 2)
        }
        Spacer(Modifier.width(Space.m))
        Column(horizontalAlignment = Alignment.End) {
            Text(whenLabel(r.utc, zone, nowUtc), style = Panko.type.caption, color = c.textMuted)
            r.ringChip?.let { Text("ring %.1f °C".format(it), style = Panko.type.caption, color = c.textFaint) }
        }
    }
}
