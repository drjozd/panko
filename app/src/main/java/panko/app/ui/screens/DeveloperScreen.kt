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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.sp
import panko.app.R
import panko.app.data.Db
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Overline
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
)

/** For poking at the ring: a live packet console, a raw command line, and the event log. */
@Composable
fun DeveloperScreen(packets: List<Db.Packet>, log: List<Pair<Long, String>>, actions: DeveloperActions, listState: LazyListState = rememberLazyListState(),
                    /** The pulse recording's countdown while one runs, so the button shows it would stop it. */
                    recording: String? = null) {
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
