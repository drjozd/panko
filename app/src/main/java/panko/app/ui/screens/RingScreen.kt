package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.AppSettings
import panko.app.data.BatteryOutlook
import panko.core.HeartRateProfile
import panko.app.ring.LiveRing
import panko.app.ring.RingTransport
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.PageHeader
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko

/** What can be edited; each opens the matching dialog in the caller. */
enum class Field { THEME, NAME, AGE, SEX, HEIGHT, WEIGHT, STEP_GOAL, SLEEP_NEED, NIGHT_START, NIGHT_END }

data class RingActions(
    /** Save the packet and event logs somewhere you pick, then clear them here. */
    val saveLogs: () -> Unit = {},
    val clearLogs: () -> Unit = {},
    val chooseRing: () -> Unit = {},
    val connect: () -> Unit = {},
    val disconnect: () -> Unit = {},
    val forget: () -> Unit = {},
    /** Give the chosen ring a name of your own. */
    val nameRing: () -> Unit = {},
    /** Say which colour the chosen ring is, so its picture matches. */
    val colourRing: () -> Unit = {},
    val sync: () -> Unit = {},
    /** Warmer / colder from the ring's signal, to find a lost ring. */
    val findRing: () -> Unit = {},
    val openGestures: () -> Unit = {},
    val edit: (Field) -> Unit = {},
    val setOvernightMotion: (Boolean) -> Unit = {},
    val allowBackground: () -> Unit = {},
    val setDemo: (Boolean) -> Unit = {},
    val export: () -> Unit = {},
    val restore: () -> Unit = {},
    val deleteAll: () -> Unit = {},
    val openDeveloper: () -> Unit = {},
    /** Pick a firmware file (.bin) and send it to the ring. */
    val updateFirmware: () -> Unit = {},
    /** Send the newer firmware this app carries ([RingScreen]'s ringUpdate) to the ring. */
    val installRingUpdate: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openRing: () -> Unit = {},
    /** Android's own page for Panko's status notification (hide it, or turn it off). */
    val statusNotification: () -> Unit = {},
    val setProfile: (HeartRateProfile) -> Unit = {},
    val setBatteryGuard: (Boolean) -> Unit = {},
    val setNudges: (Boolean) -> Unit = {},
    val setAdaptiveGoal: (Boolean) -> Unit = {},
    val setRestMode: (Boolean) -> Unit = {},
    val setMorningBrief: (Boolean) -> Unit = {},
    /** The automatic update check: on/off, "Check now", and the release page of a newer version. */
    val setUpdateCheck: (Boolean) -> Unit = {},
    val setAnimations: (Boolean) -> Unit = {},
    val checkUpdateNow: () -> Unit = {},
    val openUpdate: () -> Unit = {},
    /** Opens the smart alarm sheet. */
    val openSmartAlarm: () -> Unit = {},
    val openCaffeine: () -> Unit = {},
    /** Opens the sleep automations sheet. */
    val openAutomations: () -> Unit = {},
    val setScreenTime: (Boolean) -> Unit = {},
    val setScreenNudge: (Boolean) -> Unit = {},
    val setWindDownNudge: (Boolean) -> Unit = {},
    val setHealthConnect: (Boolean) -> Unit = {},
    /** Plays the intro and runs the setup wizard again. */
    val replayWelcome: () -> Unit = {},
    val back: () -> Unit = {},
)

