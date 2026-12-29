package panko.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.sp
import panko.app.data.Db
import panko.app.ui.components.CardTitle
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.PageHeader
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

data class DeveloperActions(
    val back: () -> Unit = {},
    /** Sends hex; returns an error message, or null when sent. Risky commands need [unlockDanger] first. */
    val send: (String) -> String? = { null },
    val deviceInfo: () -> Unit = {},
    val features: () -> Unit = {},
    /** A heart-rate reading with the raw pulse stream on (firmware V124+); the result shows in the log below. */
    val recordPulse: () -> Unit = {},
    /** "I felt something now" during a pulse recording: a timestamped line in the log. */
    val markPulse: () -> Unit = {},
    /** Ring position test: streams the accelerometer (like calibration) while on. Null (previews): no card. */
    val watchPosition: ((Boolean) -> Unit)? = null,
    /** Connects or lets go of a watch or chest strap that broadcasts its heart rate. Null (previews): no card. */
    val toggleReference: (() -> Unit)? = null,
    /** Starts (true) or stops a whole-day recording of the ring's raw pulse. Null (previews): no card. */
    val recordDay: ((Boolean) -> Unit)? = null,
    /** Notes what the wearer is doing from now on, for labelling the day's recording. */
    val markActivity: (String) -> Unit = {},
    /** Switches the moving-readings trial. Null (previews): no card. */
    val setMovingReadings: ((Boolean) -> Unit)? = null,
)

