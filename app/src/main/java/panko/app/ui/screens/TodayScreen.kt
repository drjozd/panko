package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import panko.app.ui.components.RoundIconButton
import panko.app.ui.components.HourBars
import panko.app.ui.components.floatingNavClearance
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import panko.app.ui.components.CalmBackdrop
import panko.app.ui.components.DayPhase
import panko.app.R
import panko.app.data.ActivityCard
import panko.app.data.HeartCard
import panko.app.data.ReadyCard
import panko.app.data.SleepCard
import panko.app.data.Tag
import panko.app.data.TodayState
import panko.app.ring.LiveRing
import panko.app.ring.RingTransport
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.Hypnogram
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.Pill
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.ProgressBar
import panko.app.ui.components.ScoreRing
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.Sparkline
import panko.app.ui.theme.Panko
import java.time.ZoneId

/** What Today can ask the rest of the app to do. */
data class TodayActions(
    val openSleep: () -> Unit = {},
    val openHeart: () -> Unit = {},
    val openActivity: () -> Unit = {},
    val openRing: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openGestures: () -> Unit = {},
    /** Opens the ring picker straight away (first run). */
    val findRing: () -> Unit = {},
    val openReady: () -> Unit = {},
    val explainHistory: () -> Unit = {},
    val sync: () -> Unit = {},
    val addTag: (String) -> Unit = {},
    val removeTag: (Long) -> Unit = {},
    val customTag: () -> Unit = {},
    val trySimulated: () -> Unit = {},
    val setUpProfile: () -> Unit = {},
    /** Asks for your name, so Today can greet you by it. */
    val setName: () -> Unit = {},
    val setRestMode: (Boolean) -> Unit = {},
)

/**
 * Today fits one screen: the greeting, the three scores with one sentence about them, then a tile each for heart,
 * steps and last night. Each tile opens its tab; the tiles share whatever height is left, so nothing needs a scroll
 * on a normal phone (a small one still scrolls rather than squash). Tags live behind the + beside the navigation.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(state: TodayState?, live: LiveRing, nowUtc: Long, zone: ZoneId, actions: TodayActions, hasRing: Boolean = true,
                profileComplete: Boolean = true, userName: String? = null) {
    PullToRefreshBox(isRefreshing = live.syncing, onRefresh = actions.sync, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val clearance = floatingNavClearance()
            val statusBar = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            // greeting 160, scores ~212, a banner or prompt ~56 when shown, the gaps; the two tile rows share the rest.
            // Below 168 dp a tile's chart gets squashed, so a short phone scrolls instead.
            val notice = if (hasRing && (live.historyMissing || !profileComplete)) 56.dp + Space.m else 0.dp
            val tileH = ((maxHeight - statusBar - 160.dp - 212.dp - notice - Space.m * 4 - clearance) / 2).coerceIn(168.dp, 230.dp)
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = Space.gutter, end = Space.gutter, bottom = clearance),
                verticalArrangement = Arrangement.spacedBy(Space.m),
            ) {
                val now = java.time.Instant.ofEpochSecond(nowUtc).atZone(zone)
                Greeting(now.hour, userName, Format.longDate(state?.date ?: now.toLocalDate()), actions.setName) {
                    RingStatus(live, actions.openRing)
                    Spacer(Modifier.width(Space.s))
                    RoundIconButton(R.drawable.ic_settings, "Settings", onClick = actions.openSettings)
                }
                if (!hasRing) { WelcomeCard(actions); ScoresPreview(); return@Column }
                if (live.historyMissing) HistoryBanner(actions.explainHistory)
                else if (!profileComplete) ProfilePrompt(actions.setUpProfile)
                if (state == null) { PankoCard { Text("Reading your data…", style = Panko.type.body, color = Panko.colors.textMuted) }; return@Column }
                LeadCard(state, actions)
                state.rest?.let { RestModeCard(it, actions.setRestMode) }
                Row(Modifier.fillMaxWidth().height(tileH), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    HeartTile(state.heart, live, nowUtc, actions.openHeart, Modifier.weight(1f).fillMaxHeight())
                    StepsTile(state.activity, actions.openActivity, Modifier.weight(1f).fillMaxHeight())
                }
                SleepTile(state, live, zone, actions.openSleep, Modifier.fillMaxWidth().height(tileH))
            }
        }
    }
}

/**
 * The top of Today: a quiet drawn landscape that follows the time of day, with a greeting (by name, once you've
 * given one) and the date. It bleeds past the page margins so the scene runs edge to edge.
 */