/** The ring itself, opened from Today's status pill: connection, battery and readings, and what the ring does. */
@Composable
fun RingScreen(s: AppSettings, live: LiveRing, nowUtc: Long, backgroundAllowed: Boolean, actions: RingActions,
               listState: LazyListState = rememberLazyListState(), battery: BatteryOutlook? = null,
               ringUpdate: String? = null) {
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        item { PageHeader("Ring", actions.back) }
        item { RingHero(live, s.hasRing, s.ringColour) }
        // newer firmware in the app than on the ring: always one tap away, also after "Install later" or a failed update
        if (ringUpdate != null && live.connected && s.hasRing && !s.demoRing) item {
            PankoCard(padding = PaddingValues(Space.xl)) {
                CardTitle("Ring update ready")
                Spacer(Modifier.height(Space.xs))
                Text("Firmware $ringUpdate is in this app and your ring runs an older version. If an update stopped part-way, " +
                    "nothing was installed and it is safe to try again.", style = Panko.type.body, color = Panko.colors.textMuted)
                Spacer(Modifier.height(Space.m))
                PrimaryButton("Update ring to $ringUpdate", Modifier.fillMaxWidth(), onClick = actions.installRingUpdate)
            }
        }
        item { DeviceCard(s, live, nowUtc, actions) }
        if (s.hasRing && !s.demoRing && live.quickDrops >= panko.core.LinkDrops.MANY) item { DropsOftenCard(live.quickDrops) }
        if (s.hasRing) item {
            ReadingsCard(s.user.heartRateProfile, battery ?: BatteryOutlook(live.battery, live.charging, null, null), s.user.batteryGuard,
                actions.setProfile, actions.setBatteryGuard)
        }
        if (s.hasRing) item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("What the ring does", Modifier.padding(top = Space.s, bottom = Space.xs))
                SwitchRow("Overnight motion", s.overnightMotion, "Sharper wake-up times; uses more ring battery",
                    onChange = actions.setOvernightMotion)
                Hairline()
                SettingRow("Run in the background", if (backgroundAllowed) "Allowed" else "Not allowed",
                    "Keeps the ring connected overnight", valueColor = if (backgroundAllowed) Panko.colors.good else Panko.colors.warn,
                    onClick = if (backgroundAllowed) null else actions.allowBackground)
                Hairline()
                SettingRow("Status notification", null, "Android needs one while Panko keeps the ring connected. It sits silently at the bottom of the shade; turn it off here and Panko keeps running",
                    onClick = actions.statusNotification)
            }
        }
        item { YoursSection() }
    }
}

/**
 * What's set up once, a card per subject: you, your goals, your night and sleep tools, notifications, how Panko looks,
 * your data, and the tools behind the scenes.
 */
