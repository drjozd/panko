package panko.app.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import panko.app.data.SleepState
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ChoiceDialog
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.TimeDialog
import panko.app.ui.theme.Panko
import panko.core.NightEdits
import panko.core.SleepHabits
import java.time.LocalDate
import java.time.ZoneId

/** What Fix this night can do; the view model saves and re-scores. */
data class NightFixActions(
    val add: (NightEdits.Edit) -> Unit = {},
    val undo: (LocalDate) -> Unit = {},
    val reset: (LocalDate) -> Unit = {},
)

private sealed class Pick {
    object Start : Pick()
    object End : Pick()
    object Split : Pick()
    data class KeepPart(val atUtc: Long) : Pick()
    object AwakeFrom : Pick()
    data class AwakeTo(val fromUtc: Long) : Pick()
}

/**
 * Fix this night: set when you fell asleep and woke, split a night that was two, join a sleep next to it, or mark time
 * awake in bed. Every change is kept, so the last can be undone and all of them reset to what Panko detected.
 */
@Composable
fun NightFixSheet(state: SleepState, zone: ZoneId, actions: NightFixActions, onDismiss: () -> Unit) {
    val c = Panko.colors
    val date = state.date
    val fix = state.fix
    val night = state.night?.night
    var pick by remember { mutableStateOf<Pick?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun minute(utc: Long) = SleepHabits.minuteOfDay(utc, zone)
    fun save(e: NightEdits.Edit) {
        if (!NightEdits.valid(e, zone)) { problem = "That doesn't fit this night: times run from 18:00 the evening before to 14:00, and a night is at least 30 minutes."; return }
        // the night as it stands now is where the earlier changes left it: this one must do something to it
        if (!NightEdits.takes(night?.let { it.onsetUtc to it.wakeUtc }, emptyList(), e)) {
            problem = "That wouldn't change this night (it has to fall inside the night and leave at least 30 minutes), so it wasn't saved."; return
        }
        problem = null; actions.add(e)
    }
    fun at(min: Int): Long? = NightEdits.atNight(date, zone, min).also { if (it == null) problem = "Pick a time between 18:00 the evening before and 14:00." }

    DetailsSheet("Fix this night", onDismiss) {
        Text("If Panko got your night wrong, correct it here. The score, sleep debt, regularity and Ready all use your times. " +
            "Panko keeps what it detected, so you can go back to it.", style = Panko.type.caption, color = c.textMuted)
        PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            CardTitle("Times", Modifier.padding(top = Space.s))
            SettingRow("Fell asleep", night?.let { Format.time(it.onsetUtc, zone) } ?: "Set", onClick = { pick = Pick.Start })
            Hairline()
            SettingRow("Woke up", night?.let { Format.time(it.wakeUtc, zone) } ?: "Set", onClick = { pick = Pick.End })
            if (night != null) {
                Hairline()
                SettingRow("Split in two", description = "It was two sleeps: pick where they part and which one was the night", onClick = { pick = Pick.Split })
                Hairline()
                SettingRow("Awake in bed", description = "Lying awake that Panko counted as sleep", onClick = { pick = Pick.AwakeFrom })
                for ((a, b) in fix?.neighbours.orEmpty()) {
                    Hairline()
                    SettingRow("Join ${Format.time(a, zone)}–${Format.time(b, zone)}", description = "A still stretch next to the night; the time between counts as awake",
                        onClick = { save(NightEdits.Edit(date, NightEdits.Kind.MERGE, a, b)) })
                }
            }
        }
        problem?.let { Text(it, style = Panko.type.caption, color = c.warn) }
        val edits = fix?.edits.orEmpty()
        if (edits.isNotEmpty()) PankoCard {
            CardTitle("Your changes")
            for (e in edits) Text(NightEdits.describe(e, zone), style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.xs))
            Row(Modifier.fillMaxWidth().padding(top = Space.m)) {
                SecondaryButton("Undo last", Modifier.weight(1f)) { actions.undo(date) }
                androidx.compose.foundation.layout.Spacer(Modifier.padding(horizontal = Space.xs))
                SecondaryButton("Reset to detected", Modifier.weight(1f)) { actions.reset(date) }
            }
        }
    }

    val defaultStart = night?.onsetUtc?.let(::minute) ?: 23 * 60
    val defaultEnd = night?.wakeUtc?.let(::minute) ?: 7 * 60
    when (val p = pick) {
        null -> {}
        Pick.Start -> TimeDialog("Fell asleep", defaultStart, onSave = { m ->
            pick = null
            val a = at(m) ?: return@TimeDialog
            val b = night?.wakeUtc ?: NightEdits.atNight(date, zone, defaultEnd) ?: return@TimeDialog
            save(NightEdits.Edit(date, NightEdits.Kind.BOUNDS, a, b))
        }, onDismiss = { pick = null })
        Pick.End -> TimeDialog("Woke up", defaultEnd, onSave = { m ->
            pick = null
            val b = at(m) ?: return@TimeDialog
            val a = night?.onsetUtc ?: NightEdits.atNight(date, zone, defaultStart) ?: return@TimeDialog
            save(NightEdits.Edit(date, NightEdits.Kind.BOUNDS, a, b))
        }, onDismiss = { pick = null })
        Pick.Split -> TimeDialog("Split at", night?.let { minute((it.onsetUtc + it.wakeUtc) / 2) } ?: 3 * 60, onSave = { m ->
            pick = at(m)?.let { Pick.KeepPart(it) }
        }, onDismiss = { pick = null })
        is Pick.KeepPart -> ChoiceDialog("Which part was the night?", listOf("Before ${Format.time(p.atUtc, zone)}", "After ${Format.time(p.atUtc, zone)}"), -1,
            onPick = { i ->
                pick = null
                save(NightEdits.Edit(date, if (i == 0) NightEdits.Kind.SPLIT_KEEP_FIRST else NightEdits.Kind.SPLIT_KEEP_SECOND, p.atUtc))
            }, onDismiss = { pick = null })
        Pick.AwakeFrom -> TimeDialog("Awake from", night?.let { minute((it.onsetUtc + it.wakeUtc) / 2) } ?: 3 * 60, onSave = { m ->
            pick = at(m)?.let { Pick.AwakeTo(it) }
        }, onDismiss = { pick = null })
        is Pick.AwakeTo -> TimeDialog("Awake until", minute(p.fromUtc + 30 * 60), onSave = { m ->
            pick = null
            val b = at(m) ?: return@TimeDialog
            save(NightEdits.Edit(date, NightEdits.Kind.AWAKE, p.fromUtc, b))
        }, onDismiss = { pick = null })
    }
}
