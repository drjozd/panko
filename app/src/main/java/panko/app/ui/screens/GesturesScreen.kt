package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.AppSettings
import panko.app.ring.Actions
import panko.app.ring.LiveRing
import panko.app.ui.Format
import panko.app.ui.components.Callout
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PageHeader
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.PankoSwitch
import panko.app.ui.components.Pill
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.RoundIconButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko
import panko.core.PoseEngine
import kotlin.math.roundToInt

data class GestureActions(
    val back: () -> Unit = {},
    val setOn: (Boolean) -> Unit = {},
    val calibrate: () -> Unit = {},
    /** Practice: knocks, doubles and poses with hit or miss, then settings fitted to you. */
    val practice: () -> Unit = {},
    val setAction: (PoseEngine.Command, String) -> Unit = { _, _ -> },
    val setStreamRate: (Int) -> Unit = {},
    val setEnterPct: (Int) -> Unit = {},
    val setSettleMs: (Int) -> Unit = {},
    val setIdleOffMin: (Int) -> Unit = {},
    val setBuzz: (Boolean) -> Unit = {},
    val openAccessibility: () -> Unit = {},
    val setBroadcast: (Boolean) -> Unit = {},
    val setKnock: (Boolean) -> Unit = {},
    val setDoubleKnock: (Boolean) -> Unit = {},
    val setPalmKnock: (Boolean) -> Unit = {},
    val setKnockToConfirm: (Boolean) -> Unit = {},
    /** Roll to adjust: a knock at rest grabs a knob that turning the hand turns. */
    val setRollDial: (Boolean) -> Unit = {},
    val setRemote: (Boolean) -> Unit = {},
    /** Makes the phone visible for a couple of minutes so a TV or computer can pair with it. */
    val makeVisible: () -> Unit = {},
    /** Lists paired devices to connect the remote to. */
    val chooseRemoteHost: () -> Unit = {},
    val usePreset: (panko.app.ring.GesturePresets.Preset) -> Unit = {},
    val setAutoTv: (Boolean) -> Unit = {},
    val restoreGestures: () -> Unit = {},
    /** Calls, camera and automatic presets. */
    val context: ContextGestureActions = ContextGestureActions(),
    /** Spells › Record moves: the motion recorder page. */
    val recordMoves: () -> Unit = {},
    val setSpellsOn: (Boolean) -> Unit = {},
    val saveSpells: (List<panko.core.SpellEngine.Spell>) -> Unit = {},
)

/** One name per pose, used on this screen and in calibration. */
object PoseNames {
    fun of(p: PoseEngine.Pose): String = when (p) {
        PoseEngine.Pose.NEUTRAL -> "Rest"
        PoseEngine.Pose.LEFT -> "Tilt left"
        PoseEngine.Pose.RIGHT -> "Tilt right"
        PoseEngine.Pose.UP -> "Fingers up"
        PoseEngine.Pose.DOWN -> "Fingers down"
        PoseEngine.Pose.START -> "Palm up"
    }

    /** One glyph per pose: the direction your fingers point, a dot for rest, an open hand for palm up. */
    fun icon(p: PoseEngine.Pose): Int = when (p) {
        PoseEngine.Pose.NEUTRAL -> R.drawable.ic_radio_button_unchecked // an empty ring: the hand at rest
        PoseEngine.Pose.LEFT -> R.drawable.ic_arrow_back
        PoseEngine.Pose.RIGHT -> R.drawable.ic_arrow_forward
        PoseEngine.Pose.UP -> R.drawable.ic_arrow_upward
        PoseEngine.Pose.DOWN -> R.drawable.ic_arrow_downward
        PoseEngine.Pose.START -> R.drawable.ic_front_hand
    }

    val commands = linkedMapOf(
        PoseEngine.Command.LEFT to "Tilt left", PoseEngine.Command.RIGHT to "Tilt right",
        PoseEngine.Command.SELECT to "Fingers up", PoseEngine.Command.BACK to "Fingers down",
        PoseEngine.Command.CLICK to "Knock",
        PoseEngine.Command.DOUBLE_KNOCK to "Double knock",
    )
}