@Composable
fun SettingsScreen(s: AppSettings, stored: String, actions: RingActions, listState: LazyListState = rememberLazyListState(),
                   storage: panko.app.data.StorageUse? = null, version: String? = null) {
    val u = s.user
    LazyColumn(
        Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        item { PageHeader("Settings", actions.back) }
        // the wordmark gets a place where it can be read (and hides a small Easter egg)
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = Space.s), horizontalAlignment = Alignment.CenterHorizontally) {
                Logo(Modifier.height(76.dp), easterEgg = true)
                if (version != null) Text("Version $version", style = Panko.type.label, color = Panko.colors.textMuted,
                    modifier = Modifier.padding(top = Space.xs))
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                SettingRow("Your ring", if (s.demoRing) "Simulated" else s.ringLabel ?: if (s.hasRing) "Chosen" else "Not set up",
                    "Connection, battery, heart-rate readings and what the ring does", icon = R.drawable.ic_trip_origin, onClick = actions.openRing)
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("About you", Modifier.padding(top = Space.s, bottom = Space.xs))
                SettingRow("Name", u.name ?: "Not set", "How Today greets you") { actions.edit(Field.NAME) }
                Hairline()
                SettingRow("Age", u.age?.let { "$it" } ?: "Not set") { actions.edit(Field.AGE) }
                Hairline()
                SettingRow("Sex", if (u.male) "Male" else "Female", "For the ring's calorie maths") { actions.edit(Field.SEX) }
                Hairline()
                SettingRow("Height", u.heightCm?.let { "$it cm" } ?: "Not set") { actions.edit(Field.HEIGHT) }
                Hairline()
                SettingRow("Weight", u.weightKg?.let { "$it kg" } ?: "Not set") { actions.edit(Field.WEIGHT) }
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("Goals", Modifier.padding(top = Space.s, bottom = Space.xs))
                SettingRow("Daily steps", Format.steps(u.stepGoal), if (u.adaptiveGoal) "Used until a week of days is in" else null) { actions.edit(Field.STEP_GOAL) }
                Hairline()
                SwitchRow("Adaptive step goal", u.adaptiveGoal, "A little above your usual days, lower on a morning your body asks for rest",
                    onChange = actions.setAdaptiveGoal)
                Hairline()
                SettingRow("Sleep you need", Format.duration(u.sleepNeedMin), "For sleep debt and your bedtime window") { actions.edit(Field.SLEEP_NEED) }
                Hairline()
                SwitchRow("Rest mode", u.restMode, "No step goal and no move reminders while your body recovers", onChange = actions.setRestMode)
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("Night and sleep", Modifier.padding(top = Space.s, bottom = Space.xs))
                SettingRow("Night starts", Format.clock(u.nightStartMin), "Night readings and overnight motion") { actions.edit(Field.NIGHT_START) }
                Hairline()
                SettingRow("Night ends", Format.clock(u.nightEndMin)) { actions.edit(Field.NIGHT_END) }
                Hairline()
                SettingRow("Smart alarm", smartAlarmLine(s), "Rings at a good moment before your latest wake time", onClick = actions.openSmartAlarm)
                Hairline()
                SettingRow("Caffeine", "Half-life ${u.caffeineHalfLifeH} h", "Drink sizes and how fast you clear it, for the cut-off on Sleep",
                    onClick = actions.openCaffeine)
                Hairline()
                val usage = s.screenTime && panko.app.data.ScreenTimeRecorder.hasAccess(androidx.compose.ui.platform.LocalContext.current)
                SwitchRow("Screen time before bed", s.screenTime, if (s.screenTime && !usage) "Waiting for Usage Access: switch off and on to open Android's screen"
                    else "Counts phone screen minutes in the hour before sleep; needs Usage Access, which Android's next screen asks for",
                    onChange = actions.setScreenTime)
                Hairline()
                SettingRow("Automations", automationsLine(s), "Pause media, Do Not Disturb and more when you fall asleep or wake",
                    onClick = actions.openAutomations)
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("Notifications", Modifier.padding(top = Space.s, bottom = Space.xs))
                SwitchRow("Morning brief", u.morningBrief, "One notification once last night is in: sleep, Ready, heart rate and anything unusual", onChange = actions.setMorningBrief)
                Hairline()
                SwitchRow("Move reminders", u.nudgesOn, "A phone notification after 50 still minutes, ${Format.clock(u.nightEndMin)}–${Format.clock(u.nightStartMin)}",
                    onChange = actions.setNudges)
                Hairline()
                SwitchRow("Bedtime screen nudge", s.screenNudge, "A notification if the phone is still in use 15 minutes into your bedtime window",
                    onChange = actions.setScreenNudge)
                Hairline()
                SwitchRow("Wind-down nudge", s.windDownNudge, "One notification 30–45 minutes before your bedtime window opens; skipped once you're asleep or the ring is off",
                    onChange = actions.setWindDownNudge)
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("Appearance", Modifier.padding(top = Space.s, bottom = Space.xs))
                SettingRow("Theme", when (s.theme) { "LIGHT" -> "Light"; "DARK" -> "Dark"; else -> "Same as phone" }) { actions.edit(Field.THEME) }
                Hairline()
                SwitchRow("Animations", s.animations,
                    "The water in the ring, pages sliding in and the rest. Off shows everything at once, without movement.", onChange = actions.setAnimations)
            }
        }
        item {
            PankoCard {
                CardTitle("Your data")
                Text("Everything stays on this phone, and nothing is uploaded unless you export it.",
                    style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                if (storage != null) StorageRecap(storage, s.demoRing, actions)
                Spacer(Modifier.height(Space.s))
                SwitchRow("Health Connect", s.healthConnect, s.healthConnectStatus?.takeIf { s.healthConnect }
                    ?: "Share heart rate, sleep and its stages, HRV, breathing, oxygen and steps with other apps on this phone. Readings from when the ring was off your finger stay out.",
                    enabled = !s.demoRing, onChange = actions.setHealthConnect)
                Spacer(Modifier.height(Space.l))
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    SecondaryButton("Export", Modifier.weight(1f), icon = R.drawable.ic_download, onClick = actions.export)
                    SecondaryButton("Restore", Modifier.weight(1f), icon = R.drawable.ic_upload, enabled = !s.demoRing, onClick = actions.restore)
                }
                Text(if (s.demoRing) "Export saves the simulated data. Restore works with your own ring's data, so it's off while simulating."
                    else "Export is one zip: a CSV file per table plus the database itself.", style = Panko.type.caption,
                    color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s))
                Spacer(Modifier.height(Space.m))
                SecondaryButton("Delete everything on this phone", Modifier.fillMaxWidth(), icon = R.drawable.ic_delete,
                    tint = Panko.colors.bad, onClick = actions.deleteAll)
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                CardTitle("Updates", Modifier.padding(top = Space.s, bottom = Space.xs))
                if (s.updateLatest != null) {
                    SettingRow("Panko ${s.updateLatest} is out", null, "Opens the download page on GitHub. Installing it keeps your data.",
                        icon = R.drawable.ic_download, onClick = actions.openUpdate)
                    Hairline()
                }
                SwitchRow("Check for updates", s.updateCheck,
                    "Once a day Panko asks GitHub for the newest version. Nothing about you or your ring is sent.", onChange = actions.setUpdateCheck)
                if (s.updateCheck) {
                    Hairline()
                    SettingRow("Check now", null, null, chevron = false, onClick = actions.checkUpdateNow)
                }
            }
        }
        item {
            PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
                SwitchRow("Demo with a simulated ring", s.demoRing, "Try Panko without a ring: a made-up person's week, kept apart from your data", onChange = actions.setDemo)
                Hairline()
                SettingRow("Developer", null, "Packet console, raw commands, event log", icon = R.drawable.ic_terminal, onClick = actions.openDeveloper)
                Hairline()
                SettingRow("Show the welcome again", null, "The intro and the setup steps, as on a new phone", onClick = actions.replayWelcome)
                Hairline()
                val uri = androidx.compose.ui.platform.LocalUriHandler.current
                SettingRow("Support a cause", null, GIVE_LINE, icon = R.drawable.ic_favorite) { runCatching { uri.openUri(GIVE_URL) } }
            }
        }
        item { AboutCard() }
    }
}

