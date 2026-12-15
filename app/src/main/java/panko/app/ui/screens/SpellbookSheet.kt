package panko.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import panko.app.data.AppSettings
import panko.app.ring.SpellActions
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoSwitch
import panko.app.ui.components.Pill
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko
import panko.core.FlickTuner
import panko.core.MotionLabel
import panko.core.SpellEngine

/** The Gestures row's one line. */
fun spellsSummary(s: AppSettings): String {
    val on = s.spells.count { it.enabled && it.ready(s.flickFit) }
    return when {
        !s.spellsOn -> "Off"
        s.flickFit == null -> "On · record your moves first"
        else -> "On · $on spell${if (on == 1) "" else "s"} ready"
    }
}

/**
 * Gestures › Spells: the switch, the spellbook (each spell's moves, what it does, on or off) and the motion recorder.
 * A spell can be switched on only once each quick move in it is recognised at least 90 % of the time from your
 * recorded takes ([FlickTuner]); the defaults start off.
 */
@Composable
fun SpellbookCard(s: AppSettings, actions: GestureActions, accessibilityOn: Boolean = true) {
    val c = Panko.colors
    var editing by remember { mutableStateOf<SpellEngine.Spell?>(null) }
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle("Spells", Modifier.padding(top = Space.s))
        Text("Short sequences of quick moves, like a flick and then a double knock, each running an action. Tilt and knock work as before; " +
            "a spell only takes over once it has begun with a flick, a snap or a shake (or palm up, then a flick).",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs, bottom = Space.xs))
        SwitchRow("Spells", s.spellsOn, if (s.spellsOn) "While gesture control is on, the ring sends 50 readings a second to spot flicks, which uses more of its battery"
            else "Off: no spells, and the ring streams as before", onChange = actions.setSpellsOn)
        Hairline()
        val fit = s.flickFit
        val ready = fit?.let { f -> MotionLabel.dynamicLabels.filter { f.ready(it) } } ?: emptyList()
        Text(when {
            fit == null -> "First record about $TAKES_PER_MOVE takes of each move, so Panko can learn how you do them."
            ready.isEmpty() -> "No move is recognised well enough yet (90 % from your takes). Record more takes, or do them more crisply, and fit again."
            else -> "Recognised well enough: " + ready.joinToString { it.title.lowercase() } + "."
        }, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(vertical = Space.s))
        SecondaryButton("Record moves", Modifier.fillMaxWidth(), onClick = actions.recordMoves)
        Spacer(Modifier.height(Space.s))
        for (sp in s.spells) {
            Hairline()
            SpellRow(sp, fit, accessibilityOn, onToggle = { on -> actions.saveSpells(s.spells.map { if (it.id == sp.id) it.copy(enabled = on) else it }) },
                onEdit = { editing = sp })
        }
        Hairline()
        SecondaryButton("Add a spell", Modifier.fillMaxWidth().padding(vertical = Space.s)) {
            editing = SpellEngine.Spell("s" + System.currentTimeMillis().toString(36), "", emptyList(), "media_play_pause")
        }
    }
    editing?.let { sp ->
        SpellEditor(sp, s.spells, isNew = s.spells.none { it.id == sp.id }, remoteOn = s.remoteOn, accessibilityOn = accessibilityOn,
            onSave = { new ->
                val list = if (s.spells.any { it.id == new.id }) s.spells.map { if (it.id == new.id) new else it } else s.spells + new
                actions.saveSpells(list); editing = null
            },
            onDelete = { actions.saveSpells(s.spells.filter { it.id != sp.id }); editing = null },
            onDismiss = { editing = null })
    }
}

