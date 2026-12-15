package panko.app.ui.screens

import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import panko.app.ui.components.TabHeader
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import panko.app.R
import panko.app.data.ActivityState
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ContributorRow
import panko.app.ui.components.DayStepper
import panko.app.ui.components.Hairline
import panko.app.ui.components.HourBars
import panko.app.ui.components.Overline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.ScreenHeader
import panko.app.ui.components.HeroScore
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.components.TrendBars
import panko.app.ui.theme.Panko
import panko.core.ActivityAnalysis
import java.time.LocalDate
import java.time.ZoneId

data class ActivityActions(
    val previous: () -> Unit = {},
    val next: () -> Unit = {},
    val setNudges: (Boolean) -> Unit = {},
    /** Opens Trends; null in previews. */
    val trends: (() -> Unit)? = null,
)

/**
 * One day on one screen: steps by hour and the week. The score's parts, the walks, runs and naps and the heart-rate
 * zones are listed under "More about this day", each row opening its own sheet; the score ring opens its parts.
 */
@Composable
fun ActivityScreen(state: ActivityState?, today: LocalDate, zone: ZoneId, nudgesOn: Boolean, nudgeWindow: Pair<Int, Int>, actions: ActivityActions) {
    // the row of "More about this day" whose sheet is open
    var open by remember { mutableStateOf<String?>(null) }
    val more = if (state != null) moreAboutDay(state, zone, nudgeWindow, nudgesOn) else emptyList()
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = panko.app.ui.components.floatingNavClearance()),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        TabHeader("Activity", state?.let { Format.day(it.date, today) }, state?.date?.takeIf { it >= today.minusDays(1) }?.let { Format.shortDate(it) },
            state != null && state.date < today, actions.previous, actions.next)
        if (state == null) return@Column
        StepsHero(state, today) { open = SHAPED_THE_SCORE }
        PankoCard {
            CardTitle("Last 7 days")
            Spacer(Modifier.height(Space.s))
            TrendBars(state.week.map { it.second.toFloat() }, state.week.map { Format.weekday2(it.first) }, Panko.colors.accent,
                target = state.card.goal.toFloat(), targetLabel = Format.stepsShort(state.card.goal), description = "Steps per day, last seven days",
                height = 88.dp)
            val avg = state.week.map { it.second }.filter { it > 0 }.takeIf { it.isNotEmpty() }?.average()?.toInt()
            if (avg != null) Text("Average ${Format.steps(avg)} steps a day", style = Panko.type.label, color = Panko.colors.textMuted,
                modifier = Modifier.padding(top = Space.s))
        }
        MoreCard("More about this day", more, actions.trends) { open = it }
    }
    MoreSheet(more, open) { open = null }
}

/** The rows under the week: each with the one line that says whether it's worth opening. */
internal fun moreAboutDay(s: ActivityState, zone: ZoneId, dayWindow: Pair<Int, Int>, nudgesOn: Boolean): List<MoreItem> {
    val lowest = listOfNotNull("Step goal" to s.score.goal, s.score.activeMinutes?.let { "Active minutes" to it },
        s.score.movedEveryHour?.let { "Moved every hour" to it }).minBy { it.second }
    val bouts = s.day?.bouts.orEmpty()
    fun count(n: Int, one: String) = if (n == 0) null else if (n == 1) "1 $one" else "$n ${one}s"
    val moves = listOfNotNull(
        count(bouts.count { it.kind != ActivityAnalysis.Kind.RUN }, "walk"), count(bouts.count { it.kind == ActivityAnalysis.Kind.RUN }, "run"),
        count(s.naps.size, "nap"),
    ).joinToString(" · ").ifEmpty { if (s.day == null) "Needs the ring's step history" else "No walks of 10 minutes or more yet" }
    return listOf(
        MoreItem(SHAPED_THE_SCORE, "Lowest part: ${lowest.first}, ${lowest.second} of 100") { PankoCard { ScoreParts(s) } },
        MoreItem("Walks, runs and rests", moves) { MovesCard(s, zone, dayWindow, nudgesOn) },
        MoreItem("Heart-rate zones", s.zones?.takeIf { it.total > 0 }?.let { "${Format.duration(it.trainingMin)} steady or harder" }
            ?: "No time in a zone on this day") { ZonesCard(s.zones) },
    )
}

@Composable
private fun StepsHero(s: ActivityState, today: LocalDate, onScore: () -> Unit) {
    val c = Panko.colors
    val a = s.card
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Overline("Steps")
                Text(Format.steps(a.steps), style = Panko.type.display, color = c.text)
                // the goal is in the score's first row; this line stays one line
                Text(listOfNotNull(Format.km(a.km), "${a.kcal} kcal", a.hourly?.let { "${Format.duration(a.activeMin)} active" })
                    .joinToString(" · "), style = Panko.type.label, color = c.textMuted, maxLines = 1)
            }
            HeroScore(s.score.score, a.score.verdict, c.accent, onClick = onScore)
        }
        Spacer(Modifier.height(Space.l))
        if (a.hourly != null) HourBars(a.hourly, c.accent, highlight = if (s.date == today) a.currentHour else -1, height = 120.dp)
        else Text("Steps by hour appear once the ring sends its step history.", style = Panko.type.caption, color = c.textMuted)
    }
}