@Composable
private fun DeviceCard(s: AppSettings, live: LiveRing, nowUtc: Long, actions: RingActions) {
    val c = Panko.colors
    PankoCard {
        if (!s.hasRing) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Connect your ring", style = Panko.type.title, color = c.text)
                    Text("Close JRing first: the ring talks to one app at a time.", style = Panko.type.caption, color = c.textMuted)
                }
            }
            Spacer(Modifier.height(Space.l))
            PrimaryButton("Find my ring", Modifier.fillMaxWidth(), icon = R.drawable.ic_search, onClick = actions.chooseRing)
            return@PankoCard
        }
        val connecting = live.link == RingTransport.State.CONNECTING || live.link == RingTransport.State.DISCOVERING
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatusDot(live.connected)
            Spacer(Modifier.width(Space.m))
            Column(Modifier.weight(1f)) {
                Text(if (s.demoRing) "Simulated ring" else s.ringLabel ?: s.ringAddress ?: "Ring", style = Panko.type.title, color = c.text)
                val status = when {
                    live.serviceError != null -> "Not running: ${live.serviceError}"
                    live.syncing -> "Connected · syncing"
                    live.connected -> "Connected" + (if (live.lastHistoryUtc > 0) " · synced ${Format.ago(live.lastHistoryUtc, nowUtc)}" else "")
                    connecting -> "Connecting…"
                    else -> "Not connected" + (if (live.lastHistoryUtc > 0) " · last synced ${Format.ago(live.lastHistoryUtc, nowUtc)}" else "")
                }
                Text(status, style = Panko.type.label, color = if (live.connected) c.good else c.textMuted)
            }
        }
        Spacer(Modifier.height(Space.l))
        when {
            live.connected -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                // no Buzz: this ring has no vibration motor
                SecondaryButton("Sync now", Modifier.weight(1f), icon = R.drawable.ic_sync, onClick = actions.sync)
                SecondaryButton("Find ring", Modifier.weight(1f), icon = R.drawable.ic_search, onClick = actions.findRing)
            }
            // waiting for a ring that's out of range can take a while: always leave a way out
            connecting -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                SecondaryButton("Stop trying", Modifier.weight(1f), onClick = actions.disconnect)
                SecondaryButton("Choose ring", Modifier.weight(1f), onClick = actions.chooseRing)
            }
            else -> Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                PrimaryButton("Connect", Modifier.weight(1f), icon = R.drawable.ic_bluetooth, onClick = actions.connect)
                SecondaryButton("Choose ring", Modifier.weight(1f), onClick = actions.chooseRing)
            }
        }
        if (!live.connected) {
            Spacer(Modifier.height(Space.s))
            SecondaryButton("Find my ring", Modifier.fillMaxWidth(), icon = R.drawable.ic_search, onClick = actions.findRing)
        }
        Spacer(Modifier.height(Space.m))
        Hairline()
        // V120 and later report their own number; older patched builds all said V114
        InfoLine("Firmware", live.firmware?.let { "V" + it.substringAfterLast('V') } ?: "–")
        if (live.streaming && live.sensorHz > 0) InfoLine("Motion stream", "%.0f a second, measured".format(live.sensorHz))
        InfoLine("Address", live.mac ?: s.ringAddress ?: "–")
        if (s.ringAddress != null && !s.demoRing) SettingRow("Ring name", s.ringNickname ?: "Not set",
            "What Panko calls this ring, so you can tell your rings apart. Kept on this phone.", onClick = actions.nameRing)
        if (s.ringAddress != null && !s.demoRing) SettingRow("Ring colour", s.ringColour.label.replaceFirstChar { it.uppercase() },
            "Which ring the picture at the top shows. A ring on Panko's firmware doesn't say its colour, so you pick it.", onClick = actions.colourRing)
        if (s.hasRing && !s.demoRing) SettingRow("Update firmware", null, "Send a firmware file (.bin) from this phone to the ring",
            onClick = actions.updateFirmware)
        // the firmware's feature list is the vendor's generic app menu, not what this ring can do; only Developer shows it
        // actions, not places: no chevron
        if (live.connected) SettingRow("Disconnect", null, "Until you connect again; JRing can use the ring meanwhile", chevron = false, onClick = actions.disconnect)
        else if (!connecting && !s.demoRing) SettingRow("Forget this ring", null, "Panko stops connecting to it. Your data stays.", chevron = false, onClick = actions.forget)
    }
}