@Composable
private fun SpellRow(sp: SpellEngine.Spell, fit: FlickTuner.Fit?, accessibilityOn: Boolean, onToggle: (Boolean) -> Unit, onEdit: () -> Unit) {
    val c = Panko.colors
    val ready = sp.ready(fit)
    val missing = sp.notReady(fit)
    val needsAccess = SpellActions.all.firstOrNull { it.id == sp.action }?.needsAccessibility == true && !accessibilityOn
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClickLabel = "Edit spell", onClick = onEdit)
        .padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(sp.name, style = Panko.type.body, color = c.text)
            Text(SpellEngine.describe(sp.steps) + " → " + SpellActions.label(sp.action), style = Panko.type.caption, color = c.textMuted)
            if (!ready) Text("Needs " + missing.joinToString { m ->
                m.title.lowercase() + (fit?.stats?.get(m)?.let { " (${FlickTuner.pct(it.accuracy)} of ${it.takes})" } ?: " (not recorded)") } +
                " at 90 %", style = Panko.type.caption, color = c.warn)
            if (needsAccess) Text("needs Panko allowed to control other apps", style = Panko.type.caption, color = c.warn)
        }
        Spacer(Modifier.width(Space.s))
        // a spell that isn't ready can be switched off, never on
        PankoSwitch(sp.enabled && ready, enabled = ready || sp.enabled, onChange = onToggle,
            modifier = Modifier.semantics { contentDescription = "${sp.name} on" })
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun SpellEditor(spell: SpellEngine.Spell, all: List<SpellEngine.Spell>, isNew: Boolean, remoteOn: Boolean, accessibilityOn: Boolean,
                        onSave: (SpellEngine.Spell) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    val c = Panko.colors
    var name by remember { mutableStateOf(spell.name) }
    var steps by remember { mutableStateOf(spell.steps) }
    var action by remember { mutableStateOf(spell.action) }
    var picking by remember { mutableStateOf(false) }
    // a changed spell has to earn "on" again only if its moves changed
    val draft = spell.copy(name = name.trim(), steps = steps, action = action, enabled = spell.enabled && steps == spell.steps)
    val problem = SpellEngine.problem(draft, all)
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.surface,
        title = { Text(if (isNew) "New spell" else "Edit spell", style = Panko.type.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.s)) {
                OutlinedTextField(name, { name = it.take(30) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Name") },
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = c.primary, cursorColor = c.primary))
                Text("Moves (up to ${SpellEngine.MAX_STEPS})", style = Panko.type.label, color = c.textMuted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (steps.isEmpty()) "Pick below" else SpellEngine.describe(steps), style = Panko.type.bodyStrong, color = c.text,
                        modifier = Modifier.weight(1f))
                    if (steps.isNotEmpty()) TextButton({ steps = steps.dropLast(1) }) { Text("Undo", color = c.text) }
                }
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    for (st in SpellEngine.Step.PALETTE) Pill(SpellEngine.describe(st), color = c.text, background = c.surfaceRaised) {
                        if (steps.size < SpellEngine.MAX_STEPS) steps = steps + st
                    }
                }
                Text("Does", style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { picking = !picking }.padding(vertical = Space.xs)) {
                    Text(SpellActions.label(action), style = Panko.type.body, color = c.text, modifier = Modifier.weight(1f))
                    Text(if (picking) "Close" else "Change", style = Panko.type.label, color = c.primary)
                }
                if (picking) {
                    // the remote's keys only once Panko is a Bluetooth remote (or if one is already chosen)
                    for (a in SpellActions.all.filter { !it.id.startsWith("hid_") || remoteOn || it.id == action }) {
                        Row(Modifier.fillMaxWidth().selectable(a.id == action, role = Role.RadioButton) { action = a.id; picking = false },
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(a.id == action, null, colors = RadioButtonDefaults.colors(selectedColor = c.primary))
                            Column(Modifier.padding(start = Space.s)) {
                                Text(a.label, style = Panko.type.body, color = c.text)
                                if (a.needsAccessibility && !accessibilityOn) Text("needs Panko allowed to control other apps", style = Panko.type.caption, color = c.warn)
                                if (a.id == "dnd_toggle") Text("needs Do Not Disturb access for Panko", style = Panko.type.caption, color = c.textMuted)
                            }
                        }
                    }
                }
                if (problem != null) Text(problem, style = Panko.type.caption, color = c.warn)
                if (!isNew) TextButton(onDelete) { Text("Delete this spell", color = c.bad) }
            }
        },
        confirmButton = { TextButton({ onSave(draft) }, enabled = problem == null) { Text("Save", color = if (problem == null) c.text else c.textFaint) } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel", color = c.text) } },
    )
}
