package panko.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import panko.app.ring.RingFinder
import panko.app.ui.components.SwitchRow
import panko.core.Proximity
import panko.app.R
import panko.app.data.ReadyCard
import panko.app.ring.RingScanner
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ContributorRow
import panko.app.ui.components.Hairline
import panko.app.ui.components.Overline
import panko.app.ui.components.ScoreRing
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PankoSheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Panko.colors.surface, contentColor = Panko.colors.text) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.xxl).navigationBarsPadding()) {
            content()
        }
    }
}

/** How Ready was worked out, contributor by contributor, and what it can't see. */
@Composable
fun ReadySheet(card: ReadyCard, onDismiss: () -> Unit, onWhy: (() -> Unit)? = null,
               /** Ready tuned to how you feel ([panko.core.ReadinessTuning]), and going back to plain Ready. */
               tuning: panko.core.ReadinessTuning.Tuning? = null, onResetTuning: (() -> Unit)? = null) {
    val c = Panko.colors
    PankoSheet(onDismiss) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val value = when (card) { is ReadyCard.Ready -> card.score.value; is ReadyCard.Calibrating -> card.score?.value; else -> null }
            ScoreRing(value, c.ready, size = 84.dp, stroke = 8.dp) { Text(value?.toString() ?: "–", style = Panko.type.number, color = c.text) }
            Spacer(Modifier.width(Space.l))
            Column {
                Text("Ready", style = Panko.type.headline, color = c.text)
                Text(when (card) {
                    is ReadyCard.Ready -> card.score.verdict
                    is ReadyCard.Calibrating -> "Learning your baseline: ${card.nightsToGo} more ${if (card.nightsToGo == 1) "night" else "nights"}"
                    is ReadyCard.Unavailable -> card.reason
                }, style = Panko.type.label, color = c.textMuted)
            }
        }
        val result = (card as? ReadyCard.Ready)?.result
        if (result != null) {
            Spacer(Modifier.height(Space.xl))
            CardTitle("What went into it")
            val tuned = tuning?.takeIf { it.changed }
            fun weight(p: panko.core.Readiness.Part) = tuned?.weight(p) ?: p.weight
            val total = result.contributors.sumOf { weight(it.part) }
            for (k in result.contributors) {
                Spacer(Modifier.height(Space.m))
                ContributorRow(k.part.label, k.value, k.detail, c.ready, weightPct = (weight(k.part) / total * 100).roundToInt())
            }
            if (tuned != null) {
                Spacer(Modifier.height(Space.m))
                Text("Tuned to you: from ${tuned.answers} answers to \"How do you feel?\", Ready now matches you on " +
                    "${(tuned.agreementAfter * 100).roundToInt()}% of those mornings (${(tuned.agreementBefore * 100).roundToInt()}% before)" +
                    (if (tuned.bias != 0) ", and leans ${if (tuned.bias > 0) "+" else "−"}${kotlin.math.abs(tuned.bias)} points" else "") + ".",
                    style = Panko.type.caption, color = c.textMuted)
                if (onResetTuning != null) Text("Reset to plain Ready", style = Panko.type.label, color = c.primary,
                    modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onResetTuning).padding(vertical = Space.xs))
            }
            if (onWhy != null) WhyLink(onWhy)
        }
        Spacer(Modifier.height(Space.xl))
        Text("Ready compares this morning with your own normal: resting heart rate against your last 30 nights, last night's sleep, " +
            "sleep owed this week, yesterday's activity and how regular your sleep is. It can't see heart-rate variability or skin " +
            "temperature, which this ring doesn't measure, so treat it as a nudge, not a verdict.", style = Panko.type.caption, color = c.textMuted)
    }
}