@Composable
fun GesturesScreen(s: AppSettings, live: LiveRing, accessibilityOn: Boolean, actions: GestureActions,
                   listState: LazyListState = rememberLazyListState(), remote: panko.app.ring.RemoteStatus = panko.app.ring.RemoteStatus(),
                   asTab: Boolean = false) {
    var picking by remember { mutableStateOf<PoseEngine.Command?>(null) }
    // the tab fits one screen: knocks, the remote, other apps and tuning each open as a sheet
    var section by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.l,
            bottom = if (asTab) panko.app.ui.components.floatingNavClearance() else Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        item {
            val header: @Composable (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit) -> Unit =
                { t -> if (asTab) panko.app.ui.components.ScreenHeader("Gestures", trailing = t) else PageHeader("Gestures", actions.back, t) }
            header {
                // the switch is gesture control (poses); knocks have their own switches below
                Text(if (s.gesturesOn) "On" else "Off", style = Panko.type.label, color = Panko.colors.textMuted)
                Spacer(Modifier.width(Space.s))
                PankoSwitch(s.gesturesOn, enabled = s.calibrated || s.gesturesOn,
                    onChange = { if (!it || s.calibrated) actions.setOn(it) }, modifier = Modifier.semantics { contentDescription = "Gesture control" })
            }
        }
        item { StatusCard(s, live, accessibilityOn, actions, onEdit = { picking = it }) }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.xs)) {
                SettingRow("Knocks", null, listOf(if (s.knockOn) "knock on" else "knock off", if (s.doubleKnockOn) "double knock on" else null,
                    if (s.palmKnockToggle) "palm up + knock" else null).filterNotNull().joinToString(" · ").replaceFirstChar { it.uppercase() },
                    icon = R.drawable.ic_vibration) { section = "Knocks" }
                Hairline()
                SettingRow("Bluetooth remote", null, when {
                    !s.remoteOn -> "Off"
                    remote.state == panko.app.ring.RemoteStatus.State.CONNECTED -> "Connected to ${remote.host}"
                    else -> "On, not connected"
                }, icon = R.drawable.ic_bluetooth) { section = "Bluetooth remote" }
                Hairline()
                SettingRow("Control other apps", null, if (accessibilityOn) "Back, Home and swipes work anywhere" else "Media and volume only",
                    icon = R.drawable.ic_smartphone) { section = "Control other apps" }
                Hairline()
                SettingRow("Automatic presets", null, contextSummary(s), icon = R.drawable.ic_sync) { section = "Automatic presets" }
                Hairline()
                SettingRow("Spells", null, spellsSummary(s), icon = R.drawable.ic_psychology) { section = "Spells" }
                Hairline()
                SettingRow("Tuning", null, "Recalibrate, readings a second, tilt needed, hold time", icon = R.drawable.ic_settings) { section = "Tuning" }
            }
        }
    }
    section?.let { title ->
        // each card carries its own title
        DetailsSheet(null, { section = null }) {
            when (title) {
                "Knocks" -> KnocksCard(s, actions, onEdit = { picking = it })
                "Bluetooth remote" -> RemoteCard(s, remote, actions)
                "Control other apps" -> OtherAppsCard(s, accessibilityOn, actions)
                "Automatic presets" -> ContextGesturesCard(s, accessibilityOn, actions.context)
                "Spells" -> SpellbookCard(s, actions, accessibilityOn)
                else -> TuningCard(s, actions, live.connected)
            }
        }
    }
    picking?.let { cmd ->
        ActionPicker(PoseNames.commands[cmd] ?: cmd.name, s.gestureActions[cmd] ?: Actions.NONE, accessibilityOn, s.remoteOn,
            onPick = {
                actions.setAction(cmd, it)
                // choosing what a double knock does switches it on; "Nothing" switches it off (a single knock then runs at once)
                if (cmd == PoseEngine.Command.DOUBLE_KNOCK) actions.setDoubleKnock(it != Actions.NONE)
                picking = null
            }, onDismiss = { picking = null })
    }
}