@Composable
private fun Greeting(hour: Int, name: String?, date: String, setName: () -> Unit, trailing: @Composable () -> Unit) {
    val c = Panko.colors
    val phase = DayPhase.of(hour)
    // "good night" is a goodbye: late evening stays "good evening", and after midnight it's a gentler nudge
    val hello = when {
        phase == DayPhase.MORNING -> "Good morning"
        phase == DayPhase.DAY -> "Good afternoon"
        hour >= 17 -> "Good evening"
        else -> "Still up"
    }
    val statusBar = androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    Box(Modifier.bleed(Space.gutter).height(160.dp + statusBar)) {
        CalmBackdrop(phase, Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.m + statusBar)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Logo(Modifier.height(40.dp))
                Spacer(Modifier.weight(1f))
                trailing()   // status pill and settings sit at the right edge
            }
            Text(date, style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(top = Space.m))
            val noName = name.isNullOrBlank()
            Text(if (noName) hello else "$hello, $name", style = Panko.type.headline.copy(fontSize = 28.sp, lineHeight = 34.sp), color = c.text,
                maxLines = 2, modifier = Modifier.padding(top = 2.dp).then(if (noName) Modifier.clickable(onClick = setName) else Modifier))
            if (noName) Text("Tap to add your name", style = Panko.type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = c.text,
                modifier = Modifier.padding(top = 2.dp).clickable(onClick = setName))
        }
    }
}

/** The Panko wordmark: the sprayed pink P as drawn, the rest in the theme's ink so it reads on light and dark. */
@Composable
fun Logo(modifier: Modifier = Modifier, easterEgg: Boolean = false) {
    // Easter egg (Settings only): tap the wordmark five times and the sprayed P runs off, leaving plain "anko" for a moment.
    // Panko's own lettering (Outfit), never anyone else's logo.
    var taps by androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var washed by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val wash by androidx.compose.animation.core.animateFloatAsState(if (washed) 1f else 0f,
        androidx.compose.animation.core.tween(if (washed) 900 else 500), label = "wash")
    androidx.compose.runtime.LaunchedEffect(washed) { if (washed) { kotlinx.coroutines.delay(2600); washed = false; taps = 0 } }
    val tap = if (easterEgg) Modifier.clickable(interactionSource = null, indication = null) { if (++taps >= 5) washed = true } else Modifier
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(modifier.aspectRatio(767f / 328f).then(tap).semantics { contentDescription = "Panko" }) {
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.logo_ink), null, Modifier.matchParentSize(),
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Panko.colors.text))
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(R.drawable.logo_pink), null,
                Modifier.matchParentSize().graphicsLayer { alpha = 1f - wash; translationY = wash * size.height * 0.6f })
        }
        if (easterEgg && wash > 0f) Text("Just a ring underneath. Not that anko.", style = Panko.type.caption,
            color = Panko.colors.textMuted.copy(alpha = wash), modifier = Modifier.padding(top = Space.xs))
    }
}

/** Lets a full-width item ignore the list's side padding. */
private fun Modifier.bleed(by: Dp): Modifier = layout { measurable, constraints ->
    val extra = by.roundToPx() * 2
    val width = constraints.maxWidth + extra
    val p = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, p.height) { p.place(-extra / 2, 0) }
}

/** How long "Not worn" stays in the ring pill after the ring last found no finger. */
private const val NOT_WORN_SHOW_S = 15 * 60L