/** Choosing a ring: what's paired or connected first, then what's advertising nearby. */
@Composable
fun ScanSheet(state: RingScanner.State, onChoose: (RingScanner.Found) -> Unit, onEnterAddress: () -> Unit, onRetry: () -> Unit, onDismiss: () -> Unit) {
    val c = Panko.colors
    PankoSheet(onDismiss) {
        Text("Choose your ring", style = Panko.type.headline, color = c.text)
        Spacer(Modifier.height(Space.s))
        if (state.scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = c.primary, trackColor = c.surfaceRaised)
        Spacer(Modifier.height(Space.s))
        Text(state.error ?: when {
            state.found.count { it.likelyRing } > 1 -> "Tap your ring. Not sure which? Hold it against the phone and watch which one reads \"right here\"."
            state.found.any { it.likelyRing } -> "Tap your ring. Keep it close to the phone."
            state.seenTotal == 0 -> "Looking… keep the ring close. If nothing shows up, switch Location on (some phones hide Bluetooth results without it)."
            else -> "Seen ${state.seenTotal} Bluetooth devices, none that looks like a ring yet. Unpair it in the phone's Bluetooth settings and close JRing."
        }, style = Panko.type.label, color = if (state.error != null) c.bad else c.textMuted)
        Spacer(Modifier.height(Space.m))
        val rings = state.found.filter { it.likelyRing }
        val others = state.found.filter { !it.likelyRing }
        if (rings.isNotEmpty()) CardTitle("Rings")
        rings.forEachIndexed { i, f ->
            if (i > 0) Hairline()
            val model = f.model
            SettingRow(model?.label ?: f.name, "Connect", (if (model != null) "${f.name} · " else "") + "${f.detail} · ${f.address}",
                icon = R.drawable.ic_trip_origin) { onChoose(f) }
        }
        if (others.isNotEmpty()) {
            Spacer(Modifier.height(Space.l))
            CardTitle("Other devices")
            others.take(12).forEachIndexed { i, f ->
                if (i > 0) Hairline()
                SettingRow(f.name, null, "${f.detail} · ${f.address}", valueColor = c.textMuted) { onChoose(f) }
            }
        }
        Spacer(Modifier.height(Space.l))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            SecondaryButton("Scan again", Modifier.weight(1f), icon = R.drawable.ic_sync, enabled = !state.scanning, onClick = onRetry)
            SecondaryButton("Enter address", Modifier.weight(1f), onClick = onEnterAddress)
        }
    }
}

/**
 * Find my ring: warmer or colder from the ring's Bluetooth signal. Big, glanceable words, a meter, and (in [PankoRoot])
 * Geiger-counter beeps, so you can search under the sofa without looking at the screen.
 */
