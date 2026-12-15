package panko.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.AppSettings
import panko.app.ring.GesturePresets
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko
import panko.core.PresetRules

/** What the Automatic presets sheet can change. */
data class ContextGestureActions(
    val setKnocks: (Boolean) -> Unit = {},
    val setRulesOn: (Boolean) -> Unit = {},
    val addRule: (PresetRules.Rule) -> Unit = {},
    val removeRule: (PresetRules.Rule) -> Unit = {},
    /** Apps with a launcher icon, as (package, name). */
    val loadApps: suspend () -> List<Pair<String, String>> = { emptyList() },
    /** Paired Bluetooth devices, as (address, name). */
    val hosts: () -> List<Pair<String, String>> = { emptyList() },
)

/** The one-line summary on the Gestures tab. */
fun contextSummary(s: AppSettings): String = listOfNotNull(
    if (s.contextKnocks) "calls and camera" else null,
    if (s.presetRulesOn) "by app or device" else null,
    if (s.autoTvPreset && s.remoteOn) "TV" else null,
).joinToString(" · ").ifEmpty { "Off" }.replaceFirstChar { it.uppercase() }

/**
 * Gestures that follow what you're doing: knocks for a ringing call and the camera, and presets that switch by
 * themselves for an app in front or a Bluetooth remote host.
 */
@Composable
fun ContextGesturesCard(s: AppSettings, accessibilityOn: Boolean, a: ContextGestureActions) {
    val c = Panko.colors
    val pm = LocalContext.current.packageManager
    fun appName(pkg: String): String? = try { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() } catch (_: Exception) { null }
    var pickApp by remember { mutableStateOf(false) }
    var pickHost by remember { mutableStateOf(false) }
    var choosePreset by remember { mutableStateOf<Pair<PresetRules.Kind, Pair<String, String>>?>(null) }

    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle("Automatic presets", Modifier.padding(top = Space.s))
        Text("Gestures that follow what the phone is doing.", style = Panko.type.caption, color = c.textMuted,
            modifier = Modifier.padding(top = Space.xs, bottom = Space.xs))
        SwitchRow("Knocks for calls and camera", s.contextKnocks,
            if (s.contextKnocks) "While a call rings, a knock silences it. With a camera app open, a knock takes the photo. This works with gesture control off"
            else "Off: knocks always run your own gestures", onChange = a.setKnocks)
        if (s.contextKnocks) {
            Text("Android only lets the phone app decline a call, so a knock (or palm up and a knock) silences the ringer; the call keeps going until you answer or it stops.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(bottom = Space.xs))
            if (!accessibilityOn) Text("The camera knock taps the shutter through Control other apps, which is off.",
                style = Panko.type.caption, color = c.warn, modifier = Modifier.padding(bottom = Space.xs))
        }
        Hairline()
        SwitchRow("Switch presets by app or device", s.presetRulesOn,
            "Panko's accessibility service tells it which app is in front (nothing else on screen is read). Your layout comes back a few seconds after you leave",
            onChange = a.setRulesOn)
        if (s.presetRulesOn) {
            val shown = s.presetRules.filter { it.kind == PresetRules.Kind.HOST || appName(it.match) != null }
            val hidden = s.presetRules.size - shown.size
            for (r in shown) {
                val who = if (r.kind == PresetRules.Kind.HOST) (if (r.match == PresetRules.ANY_HOST) "Any remote host" else r.match) else appName(r.match) ?: r.match
                val preset = GesturePresets.Preset.values().firstOrNull { it.name == r.preset }?.label ?: r.preset
                SettingRow(who, preset, if (r.kind == PresetRules.Kind.HOST) "Bluetooth remote connected · tap to remove" else "In front · tap to remove") { a.removeRule(r) }
            }
            if (hidden > 0) Text("$hidden more reader and video apps get the Reader preset once installed.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(vertical = Space.xs))
            if (!accessibilityOn) Text("Apps can only be seen with Control other apps on.", style = Panko.type.caption, color = c.warn)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(vertical = Space.s)) {
                SecondaryButton("Add an app", Modifier.weight(1f), icon = R.drawable.ic_smartphone) { pickApp = true }
                SecondaryButton("Add a device", Modifier.weight(1f), icon = R.drawable.ic_bluetooth) { pickHost = true }
            }
        }
        if (s.autoTvPreset && s.remoteOn) Text("The TV remote preset still switches on by itself when a TV connects (Bluetooth remote).",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(bottom = Space.s))
    }

    if (pickApp) {
        var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
        LaunchedEffect(Unit) { apps = a.loadApps() }
        ChoiceDialog("Which app?", apps?.map { it.first to it.second } ?: emptyList(), if (apps == null) "Loading…" else "No apps found",
            onPick = { pickApp = false; choosePreset = PresetRules.Kind.APP to it }, onDismiss = { pickApp = false })
    }
    if (pickHost) {
        val hosts = remember { a.hosts() }
        ChoiceDialog("Which device?", listOf(PresetRules.ANY_HOST to "Any remote host") + hosts, "Nothing paired yet",
            onPick = { pickHost = false; choosePreset = PresetRules.Kind.HOST to it }, onDismiss = { pickHost = false })
    }
    choosePreset?.let { (kind, who) ->
        val options = GesturePresets.Preset.values().filter { it != GesturePresets.Preset.TV || s.remoteOn }.map { it.name to it.label }
        ChoiceDialog("Preset for ${who.second}", options, "",
            onPick = { p ->
                // a device rule is kept by name (the remote reports names), any host by the wildcard
                val match = if (kind == PresetRules.Kind.HOST && who.first != PresetRules.ANY_HOST) who.second else who.first
                a.addRule(PresetRules.Rule(kind, match, p.first)); choosePreset = null
            }, onDismiss = { choosePreset = null })
    }
}

@Composable
private fun ChoiceDialog(title: String, options: List<Pair<String, String>>, empty: String, onPick: (Pair<String, String>) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, style = Panko.type.title) },
        text = {
            if (options.isEmpty()) Text(empty, style = Panko.type.body, color = Panko.colors.textMuted)
            else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                items(options.size) { i ->
                    val o = options[i]
                    Column(Modifier.fillMaxWidth().clickable { onPick(o) }.padding(vertical = Space.s)) {
                        Text(o.second, style = Panko.type.body, color = Panko.colors.text)
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Cancel", color = Panko.colors.text) } },
        containerColor = Panko.colors.surface,
    )
}
