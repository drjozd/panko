package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.ReadyCard
import panko.app.data.SleepCard
import panko.app.data.TodayState
import panko.app.ring.LiveRing
import panko.app.ring.RingTransport
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.DayRing
import panko.app.ui.components.DayRingModel
import panko.app.ui.components.Kind
import panko.app.ui.components.KindTag
import panko.app.ui.components.LoopPart
import panko.app.ui.components.RingPart
import panko.app.ui.components.RingStage
import panko.core.DayShape
import panko.core.SleepScorer
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.Pill
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.RoundIconButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.bottomNavClearance
import panko.app.ui.theme.Panko
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** What Today can ask the rest of the app to do. */
data class TodayActions(
    val openSleep: () -> Unit = {},
    val openHeart: () -> Unit = {},
    val openActivity: () -> Unit = {},
    val openRing: () -> Unit = {},
    val openSettings: () -> Unit = {},
    /** Opens the ring picker straight away (first run). */
    val findRing: () -> Unit = {},
    /** "Why did this change?" for this morning's Ready; null in previews. */
    val whyReady: (() -> Unit)? = null,
    val resetTuning: () -> Unit = {},
    /** The tag sheet, with the caffeine buttons and readings from other devices. */
    val openTags: () -> Unit = {},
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
 * Today is the day itself, drawn as one ring ([DayRing]) with Ready in the middle. Under it, in the same colours, the
 * same day in words and numbers, then how Ready adds up, tonight, and your tags. Nothing waits behind a tap: the ring
 * and the rows only lead to the pages with more of the same.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TodayScreen(state: TodayState?, live: LiveRing, nowUtc: Long, zone: ZoneId, actions: TodayActions, hasRing: Boolean = true,
                profileComplete: Boolean = true, userName: String? = null, stage: RingStage = remember { RingStage() }) {
    PullToRefreshBox(isRefreshing = live.syncing, onRefresh = actions.sync, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = Space.gutter, end = Space.gutter, top = Space.s, bottom = bottomNavClearance()),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            val now = java.time.Instant.ofEpochSecond(nowUtc).atZone(zone)
            Header(now.hour, userName, Format.shortDate(state?.date ?: now.toLocalDate()), live, actions)
            if (!hasRing) { WelcomeCard(actions); return@Column }
            if (live.historyMissing) HistoryBanner(actions.explainHistory)
            else if (!profileComplete) ProfilePrompt(actions.setUpProfile)
            if (state == null) { Text("Reading your data…", style = Panko.type.body, color = Panko.colors.textMuted); return@Column }
            val model = remember(state) { ringOf(state) }
            SideEffect { stage.model = model }
            DayRing(model, stage, { part -> when (part) {
                LoopPart.SLEEP -> actions.openSleep(); LoopPart.HEART -> actions.openHeart(); LoopPart.STEPS -> actions.openActivity() } },
                Modifier.align(Alignment.CenterHorizontally).bleed(Space.l))
            state.insight?.let { Text(it, style = Panko.type.title, color = Panko.colors.text) }
            DayInWords(state, live, nowUtc, zone, actions)
            state.rest?.let { RestModeCard(it, actions.setRestMode) }
            ReadySection(state.ready, state.tuning, actions.whyReady, actions.resetTuning)
            state.bedtime?.let { b ->
                PankoCard {
                    CardTitle("Tonight", kind = Kind.ESTIMATED)
                    Spacer(Modifier.height(Space.xs))
                    Text("Bed between ${Format.clock(b.startMin)} and ${Format.clock(b.endMin)}", style = Panko.type.number, color = Panko.colors.text)
                    Text("To wake rested at your usual ${Format.clock(b.typicalWakeMin)}. The sum behind it is under Habits, on Sleep.",
                        style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs))
                }
            }
            TagsSection(state, actions)
        }
    }
}