@Composable
private fun OtherAppsCard(s: AppSettings, accessibilityOn: Boolean, actions: GestureActions) {
    run {
            PankoCard {
                CardTitle("Control other apps")
                Text(if (accessibilityOn) "On: Back, Home and swipes work in any app."
                    else "Back, Home and swipes need Panko on under Accessibility. Media and volume always work.",
                    style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                if (!accessibilityOn) {
                    Spacer(Modifier.height(Space.m))
                    SecondaryButton("Open accessibility settings", Modifier.fillMaxWidth(), onClick = actions.openAccessibility)
                }
                Spacer(Modifier.height(Space.s))
                SwitchRow("Tell automation apps", s.broadcastGestures, "Lets Tasker and similar apps react to gestures; any app can listen",
                    onChange = actions.setBroadcast)
            }
        }
}

@Composable
private fun StatusCard(s: AppSettings, live: LiveRing, accessibilityOn: Boolean, actions: GestureActions, onEdit: (PoseEngine.Command) -> Unit) {
    val c = Panko.colors
    val (title, detail) = when {
        !s.calibrated -> "Not set up" to "Panko learns your hand positions once, in about a minute. Then the ring works as a remote." +
            if (!live.connected) " Connect the ring first." else ""
        !live.connected -> "Ring not connected" to "Gestures start when the ring is back"
        !s.gesturesOn -> "Off" to "Switch on to use the ring as a remote"
        live.gestureStandby -> "Asleep" to "Knock to wake"
        live.inputOn -> "On" to "${live.sensorHz.roundToInt()} readings a second${if (live.alignInfo.isNotEmpty()) " · ${live.alignInfo.lowercase()}" else ""}"
        else -> "On" to "Starting…"
    }
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = Panko.type.headline, color = c.text)
                Text(detail, style = Panko.type.label, color = c.textMuted)
            }
            // what the last gesture did, in the words of the mapping ("Next track"), not the engine's
            live.lastCommand?.takeIf { s.gesturesOn }?.let { cmd ->
                val did = when (cmd) {
                    PoseEngine.Command.INPUT_ON -> "Woke"
                    PoseEngine.Command.INPUT_OFF -> "Stopped"
                    else -> Actions.label(s.gestureActions[cmd] ?: Actions.NONE)
                }
                Pill("Last: $did")
            }
        }
        Spacer(Modifier.height(Space.l))
        // not set up yet: the pad is a preview, so it's dimmed rather than looking live
        Box(Modifier.alpha(if (s.calibrated) 1f else 0.45f)) {
            PoseGrid(live.pose.takeIf { s.gesturesOn && live.connected }, s.gestureActions, accessibilityOn, s.doubleKnockOn, onEdit)
        }
        PresetRow(s.preset, s.remoteOn, s.hasSavedActions, actions.usePreset)
        // the tiles say what each does; only how a tilt fires needs a line, and only when it isn't the usual aim + knock
        Text(if (s.knockToConfirm) "Tap a tile to change it" else "A tilt runs its tile straight away. Tap a tile to change it",
            style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s))
        Spacer(Modifier.height(Space.l))
        if (!s.calibrated) PrimaryButton("Calibrate", Modifier.fillMaxWidth(), enabled = live.connected, onClick = actions.calibrate)
    }
}

/**
 * The four directions laid out as a d-pad around rest, whose tile is a knock with the hand at rest; the corner tile is
 * a double knock at rest. The position your hand is in lights up.
 */