/** Connection + battery in one pill. Tap opens the Ring tab. */
@Composable
fun RingStatus(live: LiveRing, onClick: () -> Unit) {
    val c = Panko.colors
    val connecting = live.link == RingTransport.State.CONNECTING || live.link == RingTransport.State.DISCOVERING
    val text = when {
        live.syncing -> "Syncing"
        live.connected && live.docked -> "Charged"
        // the ring ended a reading for want of a finger lately (firmware 1.215+); a pulse since clears it
        live.connected && !live.onCharger && live.notWornAtUtc > 0 && System.currentTimeMillis() / 1000 - live.notWornAtUtc < NOT_WORN_SHOW_S ->
            "Not worn" + (live.battery?.let { " · $it%" } ?: "")
        live.connected -> live.battery?.let { "$it%" } ?: "Connected"
        connecting -> "Connecting"
        else -> "Not connected"
    }
    // a battery glyph, so "76%" next to three scores can't be read as a fourth score
    val icon = when {
        live.connected && live.onCharger -> R.drawable.ic_bolt_fill
        live.connected && live.battery != null -> when { live.battery >= 80 -> R.drawable.ic_battery_full; live.battery >= 45 -> R.drawable.ic_battery_5_bar
            live.battery >= 20 -> R.drawable.ic_battery_3_bar; else -> R.drawable.ic_battery_1_bar }
        else -> null
    }
    Pill(text, color = if (live.connected) c.text else c.textMuted, dot = icon == null, dotColor = if (live.connected) c.good else c.textFaint,
        icon = icon, onClick = onClick)
}

/** Before the first ring: where the three scores will appear, so the empty screen says what it's for. */
@Composable
private fun ScoresPreview() {
    val c = Panko.colors
    PankoCard(padding = PaddingValues(horizontal = Space.m, vertical = Space.xl)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            ScoreColumn("Ready", null, "how recovered", c.ready, R.drawable.ic_self_improvement, chevron = false) {}
            ScoreColumn("Sleep", null, "last night", c.sleep, R.drawable.ic_bedtime, chevron = false) {}
            ScoreColumn("Activity", null, "today so far", c.accent, R.drawable.ic_directions_walk, chevron = false) {}
        }
        Spacer(Modifier.height(Space.l))
        Text("Your three scores appear here after the first night with the ring on.", style = Panko.type.body, color = c.textMuted,
            modifier = Modifier.padding(horizontal = Space.s))
    }
}

@Composable
private fun WelcomeCard(actions: TodayActions) {
    val c = Panko.colors
    PankoCard {
        Text("Welcome to Panko", style = Panko.type.title, color = c.text)
        Text("Connect your ring and Panko starts collecting steps, heart rate and sleep. Everything stays on this phone.",
            style = Panko.type.body, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        Spacer(Modifier.height(Space.l))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            PrimaryButton("Find my ring", Modifier.weight(1f), icon = R.drawable.ic_search, onClick = actions.findRing)
            SecondaryButton("Try a demo", Modifier.weight(1f), onClick = actions.trySimulated)
        }
    }
}

/** The one place the missing-history problem is explained; everything else just shows "–". */
@Composable
private fun HistoryBanner(onExplain: () -> Unit) {
    val c = Panko.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.warn.copy(alpha = if (c.isDark) 0.12f else 0.10f))
            .clickable(role = Role.Button, onClickLabel = "What can I do?", onClick = onExplain).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PankoIcon(R.drawable.ic_info, null, tint = c.warn, size = 20.dp)
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text("Sleep tracking paused", style = Panko.type.bodyStrong, color = c.text)
            Text("The ring stopped sending step history", style = Panko.type.label, color = c.textMuted)
        }
        PankoIcon(R.drawable.ic_chevron_right, null, tint = c.textMuted, size = 20.dp)
    }
}