/** Today as [DayRing] draws it: its shape, and what to say about each part. */
internal fun ringOf(s: TodayState): DayRingModel {
    val night = s.sleep as? SleepCard.Night
    val short = night?.let { it.needMin - it.asleepMin } ?: 0
    val ups = night?.let { SleepScorer.longWakeUps(it.stages) } ?: 0
    val sleep = if (night == null) RingPart("–", "–", "asleep", "no night yet") else RingPart(
        "~" + Format.duration(night.asleepMin), "~" + Format.duration(night.asleepMin), "asleep of ${Format.duration(night.needMin)}",
        listOfNotNull(if (short > 0) null else "all you need", when (ups) { 0 -> "never up for long"; 1 -> "up once"; else -> "up $ups times" }).joinToString(", "))
    val d = s.shape.heartDelta
    val heart = when {
        d != null -> RingPart(if (d == 0) "as usual" else "${abs(d)} ${if (d > 0) "above" else "below"} usual", if (d > 0) "+$d" else if (d < 0) "−${-d}" else "±0",
            "bpm while asleep", "against your usual")
        night == null -> RingPart("–", "–", "bpm while asleep", "no night yet")
        else -> RingPart("learning", "–", "bpm while asleep", "learning your usual")
    }
    val a = s.activity
    val steps = RingPart(Format.steps(a.steps), Format.steps(a.steps), if (a.resting) "steps" else "steps of ${Format.steps(a.goal)}",
        if (a.resting) "rest mode, no goal" else if (a.steps >= a.goal) "goal reached" else "${Format.steps(a.goal - a.steps)} to go")
    val ready = s.ready
    val score = when (ready) { is ReadyCard.Ready -> ready.score.value; is ReadyCard.Calibrating -> ready.score?.value; is ReadyCard.Unavailable -> null }
    return DayRingModel(sleep, heart, steps, s.shape, score?.toString() ?: "–", "Ready",
        when (ready) { is ReadyCard.Ready -> ready.score.verdict.lowercase(); is ReadyCard.Calibrating -> "learning you"; is ReadyCard.Unavailable -> "no night yet" })
}

/** The wordmark, the ring's state and settings; under them the greeting and the date. */
@Composable
private fun Header(hour: Int, name: String?, date: String, live: LiveRing, actions: TodayActions) {
    val c = Panko.colors
    // "good night" is a goodbye: late evening stays "good evening", and after midnight it's a gentler nudge
    val hello = when (hour) { in 5..10 -> "Good morning"; in 11..16 -> "Good afternoon"; in 17..23 -> "Good evening"; else -> "Still up" }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Logo(Modifier.height(40.dp))
            Spacer(Modifier.weight(1f))
            RingStatus(live, actions.openRing)
            Spacer(Modifier.width(Space.s))
            RoundIconButton(R.drawable.ic_settings, "Settings", onClick = actions.openSettings)
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
            if (name.isNullOrBlank()) Text("$hello. Tap to add your name", style = Panko.type.bodyStrong, color = c.text,
                modifier = Modifier.weight(1f).clickable(role = Role.Button, onClick = actions.setName))
            else Text("$hello, $name", style = Panko.type.bodyStrong, color = c.text, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Text(date, style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(start = Space.m))
        }
    }
}