@Composable
private fun PoseGrid(current: PoseEngine.Pose?, actions: Map<PoseEngine.Command, String>, accessibilityOn: Boolean,
                     doubleKnockOn: Boolean, onEdit: (PoseEngine.Command) -> Unit) {
    fun label(cmd: PoseEngine.Command) = Actions.label(actions[cmd] ?: Actions.NONE)
    fun blocked(cmd: PoseEngine.Command) = !accessibilityOn && Actions.all.firstOrNull { it.id == actions[cmd] }?.needsAccessibility == true
    val commandOf = mapOf(PoseEngine.Pose.UP to PoseEngine.Command.SELECT, PoseEngine.Pose.DOWN to PoseEngine.Command.BACK,
        PoseEngine.Pose.LEFT to PoseEngine.Command.LEFT, PoseEngine.Pose.RIGHT to PoseEngine.Command.RIGHT,
        PoseEngine.Pose.NEUTRAL to PoseEngine.Command.CLICK)
    val cells = listOf(
        null, PoseEngine.Pose.UP to label(PoseEngine.Command.SELECT), null,
        PoseEngine.Pose.LEFT to label(PoseEngine.Command.LEFT), PoseEngine.Pose.NEUTRAL to label(PoseEngine.Command.CLICK), PoseEngine.Pose.RIGHT to label(PoseEngine.Command.RIGHT),
        null, PoseEngine.Pose.DOWN to label(PoseEngine.Command.BACK), null,
    )
    Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
        for (r in 0 until 3) Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            for (k in 0 until 3) {
                val cell = cells[r * 3 + k]
                Box(Modifier.weight(1f).aspectRatio(1.45f)) {
                    // the middle tile is a knock with the hand at rest, so it's named and drawn as one
                    val rest = cell?.first == PoseEngine.Pose.NEUTRAL
                    // the corner by the rest tile: two knocks with the hand at rest (Back on the TV remote preset)
                    if (r == 2 && k == 2) PoseCell(PoseEngine.Pose.NEUTRAL, if (doubleKnockOn) label(PoseEngine.Command.DOUBLE_KNOCK) else "Off",
                        false, Modifier.fillMaxSize(), name = "Double knock", icon = R.drawable.ic_vibration,
                        warn = doubleKnockOn && blocked(PoseEngine.Command.DOUBLE_KNOCK), onClick = { onEdit(PoseEngine.Command.DOUBLE_KNOCK) })
                    if (cell != null) PoseCell(cell.first, cell.second, cell.first == current, Modifier.fillMaxSize(),
                        name = if (rest) "Knock at rest" else PoseNames.of(cell.first),
                        icon = if (rest) R.drawable.ic_vibration else PoseNames.icon(cell.first),
                        warn = commandOf[cell.first]?.let(::blocked) == true, onClick = commandOf[cell.first]?.let { cmd -> { onEdit(cmd) } })
                }
            }
        }
    }
}

@Composable
private fun PoseCell(pose: PoseEngine.Pose, what: String, on: Boolean, modifier: Modifier, wide: Boolean = false, warn: Boolean = false,
                     name: String = PoseNames.of(pose), icon: Int = PoseNames.icon(pose), onClick: (() -> Unit)? = null) {
    val c = Panko.colors
    val fg = if (on) c.onPrimary else c.text
    val sub = if (on) c.onPrimary else c.textMuted
    // gestures you can remap are buttons (tap to change); a tile with nothing to change is outlined, not filled
    val shape = RoundedCornerShape(16.dp)
    val m = modifier.clip(shape).background(if (on) c.primary else if (onClick != null) c.surfaceRaised else Color.Transparent)
        .then(if (onClick == null && !on) Modifier.border(1.dp, c.outline, shape) else Modifier)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "Change what it does", onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) {
            contentDescription = "$name: $what${if (warn) ", needs accessibility" else ""}${if (on) ", your hand is here" else ""}" }
    if (wide) WideCell(icon, name, what, on, modifier)
    else Column(m.padding(Space.xs), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        // the same warning as in the list below: this action won't work until Panko may control other apps
        if (warn) PankoIcon(R.drawable.ic_warning, null, tint = if (on) fg else c.warn, size = 20.dp)
        else PankoIcon(icon, null, tint = fg, size = 20.dp)
        Spacer(Modifier.height(2.dp))
        // an action name like "Previous track" wraps rather than being cut off
        Text(what, style = Panko.type.label, color = fg, textAlign = TextAlign.Center, maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(name, style = Panko.type.caption, color = sub, maxLines = 1)
    }
}