/** Shown only for a ring that keeps losing its link and getting it straight back ([panko.core.LinkDrops]). */
@Composable
private fun DropsOftenCard(times: Int) {
    val c = Panko.colors
    PankoCard(padding = PaddingValues(Space.xl)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PankoIcon(R.drawable.ic_info, null, tint = c.warn, size = 20.dp)
            Spacer(Modifier.width(Space.m))
            CardTitle("This ring loses its connection often")
        }
        Spacer(Modifier.height(Space.s))
        Text("In the last 6 hours Panko lost this ring and got it straight back $times times. Your readings are safe: the ring " +
            "keeps recording and Panko collects them when it reconnects.", style = Panko.type.body, color = c.textMuted)
        Spacer(Modifier.height(Space.s))
        Text("If it keeps happening with the ring charged and your phone close by, it might be a fault in this particular ring. " +
            "Most rings hold their connection for hours at a time.", style = Panko.type.body, color = c.textMuted)
    }
}

@Composable
private fun InfoLine(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(k, style = Panko.type.label, color = Panko.colors.textMuted, modifier = Modifier.width(112.dp))
        Text(v, style = Panko.type.label, color = Panko.colors.text, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

/** Connected (green) or not (grey); the battery and the ring itself are in the hero above. */
@Composable
private fun StatusDot(connected: Boolean) {
    val c = Panko.colors
    Box(Modifier.size(12.dp).clip(CircleShape).background(if (connected) c.good else c.textFaint))
}

/**
 * The ring itself on a soft glow centred behind it, with its battery next to it. Pink normally; green on the charger,
 * breathing with ripples spreading from the band while it charges, still once it's charged.
 */
@Composable
private fun RingHero(live: LiveRing, hasRing: Boolean, colour: panko.core.RingCatalog.Colour) {
    val c = Panko.colors
    val charging = hasRing && live.connected && live.charging
    val onCharger = hasRing && live.connected && live.onCharger
    val tint = if (onCharger) c.good else c.primary
    Row(Modifier.fillMaxWidth().height(220.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1.15f).fillMaxHeight(), contentAlignment = Alignment.Center) {
            if (charging && panko.app.ui.components.animationsOn()) ChargePulse(tint) else RingGlow(tint, 1f)
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(ringPicture(colour)), "Your ring, ${colour.label}", Modifier.size(200.dp))
        }
        Column(Modifier.weight(1f).padding(start = Space.m)) {
            if (hasRing && live.battery != null) {
                Text("${live.battery}%", style = Panko.type.display, color = c.text)
                Text(when { live.charging -> "Charging"; live.docked -> "Charged, in the case"; else -> "Battery" }, style = Panko.type.label, color = c.textMuted)
            } else {
                Text(if (hasRing) "Waiting for the ring" else "No ring yet", style = Panko.type.title, color = c.text)
                Text(if (hasRing) "Battery shows up once it connects" else "Find yours below", style = Panko.type.label, color = c.textMuted)
            }
        }
    }
}