/** Scores first, then the single most useful sentence. */
@Composable
private fun LeadCard(state: TodayState, actions: TodayActions) {
    val c = Panko.colors
    PankoCard(padding = PaddingValues(horizontal = Space.m, vertical = Space.l)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            val ready = state.ready
            val readyValue = when (ready) { is ReadyCard.Ready -> ready.score.value; is ReadyCard.Calibrating -> ready.score?.value; else -> null }
            val readyNote = when (ready) {
                is ReadyCard.Ready -> ready.score.verdict
                is ReadyCard.Calibrating -> "Learning you"
                is ReadyCard.Unavailable -> NO_NIGHT
            }
            ScoreColumn("Ready", readyValue, readyNote, c.ready, R.drawable.ic_self_improvement, onClick = actions.openReady)
            val sleep = state.sleep as? SleepCard.Night
            ScoreColumn("Sleep", sleep?.score?.value, sleep?.score?.verdict ?: NO_NIGHT, c.sleep, R.drawable.ic_bedtime, onClick = actions.openSleep)
            ScoreColumn("Activity", state.activity.score.value.takeUnless { state.activity.resting },
                if (state.activity.resting) "Rest mode" else state.activity.score.verdict, c.accent, R.drawable.ic_directions_walk, onClick = actions.openActivity)
        }
        state.insight?.let { text ->
            Spacer(Modifier.height(Space.s))
            Hairline(Modifier.padding(horizontal = Space.s))
            Text(text, style = Panko.type.label, color = c.text, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = Space.s, end = Space.s, top = Space.s))
        }
    }
}

/** One label for every score that has no night behind it. */
private const val NO_NIGHT = "No night yet"

@Composable
private fun ScoreColumn(title: String, value: Int?, note: String, color: Color, icon: Int, chevron: Boolean = true, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(20.dp))
            .clickable(role = Role.Button, onClickLabel = "Open $title", onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "$title ${value ?: "not available"}, $note" }
            .padding(Space.s),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ScoreRing(value, color, size = 72.dp, stroke = 7.dp) {
            // no score: the metric's icon, faint, rather than a dash that reads like a minus sign
            if (value != null) Text(value.toString(), style = Panko.type.number, color = Panko.colors.text)
            else PankoIcon(icon, null, tint = Panko.colors.textFaint, size = 28.dp)
        }
        Spacer(Modifier.height(Space.xs))
        // a chevron says each score opens its explanation (Ready has no tab of its own)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = Panko.type.bodyStrong, color = Panko.colors.text)
            if (chevron) PankoIcon(R.drawable.ic_chevron_right, null, tint = Panko.colors.textFaint, size = 16.dp)
        }
        Text(note, style = Panko.type.caption, color = Panko.colors.textMuted, textAlign = TextAlign.Center)
    }
}

/** A tinted bento tile: a small icon and title, then whatever the metric needs. The whole tile opens its tab. */
@Composable
private fun Tile(tint: Color, icon: Int, iconTint: Color, title: String, onClick: () -> Unit, modifier: Modifier,
                 content: @Composable ColumnScope.() -> Unit) {
    val c = Panko.colors
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).background(tint)
            .clickable(role = Role.Button, onClickLabel = "Open $title", onClick = onClick).padding(Space.l),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(32.dp).clip(CircleShape).background(c.surface.copy(alpha = if (c.isDark) 0.10f else 0.75f)), contentAlignment = Alignment.Center) {
                PankoIcon(icon, null, tint = iconTint, size = 18.dp)
            }
            Spacer(Modifier.width(Space.s))
            Text(title, style = Panko.type.label, color = c.textMuted, modifier = Modifier.weight(1f))
            PankoIcon(R.drawable.ic_chevron_right, null, tint = c.textFaint, size = 18.dp)
        }
        content()
    }
}

/** The metric's colour as a soft wash over the card surface. */
@Composable
private fun wash(color: Color): Color = color.copy(alpha = if (Panko.colors.isDark) 0.18f else 0.12f).compositeOver(Panko.colors.surface)