/**
 * Knocks: tap the ring on a table or with a finger. Each has its own switch and action and works with gesture
 * control off; with it on, a knock at rest runs the knock action and a knock wakes it when asleep.
 */
@Composable
private fun KnocksCard(s: AppSettings, actions: GestureActions, onEdit: (PoseEngine.Command) -> Unit) {
    val c = Panko.colors
    fun does(cmd: PoseEngine.Command) = Actions.label(s.gestureActions[cmd] ?: Actions.NONE)
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle("Knocks", Modifier.padding(top = Space.s))
        Text(when {
            s.gesturesOn && s.knockToConfirm -> "Gesture control is on: a knock fires the tile you're tilted to. At rest a knock runs ${does(PoseEngine.Command.CLICK)}" +
                if (s.doubleKnockOn) " and a double knock ${does(PoseEngine.Command.DOUBLE_KNOCK)}." else "."
            s.gesturesOn -> "Gesture control is on: a tilt runs its tile, and a knock at rest runs ${does(PoseEngine.Command.CLICK)}."
            s.palmKnockToggle && s.calibrated -> "Tap the ring on a table, or snap your fingers. Panko glances at your hand first (under a second) to see if your palm is up."
            else -> "Tap the ring on a table, or snap your fingers. Works without gesture control."
        },
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs, bottom = Space.xs))
        SwitchRow("Knock", s.knockOn, when {
            s.knockOn -> "Runs ${does(PoseEngine.Command.CLICK)}"
            s.gesturesOn -> "Off: with gesture control off, a knock does nothing"
            else -> "Off: knocks do nothing"
        }, onChange = actions.setKnock)
        if (s.knockOn) SettingRow("A knock", does(PoseEngine.Command.CLICK)) { onEdit(PoseEngine.Command.CLICK) }
        Hairline()
        SwitchRow("Double knock", s.doubleKnockOn, if (s.doubleKnockOn) "Runs ${does(PoseEngine.Command.DOUBLE_KNOCK)}. Two knocks within about half a second (ring firmware V122)"
            else "Off", onChange = actions.setDoubleKnock)
        if (s.doubleKnockOn) SettingRow("A double knock", does(PoseEngine.Command.DOUBLE_KNOCK)) { onEdit(PoseEngine.Command.DOUBLE_KNOCK) }
        Hairline()
        SwitchRow("Tilt to aim, knock to fire", s.knockToConfirm,
            if (s.knockToConfirm) "A tilt only picks its action (it lights up in the grid); a knock or finger snap runs it"
            else "Off: a tilt runs its action straight away", onChange = actions.setKnockToConfirm)
        Hairline()
        SwitchRow("Palm up + knock: gestures on and off", s.palmKnockToggle,
            if (!s.calibrated) "Calibrate gestures first, so Panko knows your palm-up pose"
            else "Turn your palm up and knock or snap your fingers to start or stop gesture control, no app needed",
            enabled = s.calibrated, onChange = actions.setPalmKnock)
        Hairline()
        SwitchRow("Roll to adjust", s.rollDial, when {
            !s.calibrated -> "Calibrate gestures first, so Panko knows which way is level"
            s.rollDial -> "With gesture control on, knock with your hand level, then turn your hand: each small turn changes " +
                panko.app.ring.RollKnob.describe(s.preset) + ". Come back level or knock to let go. A knock alone waits a second before it runs"
            else -> "Off: knock and turn your hand like a knob to change the volume or scroll"
        }, enabled = s.calibrated, onChange = actions.setRollDial)
    }
}

@Composable
private fun WideCell(icon: Int, name: String, what: String, on: Boolean, modifier: Modifier, onClick: (() -> Unit)? = null) {
    val c = Panko.colors
    val fg = if (on) c.onPrimary else c.text
    val shape = RoundedCornerShape(16.dp)
    Row(modifier.clip(shape).background(if (on) c.primary else if (onClick != null) c.surfaceRaised else Color.Transparent)
        .then(if (onClick == null && !on) Modifier.border(1.dp, c.outline, shape) else Modifier)
        .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = "Change what it does", onClick = onClick) else Modifier)
        .semantics(mergeDescendants = true) { contentDescription = "$name: $what${if (on) ", your hand is here" else ""}" }
        .padding(horizontal = Space.m), verticalAlignment = Alignment.CenterVertically) {
        PankoIcon(icon, null, tint = fg, size = 20.dp)
        Spacer(Modifier.width(Space.s))
        Column {
            Text(what, style = Panko.type.label, color = fg, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Text(name, style = Panko.type.caption, color = if (on) c.onPrimary else c.textMuted, maxLines = 1)
        }
    }
}