@Composable
fun FindRingSheet(state: RingFinder.State, lastSeen: String?, sound: Boolean, onSound: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val c = Panko.colors
    val r = state.reading
    val (word, colour) = when (r.trend) {
        Proximity.Trend.SEARCHING -> "Listening…" to c.textMuted
        Proximity.Trend.WARMER -> "Warmer" to c.heart
        Proximity.Trend.COLDER -> "Colder" to c.oxygen
        Proximity.Trend.STEADY -> "Keep moving" to c.text
        Proximity.Trend.LOST -> "Lost it" to c.warn
    }
    PankoSheet(onDismiss) {
        Text("Find your ring", style = Panko.type.headline, color = c.text)
        Spacer(Modifier.height(Space.xl))
        Text(word, style = Panko.type.display, color = colour, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(Space.xs))
        Text(when (r.trend) {
            Proximity.Trend.SEARCHING -> "Haven't heard the ring yet. Walk around slowly."
            Proximity.Trend.LOST -> "No signal for ${r.sinceHeardMs / 1000} s. Go back the way you came."
            else -> "${r.zone.label} · ${r.dbm} dBm"
        }, style = Panko.type.bodyStrong, color = c.textMuted)
        Spacer(Modifier.height(Space.l))
        // the meter: how strong the signal is now, with a tick at the best so far
        val best = r.bestDbm?.let { Proximity.strength(it.toDouble()) }
        Box(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)).background(c.surfaceRaised)) {
            Box(Modifier.fillMaxWidth(r.strength).height(14.dp).clip(RoundedCornerShape(7.dp)).background(if (r.dbm == null) c.textFaint else colour))
            if (best != null && best > 0f) Box(Modifier.fillMaxWidth(best).height(14.dp)) {
                Box(Modifier.align(Alignment.CenterEnd).width(2.dp).height(14.dp).background(c.text))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.xs)) {
            Text("Far", style = Panko.type.caption, color = c.textFaint, modifier = Modifier.weight(1f))
            if (r.bestDbm != null) Text("Best so far ${r.bestDbm} dBm", style = Panko.type.caption, color = c.textFaint, modifier = Modifier.weight(2f), textAlign = TextAlign.Center)
            Text("Right here", style = Panko.type.caption, color = c.textFaint, modifier = Modifier.weight(1f), textAlign = TextAlign.End)
        }
        if (state.error != null) {
            Spacer(Modifier.height(Space.m))
            Text(state.error, style = Panko.type.label, color = c.bad)
        }
        Spacer(Modifier.height(Space.l))
        Text("Move a step at a time and pause a second or two: the signal takes a moment to catch up. Hold the phone low; " +
            "the ring's antenna is tiny and a cushion or your body blocks it.", style = Panko.type.body, color = c.textMuted)
        Spacer(Modifier.height(Space.s))
        Text(if (state.viaLink) "Connected to the ring, reading the link's signal." else
            "Listening for the ring's broadcast. Close JRing and anything else that might be connected to it. A flat ring can't be heard.",
            style = Panko.type.label, color = c.textFaint)
        if (lastSeen != null) {
            Spacer(Modifier.height(Space.s))
            Text("Last synced with this phone $lastSeen.", style = Panko.type.label, color = c.textFaint)
        }
        Spacer(Modifier.height(Space.m))
        SwitchRow("Beep", sound, "Faster beeps as you get closer", onChange = onSound)
    }
}


/** Today's tags, from the + beside the navigation: tap a suggestion to add it, a tag to remove it. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun TagSheet(today: List<panko.app.data.Tag>, suggestions: List<String>, onAdd: (String) -> Unit, onRemove: (Long) -> Unit,
             onCustom: () -> Unit, onDismiss: () -> Unit,
             /** The quick caffeine buttons: each drink's mg, and what a tap does. None in previews. */
             caffeineMg: ((panko.core.Caffeine.Drink) -> Int)? = null, onCaffeine: (panko.core.Caffeine.Drink) -> Unit = {},
             onReading: (() -> Unit)? = null) {
    val c = Panko.colors
    PankoSheet(onDismiss) {
        Text("How was today?", style = Panko.type.headline, color = c.text)
        Text("Tag what might affect tonight. After a few weeks Panko can tell you what actually changes your sleep.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        Spacer(Modifier.height(Space.l))
        if (caffeineMg != null) CaffeineButtons(caffeineMg, onCaffeine)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            for (t in today) TagChip(t.name, selected = true) { onRemove(t.id) }
            for (s in suggestions) TagChip(s, selected = false) { onAdd(s) }
            TagChip("Other…", selected = false, icon = panko.app.R.drawable.ic_add) { onCustom() }
        }
        // the other thing the + is for: a reading from your own thermometer, cuff, scale or oximeter
        if (onReading != null) {
            Spacer(Modifier.height(Space.l))
            SecondaryButton("Add a reading from another device", Modifier.fillMaxWidth(), icon = panko.app.R.drawable.ic_thermostat, onClick = onReading)
        }
        Spacer(Modifier.height(Space.xl))
    }
}

/**
 * One row of a tab's "More" list: what it is, its status in a line, and the cards it opens in a sheet of its own.
 * The tab remembers which row is open by [title], so a score ring can open "What shaped the score" too.
 */
class MoreItem(val title: String, val status: String?, val content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)

/**
 * What a tab keeps off its one screen, listed where you can see it: a row for each, with its status underneath.
 * Tapping a row opens [MoreSheet] on it.
 */