/** The glow, drawn from the photo's own centre (1 = resting strength). */
@Composable
private fun RingGlow(tint: androidx.compose.ui.graphics.Color, strength: Float) {
    val dark = Panko.colors.isDark
    androidx.compose.foundation.Canvas(Modifier.size(190.dp)) { glow(tint, dark, strength) }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.glow(tint: androidx.compose.ui.graphics.Color, dark: Boolean, strength: Float) {
    val r = size.minDimension * 0.58f   // stays inside the hero row
    // faint in the middle (it shows through the ring's opening), strongest just around the band
    drawCircle(androidx.compose.ui.graphics.Brush.radialGradient(
        0f to tint.copy(alpha = (if (dark) 0.06f else 0.03f) * strength),
        0.62f to tint.copy(alpha = ((if (dark) 0.26f else 0.16f) * strength).coerceAtMost(1f)),
        1f to tint.copy(alpha = 0f), center = center, radius = r), r, center)
}

/**
 * Charging: the glow breathes and two rings ripple out from the band, one every [PULSE_MS] / 2. The phase is read
 * only while drawing, so a frame redraws this canvas and recomposes nothing.
 */
@Composable
private fun ChargePulse(tint: androidx.compose.ui.graphics.Color) {
    val dark = Panko.colors.isDark
    val t = rememberInfiniteTransition(label = "charging")
    val phase = t.animateFloat(0f, 1f, infiniteRepeatable(tween(PULSE_MS, easing = LinearEasing)), label = "phase")
    androidx.compose.foundation.Canvas(Modifier.size(190.dp)) {
        val ph = phase.value
        val breath = 0.5f - 0.5f * kotlin.math.cos(2 * Math.PI.toFloat() * ph)
        glow(tint, dark, 0.8f + 0.6f * breath)
        val from = size.minDimension * 0.40f  // about the band
        val to = size.minDimension * 0.57f    // the glow's edge
        for (k in 0..1) {
            val p = (ph + k * 0.5f) % 1f
            val eased = 1f - (1f - p) * (1f - p)  // fast out, slowing as it fades
            drawCircle(tint.copy(alpha = 0.45f * (1f - p)), from + (to - from) * eased, center,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 3.dp.toPx() * (1f - 0.6f * p)))
        }
    }
}

private const val PULSE_MS = 2_400