@Composable
private fun TuningCard(s: AppSettings, actions: GestureActions, connected: Boolean = true) {
    PankoCard {
        CardTitle("Tuning")
        if (s.calibrated) {
            Spacer(Modifier.height(Space.s))
            SecondaryButton(if (connected) "Recalibrate" else "Recalibrate (connect the ring first)", Modifier.fillMaxWidth(),
                enabled = connected, onClick = actions.calibrate)
            Spacer(Modifier.height(Space.s))
            SecondaryButton("Practice and fit to my hand", Modifier.fillMaxWidth(), enabled = connected, onClick = actions.practice)
        }
        Spacer(Modifier.height(Space.m))
        Text("Sensor speed", style = Panko.type.body, color = Panko.colors.text)
        Text("Faster rates need Panko's patched firmware",
            style = Panko.type.caption, color = Panko.colors.textMuted)
        Spacer(Modifier.height(Space.s))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            listOf("1/s", "20/s", "50/s").forEachIndexed { i, label ->
                Pill(label, color = if (i == s.streamRate) Panko.colors.onPrimary else Panko.colors.text,
                    background = if (i == s.streamRate) Panko.colors.primary else Panko.colors.surfaceRaised) { actions.setStreamRate(i) }
            }
        }
        Spacer(Modifier.height(Space.l))
        LabeledSlider("Tilt needed", { "${it.roundToInt()}%" }, "How far into a pose before it counts; less is a lighter tilt",
            s.enterPct.toFloat(), 25f..80f) { actions.setEnterPct(it.roundToInt()) }
        LabeledSlider("Hold time", { "${(it / 10).roundToInt() * 10} ms" }, "How long a pose must hold before it fires",
            s.settleMs.toFloat(), 0f..1000f) { actions.setSettleMs((it / 10).roundToInt() * 10) }
    }
}

/** Whole layouts in one tap; the one in use is filled. "Your own" shows when the tiles match no preset. */
@Composable
private fun PresetRow(current: panko.app.ring.GesturePresets.Preset?, remoteOn: Boolean, saved: Boolean,
                      onPick: (panko.app.ring.GesturePresets.Preset) -> Unit) {
    val c = Panko.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s),
        modifier = Modifier.padding(top = Space.m)) {
        Text("Preset", style = Panko.type.label, color = c.textMuted)
        // TV remote presses the Bluetooth remote's keys: only offered while the remote is on
        for (p in panko.app.ring.GesturePresets.Preset.values().filter { it != panko.app.ring.GesturePresets.Preset.TV || remoteOn }) {
            val on = p == current
            Pill(p.label, color = if (on) c.onPrimary else c.text, background = if (on) c.primary else c.surfaceRaised) { onPick(p) }
        }
        if (current == null) Text("Your own", style = Panko.type.label, color = c.textMuted)
        else if (current != panko.app.ring.GesturePresets.Preset.MUSIC && saved) Text("Music puts yours back", style = Panko.type.caption, color = c.textMuted)
    }
}