/** The ring's key and the day's numbers at once: each colour, what it is and how much of it there was. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DayInWords(state: TodayState, live: LiveRing, nowUtc: Long, zone: ZoneId, actions: TodayActions) {
    val c = Panko.colors
    PankoCard {
        when (val s = state.sleep) {
            is SleepCard.Night -> {
                DayRow(c.sleep, "Sleep", "${Format.approxRange(s.onsetUtc, s.wakeUtc, zone)}\nScore ${s.score.value}, ${s.score.verdict.lowercase()}",
                    "~" + Format.duration(s.asleepMin), actions.openSleep)
            }
            is SleepCard.None -> DayRow(c.sleep, "Sleep", if (live.historyMissing) "Paused: ${s.reason}" else s.reason, "–", actions.openSleep)
        }
        panko.app.ui.components.Hairline()
        val h = state.heart
        val spot = live.spot?.takeIf { it.running && it.kind == panko.core.SessionScheduler.Spot.HEART_RATE }
        DayRow(c.heart, "Heart rate", when {
            spot != null -> spot.message
            h.latestUtc != null -> "Read ${Format.ago(h.latestUtc, nowUtc)}" + (h.restingHr?.let { "\nResting $it last night" } ?: "")
            else -> "No reading yet today"
        }, (spot?.value ?: h.latestBpm)?.let { "$it bpm" } ?: "–", actions.openHeart)
        panko.app.ui.components.Hairline()
        val a = state.activity
        DayRow(c.accent, "Steps", if (a.resting) "Rest mode · ${Format.km(a.km)}" else "Of ${Format.steps(a.goal)} · ${Format.km(a.km)}\nActivity ${a.score.value}, ${a.score.verdict.lowercase()}",
            Format.steps(a.steps), actions.openActivity)
        panko.app.ui.components.Hairline()
        RingRules((state.sleep as? SleepCard.Night)?.needMin ?: 480, state.activity.resting)
        FlowRow(Modifier.padding(top = Space.m), horizontalArrangement = Arrangement.spacedBy(Space.l), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Kind.values().forEach { KindTag(it) }
        }
    }
}

/** How the day shapes the ring ([DayShape]), in words. */
@Composable
private fun RingRules(needMin: Int, resting: Boolean) {
    val c = Panko.colors
    Text("What shapes your ring", style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.padding(top = Space.m))
    @Composable fun rule(name: String?, color: Color, text: String) = Text(androidx.compose.ui.text.buildAnnotatedString {
        if (name != null) { pushStyle(androidx.compose.ui.text.SpanStyle(color, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)); append(name); pop(); append(" ") }
        append(text)
    }, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
    rule(null, c.text, "A good day is a whole, thick, even ring. The pale band is a full day: where you see it, something was missing. An opening with no band wasn't measured.")
    rule("Sleep", if (c.isDark) c.sleepLight else c.sleep, "from falling asleep to waking. Full is the ${Format.duration(needMin)} you need. Each time you were up for ${SleepScorer.LONG_WAKE_MIN} minutes or more cuts a notch where it happened.")
    rule("Heart", c.heart, "through the same night, against your own last 30 nights. As calm as usual or calmer is full; each beat a minute above takes ${(DayShape.PER_BEAT * 100).roundToInt()}% off. It uses the night because by day the ring misses you while you move.")
    rule("Steps", c.accent, if (resting) "from ${DayShape.STEPS_FROM_H} in the morning to midnight. In rest mode there is no goal, so the hours gone by are full."
        else "from ${DayShape.STEPS_FROM_H} in the morning to midnight. Full is today's goal. Hours you moved bulge, hours you sat dip, hours to come are empty.")
    rule(null, c.text, "These are Panko's own drawing rules, not a medical score, and the waves are only for looks. Press a colour to read it; let go to open its page.")
}

@Composable
private fun DayRow(color: Color, name: String, detail: String, value: String, onClick: () -> Unit) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open $name", onClick = onClick).padding(vertical = Space.s)
        .semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 3.dp).size(width = 8.dp, height = 40.dp).clip(RoundedCornerShape(4.dp)).background(color))
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(name, style = Panko.type.bodyStrong, color = c.text)
            Text(detail, style = Panko.type.caption, color = c.textMuted)
        }
        Text(value, style = Panko.type.number.copy(fontSize = androidx.compose.ui.unit.TextUnit(22f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.text,
            maxLines = 1, modifier = Modifier.padding(start = Space.m))
        PankoIcon(R.drawable.ic_chevron_right, null, Modifier.padding(top = 5.dp), tint = c.textFaint, size = 20.dp)
    }
}

/** Today's tags and the way to add one, a drink with caffeine or a reading from another device. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagsSection(state: TodayState, actions: TodayActions) {
    PankoCard {
        CardTitle("Tags today")
        Text("Tag what might change your night (coffee, alcohol, a late workout). Sleep shows what each one did.",
            style = Panko.type.caption, color = Panko.colors.textMuted, modifier = Modifier.padding(top = Space.xs, bottom = Space.s))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            for (t in state.tagsToday) TagChip(t.name, selected = true, onClick = actions.openTags)
            TagChip("Add a tag or reading", selected = false, icon = R.drawable.ic_add, onClick = actions.openTags)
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
        panko.app.ui.components.motion(androidx.compose.animation.core.tween(if (washed) 900 else 500)), label = "wash")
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
    // a battery glyph, so "76%" can't be read as a score
    val icon = when {
        live.connected && live.onCharger -> R.drawable.ic_bolt_fill
        live.connected && live.battery != null -> when { live.battery >= 80 -> R.drawable.ic_battery_full; live.battery >= 45 -> R.drawable.ic_battery_5_bar
            live.battery >= 20 -> R.drawable.ic_battery_3_bar; else -> R.drawable.ic_battery_1_bar }
        else -> null
    }
    Pill(text, color = if (live.connected) c.text else c.textMuted, dot = icon == null, dotColor = if (live.connected) c.good else c.textFaint,
        icon = icon, onClick = onClick)
}

@Composable
private fun WelcomeCard(actions: TodayActions) {
    val c = Panko.colors
    PankoCard {
        Text("Welcome to Panko", style = Panko.type.title, color = c.text)
        Text("Connect your ring and Panko draws your day here as one ring: sleep, heart rate and steps. Everything stays on this phone.",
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
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.warn.copy(alpha = if (c.isDark) 0.12f else 0.10f))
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

/** Short and to the point: it sits between the greeting and the ring. */
@Composable
private fun ProfilePrompt(onSetUp: () -> Unit) {
    val c = Panko.colors
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surfaceRaised)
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
