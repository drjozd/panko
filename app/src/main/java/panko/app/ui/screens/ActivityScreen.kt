package panko.app.ui.screens

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import panko.app.ui.components.TabHeader
import panko.app.ui.components.HowWeKnow
import panko.app.ui.components.Kind
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import panko.app.ui.components.Hairline
import panko.app.ui.components.HourBars
import panko.app.ui.components.Overline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.HeroScore
import panko.app.ui.components.Space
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

/** One day: steps by hour, how the score adds up, the walks, runs and naps, heart-rate zones and the week. */
@Composable
fun ActivityScreen(state: ActivityState?, today: LocalDate, zone: ZoneId, nudgesOn: Boolean, nudgeWindow: Pair<Int, Int>, actions: ActivityActions,
                   workout: WorkoutUi? = null) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = panko.app.ui.components.bottomNavClearance()),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        TabHeader("Activity", state?.let { Format.day(it.date, today) }, state?.date?.takeIf { it >= today.minusDays(1) }?.let { Format.shortDate(it) },
            state != null && state.date < today, actions.previous, actions.next)
        if (state == null) return@Column
        // a workout belongs to now: the card shows on today only (null in previews), first, where its Start is in reach
        if (workout != null && state.date == today) WorkoutCard(workout, zone)
        StepsHero(state, today)
        PankoCard { ScoreParts(state) }
        MovesCard(state, zone, nudgeWindow, nudgesOn)
        ZonesCard(state.zones)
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
        actions.trends?.let { TrendsRow(it) }
    }
}

@Composable
private fun StepsHero(s: ActivityState, today: LocalDate) {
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
            HeroScore(s.score.score, a.score.verdict)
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
        CardTitle(if (a.resting) "What makes the score" else "What makes the score ${s.score.score}", kind = Kind.OURS)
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
        val active = s.score.activeMinutes; val moved = s.score.movedEveryHour
        HowWeKnow(if (active != null && moved != null) "0.50 × ${s.score.goal} + 0.30 × $active + 0.20 × $moved = ${s.score.score}" else null,
            "Steps" to "Counted by the ring's own motion chip, minute by minute.",
            "Weights" to "Our own judgement, not fitted to a study.",
            "Estimates" to "Distance and calories come from your steps, height and weight, not from GPS or a breath test.",
            "Code" to "core/Activity.kt")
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