/** For poking at the ring: a live packet console, a raw command line, and the event log. */
@Composable
fun DeveloperScreen(packets: List<Db.Packet>, log: List<Pair<Long, String>>, actions: DeveloperActions, listState: LazyListState = rememberLazyListState(),
                    /** The pulse recording's countdown while one runs, so the button shows it would stop it. */
                    recording: String? = null,
                    /** The watch or chest strap recorded beside the ring, when [DeveloperActions.toggleReference] is set. */
                    reference: panko.app.ring.ReferenceHeart.State = panko.app.ring.ReferenceHeart.State(),
                    /** The whole-day recording's state line while one runs, when [DeveloperActions.recordDay] is set. */
                    day: String? = null,
                    /** Why a whole-day recording did not start or how it ended, while none runs. */
                    dayNote: String? = null,
                    /** Whether the moving-readings trial is on, when [DeveloperActions.setMovingReadings] is set. */
                    movingReadings: Boolean = false) {
    val mono = Panko.type.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.5.sp)
    val fmt = remember { DateTimeFormatter.ofPattern("HH:mm:ss") }
    var hex by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        item {
            PageHeader("Developer", actions.back)
        }
        actions.watchPosition?.let { w -> item { RingPositionCard(w) } }
        actions.toggleReference?.let { toggle ->
            item {
                PankoCard {
                    CardTitle("Reference heart rate", trailing = reference.bpm?.let { "$it bpm" })
                    Text("Records a sports watch or chest strap beside the ring, to check the ring against. Start the heart rate " +
                        "broadcast on the watch first (many watches take one connection, so close the watch's own app). Values " +
                        "are saved with their time and come out with Save logs.",
                        style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                    Text(listOfNotNull(reference.status, reference.name, reference.values.takeIf { it > 0 }?.let { "$it values" }).joinToString(" · "),
                        style = Panko.type.bodyStrong, color = Panko.colors.text, modifier = Modifier.padding(top = Space.s))
                    Spacer(Modifier.height(Space.s))
                    SecondaryButton(if (reference.on) "Stop" else "Find a watch or strap", Modifier.fillMaxWidth(), onClick = toggle)
                }
            }
        }
        actions.setMovingReadings?.let { set ->
            item {
                PankoCard {
                    CardTitle("Readings while moving (trial)", trailing = if (movingReadings) "On" else "Off")
                    Text("When the ring takes one of its own periodic readings and your hand is moving, the phone listens to the raw signal " +
                        "and works the heart rate out with the new method. It keeps the value only when it is sure. A still hand keeps the " +
                        "ring's own value. Each reading leaves a line starting \"Periodic reading heard\" in the log below. Needs the phone in reach.",
                        style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                    Spacer(Modifier.height(Space.s))
                    SecondaryButton(if (movingReadings) "Turn it off" else "Turn it on", Modifier.fillMaxWidth()) { set(!movingReadings) }
                }
            }
        }
        actions.recordDay?.let { record ->
            item {
                PankoCard {
                    var marked by remember { mutableStateOf<String?>(null) }
                    CardTitle("All-day heart recording", trailing = if (day != null) "Running" else null)
                    Text("Streams the ring's raw pulse and hand movement for up to 24 hours and works a heart rate out of it every " +
                        "second, whatever you are doing. It carries on after a dropped link or a charge. Tap what you are doing when it " +
                        "changes; each tap is saved with its time. Everything comes out with Save logs. The ring's light stays on, so " +
                        "expect to charge it during the day. Keep Panko open in the background.",
                        style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                    (day ?: dayNote)?.let { Text(it, style = Panko.type.bodyStrong, color = Panko.colors.text, modifier = Modifier.padding(top = Space.s)) }
                    Spacer(Modifier.height(Space.s))
                    SecondaryButton(if (day != null) "Stop the recording" else "Start an all-day recording", Modifier.fillMaxWidth()) { record(day == null) }
                    if (day != null) {
                        for (row in listOf(listOf("Sitting", "Standing", "Walking"), listOf("Running", "Gym", "Riding"), listOf("Driving", "Eating", "Sleeping"), listOf("Ring off", "Other"))) {
                            Row(Modifier.padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                                for (label in row) SecondaryButton(label, Modifier.weight(1f)) { actions.markActivity(label); marked = label }
                            }
                        }
                        marked?.let { Text("Marked: $it", style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s)) }
                    }
                }
            }
        }
        item {
            PankoCard {
                CardTitle("Send a command")
                Text("Hex bytes, padded to 20. 0e, 4b, 53 and 54 can reset or re-bind the ring and ask for confirmation.",
                    style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                Spacer(Modifier.height(Space.m))
                OutlinedTextField(hex, { hex = it; error = null }, Modifier.fillMaxWidth(), singleLine = true, textStyle = mono.copy(fontSize = 14.sp),
                    placeholder = { Text("19 00 00 17 3b 01 0a 01", style = mono.copy(fontSize = 14.sp)) },
                    isError = error != null, supportingText = error?.let { e -> { Text(e) } },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Panko.colors.primary, cursorColor = Panko.colors.primary))
                Spacer(Modifier.height(Space.s))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    PrimaryButton("Send", Modifier.weight(1f)) { error = actions.send(hex) }
                    SecondaryButton("Info", Modifier.weight(1f), onClick = actions.deviceInfo)
                    SecondaryButton("Features", Modifier.weight(1f), onClick = actions.features)
                }
                Text("Info asks for firmware and address (0c); Features asks what the ring says it supports (20).",
                    style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s))
                Row(Modifier.padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    SecondaryButton(if (recording != null) "Stop recording" else "Record pulse", Modifier.weight(2f), onClick = actions.recordPulse)
                    SecondaryButton("Mark", Modifier.weight(1f), onClick = actions.markPulse)
                }
                if (recording != null) Text(recording, style = Panko.type.bodyStrong, color = Panko.colors.text, modifier = Modifier.padding(top = Space.s))
                Text("Firmware V124+. Record pulse streams the sensor's raw samples and hand movement for 5 minutes (ring on, " +
                    "hand resting still); tap it again to stop early. Mark notes the moment you feel something, such as a skipped beat. " +
                    "The summary appears in the log.",
                    style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s))
            }
        }
        item {
            PankoCard {
                // copy the list as text, oldest first, for notes or a bug report
                val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        CardTitle("Packets")
                        Text("Newest first · TX sent, RX received", style = Panko.type.caption, color = Panko.colors.textMuted)
                    }
                    SecondaryButton("Copy", enabled = packets.isNotEmpty(), onClick = {
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(packets.take(60).reversed().joinToString("\n") {
                            "${Instant.ofEpochMilli(it.tMs).atZone(ZoneId.systemDefault()).format(fmt)} ${it.dir.uppercase()} ${it.hex}" }))
                    })
                }
                Spacer(Modifier.height(Space.s))
                if (packets.isEmpty()) Text("Nothing yet.", style = Panko.type.body, color = Panko.colors.textMuted)
                for (p in packets.take(60)) {
                    val trimmed = p.hex.trimEnd('0').let { if (it.length % 2 == 1) it + "0" else it }.ifEmpty { "00" }.chunked(2).joinToString(" ")
                    // time and direction in their own column, so a wrapped payload hangs under the payload
                    Row {
                        Text("${Instant.ofEpochMilli(p.tMs).atZone(ZoneId.systemDefault()).format(fmt)} ${if (p.dir == "tx") "TX" else "RX"}",
                            style = mono, color = Panko.colors.textFaint)
                        Spacer(Modifier.width(Space.s))
                        // sent packets in blue, received in plain text: the two directions read apart at a glance
                        Text(trimmed, style = mono, color = if (p.dir == "tx") Panko.colors.oxygen else Panko.colors.text, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
        item {
            PankoCard {
                CardTitle("Event log")
                Spacer(Modifier.height(Space.s))
                // time in its own column, so a wrapped message stays indented under itself
                for ((t, m) in log.take(60)) Row {
                    Text(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()).format(fmt), style = mono, color = Panko.colors.textFaint)
                    Spacer(Modifier.width(Space.s))
                    Text(m, style = mono, color = Panko.colors.textMuted, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}


/**
 * Ring position (test): is the ring lying flat, and is it still? For finding out whether that can tell a ring on a
 * table from a ring on a finger. "This is flat" teaches which axis runs through the hole.
 */
@Composable
private fun RingPositionCard(watch: (Boolean) -> Unit) {
    var on by remember { mutableStateOf(false) }
    val look by panko.app.ring.RingPosition.look.collectAsState()
    val flatAxis by panko.app.ring.RingPosition.flatAxis.collectAsState()
    // the stream ends itself after ten minutes (calibration's forget-me timer): ask again while the card is on
    androidx.compose.runtime.LaunchedEffect(on) { while (on) { watch(true); kotlinx.coroutines.delay(60_000) } }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { if (on) watch(false); panko.app.ring.RingPosition.clear() } }
    val c = Panko.colors
    val names = listOf("X", "Y", "Z")
    PankoCard {
        CardTitle("Ring position (test)")
        Text("Shows live whether the ring lies flat and still. Lay the ring flat on a table, tap \"This is flat\", then wear it and watch.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        Row(Modifier.padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PrimaryButton(if (on) "Stop" else "Start", Modifier.weight(1f)) { on = !on; if (!on) { watch(false); panko.app.ring.RingPosition.clear() } }
            SecondaryButton("This is flat", Modifier.weight(1f), enabled = look != null) { look?.let { panko.app.ring.RingPosition.flatAxis.value = it.mainAxis } }
        }
        val l = look
        if (!on) return@PankoCard
        if (l == null) { Text("Waiting for the ring\u2026 (it must be connected to this app, and off its charger)", style = Panko.type.body, color = c.textMuted, modifier = Modifier.padding(top = Space.m)); return@PankoCard }
        val flat = flatAxis >= 0 && l.tilt(flatAxis) <= panko.app.ring.RingPosition.FLAT_MAX_TILT
        Text(when { flatAxis < 0 -> "FLAT: not set yet"; flat && l.still -> "FLAT AND STILL"; flat -> "FLAT, moving"; l.still -> "NOT FLAT, still"; else -> "NOT FLAT, moving" },
            style = Panko.type.headline, color = if (flat && l.still) c.primary else c.text, modifier = Modifier.padding(top = Space.m))
        val mono = Panko.type.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        Text("x %+.2f g   y %+.2f g   z %+.2f g   |g| %.2f".format(l.x, l.y, l.z, l.g), style = mono, color = c.text, modifier = Modifier.padding(top = Space.s))
        Text("tilt from vertical: X %.0f\u00B0  Y %.0f\u00B0  Z %.0f\u00B0".format(l.tilt(0), l.tilt(1), l.tilt(2)), style = mono, color = c.text)
        Text("gravity mostly along ${names[l.mainAxis]}; hole axis: ${if (flatAxis < 0) "not set" else names[flatAxis]}", style = mono, color = c.text)
        Text("movement over 2 s: %.3f g (%s; still is up to %.3f)".format(l.spread, if (l.still) "still" else "moving", panko.app.ring.RingPosition.STILL_MAX_SPREAD),
            style = mono, color = c.text)
    }
}