/** How much room Panko takes, what it is, and a way to move the debug logs off the phone. */
@Composable
private fun StorageRecap(u: panko.app.data.StorageUse, demo: Boolean, actions: RingActions) {
    val c = Panko.colors
    val logs = u.packetBytes + u.logBytes
    Spacer(Modifier.height(Space.l))
    Text("${Format.bytes(u.fileBytes)} on this phone", style = Panko.type.title, color = c.text)
    Spacer(Modifier.height(Space.s))
    StorageBar(listOf(u.healthBytes to c.heart, u.packetBytes to c.textMuted, u.logBytes to c.textFaint), u.fileBytes)
    Spacer(Modifier.height(Space.s))
    StorageLine(c.heart, "Health data", Format.bytes(u.healthBytes), "Steps, sleep, heart rate and tags. Kept forever")
    StorageLine(c.textMuted, "Packet log", Format.bytes(u.packetBytes), "Every message to and from the ring, for debugging. Last 30 days")
    StorageLine(c.textFaint, "Event log", Format.bytes(u.logBytes), "What Panko did and when. Last 30 days")
    if (logs >= 100_000 && !demo) {
        Spacer(Modifier.height(Space.m))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            SecondaryButton("Save and clear", Modifier.weight(1f), icon = R.drawable.ic_download, onClick = actions.saveLogs)
            SecondaryButton("Clear logs", Modifier.weight(1f), icon = R.drawable.ic_delete, onClick = actions.clearLogs)
        }
        Text("Save puts the logs in a zip wherever you choose (Google Drive, Downloads, another app) and then frees about " +
            "${Format.bytes(logs)}. Clear lets you pick a date and deletes the logs up to it. Your health data stays either way.", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
    }
}

@Composable
private fun StorageBar(parts: List<Pair<Long, androidx.compose.ui.graphics.Color>>, total: Long) {
    val track = Panko.colors.surfaceRaised
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val r = androidx.compose.ui.geometry.CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        val sum = total.coerceAtLeast(1).toFloat()
        var x = 0f
        for ((b, col) in parts) {
            // tiny parts still get a sliver so every colour in the legend shows up
            val w = if (b <= 0) 0f else maxOf(size.width * b / sum, 4.dp.toPx())
            drawRoundRect(col, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Size(minOf(w, size.width - x), size.height), r)
            x += w
        }
    }
}

@Composable
private fun StorageLine(color: androidx.compose.ui.graphics.Color, title: String, size: String, note: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 5.dp).size(10.dp).clip(androidx.compose.foundation.shape.CircleShape).background(color))
        Column(Modifier.weight(1f).padding(start = Space.s)) {
            Text(title, style = Panko.type.bodyStrong, color = Panko.colors.text)
            Text(note, style = Panko.type.caption, color = Panko.colors.textMuted)
        }
        Text(size, style = Panko.type.bodyStrong, color = Panko.colors.text)
    }
}

/** Who makes Panko, and who doesn't. Same words as the README and the website's index page. */
@Composable
private fun AboutCard() {
    PankoCard {
        CardTitle("About Panko")
        Text(ABOUT_PANKO, style = Panko.type.body, color = Panko.colors.text, modifier = Modifier.padding(top = Space.xs))
        Text(NOT_ENDORSED, style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s))
        Text("Not a medical device: readings and scores are estimates. Questions or a ring that won't work: hello@usucap.io",
            style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.s))
    }
}

const val ABOUT_PANKO = "Panko is a free passion project by UsuCap.io. No ads, no purchases, no account, and not a cent made from it. " +
    "Open source under the Apache License 2.0. Your ring, your data: everything stays on this phone."
const val NOT_ENDORSED = "Panko is not made, endorsed or supported by Anko, Kmart Australia, Wesfarmers, the ring's maker or the JRing " +
    "app. Anko and Kmart are trademarks of their owners and are named only to say which ring Panko works with."
/**
 * The picture of a ring in [colour]: a render of Panko's own 3D model of the ring (design/ring-3d), one per colour
 * Kmart sells. The model is drawn from the Large black ring; the three differ only in the metal.
 */
fun ringPicture(colour: panko.core.RingCatalog.Colour): Int = when (colour) {
    panko.core.RingCatalog.Colour.BLACK -> R.drawable.ring_black
    panko.core.RingCatalog.Colour.SILVER -> R.drawable.ring_silver
    panko.core.RingCatalog.Colour.ROSE_GOLD -> R.drawable.ring_rose_gold
}