@Composable
fun MoreCard(title: String, items: List<MoreItem>, onTrends: (() -> Unit)? = null, onOpen: (String) -> Unit) {
    if (items.isEmpty()) return
    panko.app.ui.components.PankoCard(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle(title, Modifier.padding(top = Space.s, bottom = Space.xs))
        items.forEachIndexed { i, item ->
            if (i > 0) Hairline()
            SettingRow(item.title, null, item.status) { onOpen(item.title) }
        }
        // Trends is a page of its own, not a sheet: the last row, when there is a way to open it
        if (onTrends != null) {
            Hairline()
            SettingRow(TRENDS_TITLE, null, TRENDS_LINE, onClick = onTrends)
        }
    }
}

/** The sheet for the open row of a [MoreCard], if any. Each card carries its own title. */
@Composable
fun MoreSheet(items: List<MoreItem>, open: String?, onDismiss: () -> Unit) {
    val item = items.firstOrNull { it.title == open } ?: return
    DetailsSheet(null, onDismiss) { item.content(this) }
}

/** A sheet of cards over the page's background: what a row of a tab's "More" list, or of Gestures, opens. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailsSheet(title: String?, onDismiss: () -> Unit, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Panko.colors.background, contentColor = Panko.colors.text) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Space.gutter).padding(bottom = Space.xxl).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(Space.m)) {
            if (title != null) Text(title, style = Panko.type.headline, color = Panko.colors.text)
            content()
        }
    }
}

/**
 * "Ring update found": slides up over the dimmed app when Panko has newer firmware than the ring runs. Install now
 * starts the update (the Firmware page shows it); Install later asks again tomorrow. Swiping it away counts as later.
 */
@Composable
fun FirmwareOfferSheet(to: String, from: String?, sizeKb: Int, notes: String?, onInstall: () -> Unit, onLater: () -> Unit) {
    val c = Panko.colors
    PankoSheet(onLater) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Space.s))
            androidx.compose.foundation.Image(androidx.compose.ui.res.painterResource(panko.app.R.drawable.ring_photo), null,
                Modifier.size(96.dp))
            Spacer(Modifier.height(Space.m))
            Text("Ring update found", style = Panko.type.headline, color = c.text)
            Spacer(Modifier.height(Space.xs))
            Text(listOfNotNull(from, to).joinToString("  →  "), style = Panko.type.title, color = c.primary)
        }
        Spacer(Modifier.height(Space.l))
        if (!notes.isNullOrBlank()) {
            Text("What's new", style = Panko.type.label, color = c.textMuted)
            Spacer(Modifier.height(Space.xs))
            notes.lines().filter { it.isNotBlank() }.forEach { line ->
                Row(Modifier.padding(vertical = 3.dp)) {
                    Text("•", style = Panko.type.body, color = c.primary, modifier = Modifier.width(18.dp))
                    Text(line.trim().removePrefix("- ").removePrefix("• "), style = Panko.type.body, color = c.text)
                }
            }
            Spacer(Modifier.height(Space.m))
        }
        Text("About a minute ($sizeKb KB). Keep the phone near the ring until it's done. If anything goes wrong, the ring keeps the firmware it has now.",
            style = Panko.type.caption, color = c.textMuted)
        Spacer(Modifier.height(Space.xl))
        PrimaryButton("Install now", Modifier.fillMaxWidth(), onClick = onInstall)
        Spacer(Modifier.height(Space.s))
        SecondaryButton("Install later", Modifier.fillMaxWidth(), onClick = onLater)
    }
}

/** The way into "Why did this change?" ([ScoreWhySheet]) under a score's parts. */
@Composable
fun WhyLink(onClick: () -> Unit) {
    Text("Why did this change?", style = Panko.type.label, color = Panko.colors.primary,
        modifier = Modifier.fillMaxWidth().padding(top = Space.m)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(vertical = Space.xs),
        textAlign = TextAlign.Center)
}
