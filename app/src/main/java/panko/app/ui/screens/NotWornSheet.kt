package panko.app.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import panko.app.data.HeartState
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.TimeDialog
import panko.app.ui.theme.Panko
import java.time.ZoneId

/** The row under the day's heart rate that opens [NotWornSheet]. */
@Composable
fun NotWornRow(marked: Int, onClick: () -> Unit) {
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.xs)) {
        SettingRow("Wasn't wearing the ring?", if (marked == 0) "Fix" else "$marked marked",
            description = "Leave out readings from when it was off your finger", onClick = onClick)
    }
}

/**
 * Not worn: mark a stretch of the day as "I wasn't wearing the ring". Its heart rate, oxygen, sleep and rest readings
 * are left out of the charts, the scores and Health Connect. Nothing is deleted: remove the mark and they are back.
 */
@Composable
fun NotWornSheet(state: HeartState, zone: ZoneId, nowUtc: Long, actions: HeartActions, onDismiss: () -> Unit) {
    val c = Panko.colors
    val dayEnd = state.date.plusDays(1).atStartOfDay(zone).toEpochSecond()
    val last = minOf(nowUtc, dayEnd - 60)
    var from by remember { mutableStateOf(minuteOf(maxOf(state.dayStartUtc, last - 3600), zone)) }
    var to by remember { mutableStateOf(minuteOf(last, zone)) }
    var pick by remember { mutableStateOf(0) }
    fun utc(minute: Int) = state.date.atStartOfDay(zone).plusMinutes(minute.toLong()).toEpochSecond()
    val inside = state.minutes.count { it.first >= utc(from) && it.first < utc(to) + 60 } + state.spots.count { it.first >= utc(from) && it.first < utc(to) + 60 }

    DetailsSheet("Not worn", onDismiss) {
        Text("If the ring was off your finger (on a desk, in a bag) and Panko still shows readings from then, mark that time here. " +
            "The readings are left out, not deleted, so you can bring them back.", style = Panko.type.caption, color = c.textMuted)
        PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            CardTitle(Format.shortDate(state.date), Modifier.padding(top = Space.s))
            SettingRow("From", clock(from), onClick = { pick = 1 })
            Hairline()
            SettingRow("To", clock(to), onClick = { pick = 2 })
        }
        if (to <= from) Text("\"To\" has to be later than \"From\".", style = Panko.type.caption, color = c.warn)
        else Text(if (inside == 0) "No heart-rate readings in that time." else "$inside heart-rate reading${if (inside == 1) "" else "s"} in that time will be left out.",
            style = Panko.type.caption, color = c.textMuted)
        PrimaryButton("Mark as not worn", enabled = to > from) { actions.markNotWorn(utc(from), utc(to) + 60) }
        if (state.notWorn.isNotEmpty()) PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            CardTitle("Marked as not worn", Modifier.padding(top = Space.s))
            state.notWorn.forEachIndexed { i, n ->
                if (i > 0) Hairline()
                SettingRow("${Format.time(n.fromUtc, zone)}–${Format.time(n.toUtc - 60, zone)}", "Undo", onClick = { actions.removeNotWorn(n) })
            }
        }
    }
    when (pick) {
        1 -> TimeDialog("From", from, onSave = { from = it; pick = 0 }, onDismiss = { pick = 0 })
        2 -> TimeDialog("To", to, onSave = { to = it; pick = 0 }, onDismiss = { pick = 0 })
    }
}

private fun minuteOf(utc: Long, zone: ZoneId): Int = java.time.Instant.ofEpochSecond(utc).atZone(zone).let { it.hour * 60 + it.minute }
private fun clock(minute: Int) = "%02d:%02d".format(minute / 60, minute % 60)