/** A slider that only saves when you let go, so dragging never rebuilds the screen underneath you. */
@Composable
private fun LabeledSlider(title: String, format: (Float) -> String, description: String, current: Float,
                          range: ClosedFloatingPointRange<Float>, onDone: (Float) -> Unit) {
    var v by remember(current) { mutableFloatStateOf(current) }
    Column(Modifier.padding(bottom = Space.s)) {
        Row {
            Text(title, style = Panko.type.body, color = Panko.colors.text, modifier = Modifier.weight(1f))
            Text(format(v), style = Panko.type.bodyStrong, color = Panko.colors.text)
        }
        Text(description, style = Panko.type.caption, color = Panko.colors.textMuted)
        Slider(v, { v = it }, onValueChangeFinished = { onDone(v) }, valueRange = range, modifier = Modifier.semantics { contentDescription = title },
            colors = SliderDefaults.colors(thumbColor = Panko.colors.primary, activeTrackColor = Panko.colors.primary, inactiveTrackColor = Panko.colors.surfaceRaised))
    }
}

@Composable
private fun ActionPicker(gesture: String, selected: String, accessibilityOn: Boolean, remoteOn: Boolean, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    // "Remote:" keys only once Panko is a Bluetooth remote (or if one is already chosen)
    val list = Actions.all.filter { !it.id.startsWith("hid_") || remoteOn || it.id == selected }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(gesture, style = Panko.type.title) },
        text = {
            LazyColumn {
                items(list.size) { i ->
                    val a = list[i]
                    Row(
                        Modifier.fillMaxWidth().selectable(a.id == selected, role = Role.RadioButton) { onPick(a.id) }.padding(vertical = Space.s),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(a.id == selected, null, colors = RadioButtonDefaults.colors(selectedColor = Panko.colors.primary))
                        Column(Modifier.padding(start = Space.s)) {
                            Text(a.label, style = Panko.type.body, color = Panko.colors.text)
                            if (a.needsAccessibility && !accessibilityOn) Text("needs Panko allowed to control other apps", style = Panko.type.caption, color = Panko.colors.warn)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Done", color = Panko.colors.text) } },
        containerColor = Panko.colors.surface,
    )
}

/**
 * The phone as a Bluetooth remote: pair it from a TV, Chromecast or computer like any Bluetooth remote, then any
 * gesture or knock set to a "Remote:" action presses that key there.
 */
@Composable
private fun RemoteCard(s: AppSettings, remote: panko.app.ring.RemoteStatus, actions: GestureActions) {
    val c = Panko.colors
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle("Bluetooth remote", Modifier.padding(top = Space.s))
        SwitchRow("Use Panko as a remote", s.remoteOn, when (remote.state) {
            panko.app.ring.RemoteStatus.State.OFF -> "Control a TV, Chromecast or computer with ring gestures, like a Bluetooth remote"
            panko.app.ring.RemoteStatus.State.UNSUPPORTED -> "This phone doesn't let apps act as a Bluetooth remote"
            panko.app.ring.RemoteStatus.State.STARTING -> "Starting…"
            panko.app.ring.RemoteStatus.State.READY -> if (remote.host != null) "Not connected. Last used with ${remote.host}" else "Ready to pair"
            panko.app.ring.RemoteStatus.State.CONNECTED -> "Connected to ${remote.host}"
        }, onChange = actions.setRemote)
        if (s.remoteOn && remote.state != panko.app.ring.RemoteStatus.State.UNSUPPORTED) {
            if (remote.state != panko.app.ring.RemoteStatus.State.CONNECTED) Text(
                "To pair: tap \"Make visible\", then on the TV open Settings › Remotes & Accessories › Pair remote or accessory " +
                    "(on a computer: Bluetooth › Add device) and pick this phone. After that it reconnects by itself.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(vertical = Space.xs))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(vertical = Space.s)) {
                SecondaryButton("Make visible", Modifier.weight(1f), icon = R.drawable.ic_search, onClick = actions.makeVisible)
                SecondaryButton("Connect", Modifier.weight(1f), icon = R.drawable.ic_sync, onClick = actions.chooseRemoteHost)
            }
            SwitchRow("Switch to the TV remote preset", s.autoTvPreset,
                "While connected: tilt and knock for the arrows, knock at rest for OK, double knock for Back. Your gestures (as they were before) come back when the TV disconnects",
                onChange = actions.setAutoTv)
            if (s.hasSavedActions) SettingRow("Put my gestures back", null, "Undo the TV-remote preset now", onClick = actions.restoreGestures)
        }
    }
}