/** The activity score, part by part. */
@Composable
private fun ScoreParts(s: ActivityState) {
    val c = Panko.colors
    val a = s.card
    run {
        Text("What shaped the score", style = Panko.type.bodyStrong, color = c.text)
        Text("Each part is scored out of 100; the score is their weighted average.", style = Panko.type.caption, color = c.textMuted)
        Spacer(Modifier.height(Space.m))
        ContributorRow("Step goal", s.score.goal, "${Format.steps(a.goal)} · ${minOf(100, (a.steps * 100.0 / a.goal.coerceAtLeast(1)).roundToInt())}%", c.accent,
            weightPct = if (s.score.activeMinutes == null) 100 else 50)
        val goalNote = if (a.resting) "Rest mode is on: the goal is here for reference only."
            else a.goalWhy?.takeIf { it != panko.core.StepGoal.Why.FIXED }?.let { it.label + "." }
        goalNote?.let { Text(it, style = Panko.type.caption, color = c.textMuted) }
        Spacer(Modifier.height(Space.m))
        ContributorRow("Active minutes", s.score.activeMinutes, if (a.hourly != null) "${Format.duration(a.activeMin)} (goal 30m)" else "needs step history", c.accent,
            weightPct = if (s.score.activeMinutes == null) null else 30)
        Spacer(Modifier.height(Space.m))
        val d = s.day
        ContributorRow("Moved every hour", s.score.movedEveryHour, d?.let { "${it.movedHours} of ${it.awakeHoursSoFar} hours" } ?: "needs step history", c.accent,
            weightPct = if (s.score.movedEveryHour == null) null else 20)
        if (s.score.activeMinutes == null) Text("Scored on steps alone until the ring sends minute-by-minute history.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.m))
    }
}

@Composable
private fun MovesCard(s: ActivityState, zone: ZoneId, dayWindow: Pair<Int, Int>, nudgesOn: Boolean) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Walks, runs and rests")
        val bouts = s.day?.bouts.orEmpty()
        if (bouts.isEmpty() && s.naps.isEmpty()) {
            Text(if (s.day == null) "Needs the ring's step history." else "No walks of 10 minutes or more yet.",
                style = Panko.type.body, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
        }
        for ((i, b) in bouts.withIndex()) {
            if (i > 0) Hairline()
            val run = b.kind == ActivityAnalysis.Kind.RUN
            MoveRow(if (run) R.drawable.ic_directions_run else R.drawable.ic_directions_walk, if (run) "Run" else "Walk",
                "${Format.time(b.startUtc, zone)} · ${Format.duration(b.minutes)} · ${b.cadence} steps/min", Format.steps(b.steps))
        }
        for (n in s.naps) {
            Hairline()
            // a nap is sleep: sleep's colour here as on Today
            MoveRow(R.drawable.ic_hotel, "Nap", "${Format.approxRange(n.startUtc, n.endUtc, zone)} · ${n.averageHr} bpm",
                Format.duration(Format.approxSpanMin(n.startUtc, n.endUtc)), c.sleep)
        }
        // one waking day everywhere: the hours outside your night (Settings), also used for moved hours and reminders
        val day = "${Format.clock(dayWindow.first)}–${Format.clock(dayWindow.second)}"
        Text(listOfNotNull(
            s.day?.takeIf { it.longestStillMin >= 60 }?.let { "Longest still stretch: ${Format.duration(it.longestStillMin)}." },
            if (nudgesOn) "Move reminders notify your phone after 50 still minutes." else null,
            "Your day here is $day, outside your night hours.",
        ).joinToString(" "), style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.m))
    }
}

@Composable
private fun MoveRow(icon: Int, title: String, detail: String, value: String, tint: androidx.compose.ui.graphics.Color = Panko.colors.accent) {
    val c = Panko.colors
    Row(Modifier.padding(vertical = Space.m), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(tint.copy(alpha = if (c.isDark) 0.16f else 0.12f)), contentAlignment = Alignment.Center) {
            PankoIcon(icon, null, tint = tint, size = 20.dp)
        }
        Spacer(Modifier.width(Space.m))
        Column(Modifier.weight(1f)) {
            Text(title, style = Panko.type.bodyStrong, color = c.text)
            Text(detail, style = Panko.type.caption, color = c.textMuted)
        }
        Text(value, style = Panko.type.numberSmall, color = c.text)
    }
}