@Composable
private fun HeartTile(h: HeartCard, live: LiveRing, nowUtc: Long, onClick: () -> Unit, modifier: Modifier) {
    val c = Panko.colors
    val spot = live.spot?.takeIf { it.running && it.kind == panko.core.SessionScheduler.Spot.HEART_RATE }
    Tile(wash(c.heart), R.drawable.ic_favorite_fill, c.heart, "Heart", onClick, modifier) {
        Spacer(Modifier.height(Space.s))
        Row(verticalAlignment = Alignment.Bottom) {
            Text((spot?.value ?: h.latestBpm)?.toString() ?: "–", style = Panko.type.number, color = c.text)
            Text(" bpm", style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(bottom = 4.dp))
        }
        Text(when {
            spot != null -> spot.message
            h.latestUtc != null -> Format.ago(h.latestUtc, nowUtc) + (h.restingHr?.let { " · resting $it" } ?: "")
            else -> "No reading yet today"
        }, style = Panko.type.caption, color = c.textMuted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        if (h.today.size >= 3) Sparkline(h.today, c.heart, Modifier.fillMaxWidth(), height = 40.dp)
    }
}

@Composable
private fun StepsTile(a: ActivityCard, onClick: () -> Unit, modifier: Modifier) {
    val c = Panko.colors
    Tile(wash(c.accent), R.drawable.ic_directions_walk, c.accent, "Steps", onClick, modifier) {
        Spacer(Modifier.height(Space.s))
        Text(Format.steps(a.steps), style = Panko.type.number, color = c.text)
        Text(if (a.resting) "Rest mode · ${Format.km(a.km)}" else "of ${Format.steps(a.goal)} · ${Format.km(a.km)}", style = Panko.type.caption, color = c.textMuted, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        val hours = a.hourly
        if (hours != null && hours.any { it > 0 }) HourBars(hours, c.accent, height = 48.dp)
        else if (!a.resting) ProgressBar(a.steps.toFloat() / a.goal.coerceAtLeast(1), c.accent, height = 8.dp, track = c.surface.copy(alpha = 0.7f))
    }
}

@Composable
private fun SleepTile(state: TodayState, live: LiveRing, zone: ZoneId, onClick: () -> Unit, modifier: Modifier) {
    val c = Panko.colors
    val s = state.sleep
    Tile(wash(c.sleep), R.drawable.ic_bedtime_fill, c.sleep, "Last night", onClick, modifier) {
        Spacer(Modifier.height(Space.s))
        when (s) {
            is SleepCard.Night -> {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(Format.duration(s.asleepMin), style = Panko.type.number, color = c.text)
                    Text("  " + Format.approxRange(s.onsetUtc, s.wakeUtc, zone), style = Panko.type.caption, color = c.textMuted,
                        modifier = Modifier.padding(bottom = 4.dp), maxLines = 1)
                }
                Spacer(Modifier.weight(1f))
                Hypnogram(s.stages, s.onsetUtc, zone, compact = true)
            }
            is SleepCard.None -> {
                Text(if (live.historyMissing) "Paused" else NO_NIGHT, style = Panko.type.numberSmall, color = c.text)
                Text(s.reason, style = Panko.type.caption, color = c.textMuted, maxLines = 2)
                Spacer(Modifier.weight(1f))
            }
        }
        state.bedtime?.let { b ->
            Text("Tonight: bed ${Format.clock(b.startMin)}–${Format.clock(b.endMin)}", style = Panko.type.caption, color = c.textMuted,
                modifier = Modifier.padding(top = Space.xs), maxLines = 1)
        }
    }
}

/** Short and to the point: it sits between the greeting and the scores, so it must not push the tiles away. */
@Composable
private fun ProfilePrompt(onSetUp: () -> Unit) {
    val c = Panko.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surfaceRaised)
            .clickable(role = Role.Button, onClickLabel = "Set up your profile", onClick = onSetUp).padding(horizontal = Space.l, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Tell Panko your age, height and weight", style = Panko.type.label, color = c.text, modifier = Modifier.weight(1f))
        PankoIcon(R.drawable.ic_chevron_right, null, tint = c.textMuted, size = 18.dp)
    }
}

@Composable
fun TagChip(text: String, selected: Boolean, icon: Int? = null, onClick: () -> Unit) {
    val c = Panko.colors
    Pill(text, color = if (selected) c.onPrimary else c.text, background = if (selected) c.primary else c.surfaceRaised,
        icon = icon ?: if (selected) R.drawable.ic_check else null, onClick = onClick)
}
