package panko.app.ui.screens

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import panko.app.ui.components.TabHeader
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import panko.app.R
import panko.app.data.NightDetail
import panko.app.data.SleepState
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ContributorRow
import panko.app.ui.components.EmptyState
import panko.app.ui.components.Hairline
import panko.app.ui.components.NightShape
import panko.app.ui.components.Overline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.HeroScore
import panko.app.ui.components.HowWeKnow
import panko.app.ui.components.Kind
import panko.app.ui.components.LinkText
import panko.app.ui.components.Space
import panko.app.ui.components.StatRow
import panko.app.ui.components.TrendBars
import panko.app.ui.theme.Panko
import panko.core.SleepHabits
import panko.core.SleepScorer
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * One night, all of it on the page: its shape and numbers, how the score and the stages were worked out, the body
 * while asleep, the week, habits, and what your tags show.
 */
@Composable
fun SleepScreen(state: SleepState?, today: LocalDate, zone: ZoneId, onPrevious: () -> Unit, onNext: () -> Unit,
                /** The smart alarm row ("06:30–07:00 · weekdays" or "Off") and what tapping it does; none in previews. */
                alarmLine: String? = null, onSmartAlarm: (() -> Unit)? = null,
                /** Fix this night; none in previews. */
                fixNight: NightFixActions? = null,
                /** Bank sleep before a day (epoch day, 0 = off); none in previews. */
                setBankUntil: ((Long) -> Unit)? = null,
                /** Opens Trends; none in previews. */
                onTrends: (() -> Unit)? = null,
                /** Opens "Why did this change?" for the night shown; none in previews. */
                onWhy: ((LocalDate) -> Unit)? = null) {
    var fixing by remember { mutableStateOf(false) }
    val onFix: (() -> Unit)? = if (fixNight != null && state?.fix != null) { { fixing = true } } else null
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = panko.app.ui.components.bottomNavClearance()),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        TabHeader("Sleep", state?.let { Format.night(it.date, today) }, state?.date?.takeIf { it == today }?.let { Format.nightRange(it) },
            state != null && state.date < today, onPrevious, onNext)
        if (state == null) return@Column
        val n = state.night
        if (n != null) {
            NightHero(n, zone, onFix, state.fix?.edits?.isNotEmpty() == true)
            ContributorsCard(n, zone, onWhy?.let { f -> { f(state.date) } })
            HeartDuringSleep(n)
            NightVitalsCard(n)
        }
        else PankoCard {
            EmptyState(R.drawable.ic_bedtime, "No sleep for this night", state.reason?.message ?: "Nothing synced for this night yet.")
            Spacer(Modifier.height(Space.l))
            Text(advice(state.reason), style = Panko.type.caption, color = Panko.colors.textMuted,
                modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (onFix != null) FixLink("Slept anyway? Set the times yourself", onFix)
        }
        WeekCard(state)
        HabitsCard(state)
        SleepBankCard(state, today, setBankUntil)
        state.caffeine?.let { CaffeineCard(it, zone, System.currentTimeMillis() / 1000) }
        state.screen?.let { ScreenTimeCard(it) }
        DiscoveriesCard(state)
        if (onSmartAlarm != null) PankoCard(padding = androidx.compose.foundation.layout.PaddingValues(horizontal = Space.xl, vertical = Space.xs)) {
            panko.app.ui.components.SettingRow("Smart alarm", alarmLine, "Wake at a good moment in a window", icon = R.drawable.ic_timer, onClick = onSmartAlarm)
        }
        if (onTrends != null) TrendsRow(onTrends)
    }
    if (fixing && state != null && fixNight != null) NightFixSheet(state, zone, fixNight) { fixing = false }
}

/** The marks along the top of the night: why the readings around them don't count. */
private fun upLine(times: Int): String? = if (times == 0) null else
    "Up ${if (times == 1) "once" else "$times times"} in the night (the ${if (times == 1) "mark" else "marks"} along the top of the drawing): " +
        "heart rate and variability from then and the 20 minutes after are left out of the night's figures."

private fun advice(reason: SleepScorer.NoNight?): String = when (reason) {
    SleepScorer.NoNight.NO_STEP_HISTORY -> "Sleep tracking comes back as soon as the ring sends its step history again."
    SleepScorer.NoNight.NO_HEART_RATE, SleepScorer.NoNight.NOT_WORN -> "Wear the ring snugly overnight with automatic heart rate on; Panko only counts a night it can prove you wore the ring for."
    SleepScorer.NoNight.NOT_SYNCED -> "Open Panko near the ring in the morning, or pull down on Today to sync."
    else -> "Panko needs a still stretch of at least 3 hours with heart-rate readings through it."
}

@Composable
private fun NightHero(d: NightDetail, zone: ZoneId, onFix: (() -> Unit)? = null, corrected: Boolean = false) {
    val c = Panko.colors
    val n = d.night
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Overline("Asleep")
                Text("~" + Format.duration(n.asleepMin), style = Panko.type.display, color = c.text)
                Text("${Format.approxRange(n.onsetUtc, n.wakeUtc, zone)} · ${Format.duration(Format.approxSpanMin(n.onsetUtc, n.wakeUtc))} in bed",
                    style = Panko.type.label, color = c.textMuted)
            }
            HeroScore(d.score.value, d.score.verdict)
        }
        Spacer(Modifier.height(Space.l))
        NightShape(n.stages, n.onsetUtc, zone, heartRate = d.heartRate, up = d.up)
        Spacer(Modifier.height(Space.m))
        StatRow(
            Triple("~" + Format.duration(n.deepMin), "deep", c.sleepDeep),
            Triple("~" + Format.duration(n.remMin), "REM", c.sleepRem),
            Triple("~" + Format.duration(n.lightMin), "light", c.sleepLight),
            // in bed minus asleep, from the same rounded times shown above, so the three tiles add up
            Triple(Format.duration((Format.approxSpanMin(n.onsetUtc, n.wakeUtc) - n.asleepMin).coerceAtLeast(0)), "awake", c.awake),
        )
        val notes = listOfNotNull(d.latencyMin?.let(::latencyLine), upLine(d.up.size)) + n.notes
        if (notes.isNotEmpty()) Text(notes.joinToString("\n"), style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.m))
        HowWeKnow(null,
            "Times" to if (n.source == SleepScorer.Source.RING) "Sleep and wake times come from the ring." else "Sleep and wake times are worked out by Panko from when your hand lay still and your heart slowed.",
            "Stages" to "Read from the time of night and your heart rate, minute by minute. The night's deep and REM totals follow a typical share of sleep, they aren't measured.",
            "Checked" to "Against 38 nights of a Fitbit: 59 % of minutes agree, κ 0.31. The time of night alone reaches 0.29, so read the shape, not the minutes.",
            "Code" to "core/SleepScorer.kt, core/SleepStager.kt")
        if (onFix != null) FixLink(if (corrected) "Your times · change" else "Wrong times? Fix this night", onFix)
    }
}

/** A quiet link under the night: opens Fix this night. */
@Composable
private fun FixLink(text: String, onClick: () -> Unit) = LinkText(text, Modifier.padding(top = Space.xs), onClick)

@Composable
private fun ContributorsCard(d: NightDetail, zone: ZoneId, onWhy: (() -> Unit)? = null) {
    val n = d.night
    PankoCard {
        CardTitle("What makes the score ${d.score.value}", kind = Kind.OURS)
        Text("Each part is scored out of 100; the score is their weighted average.", style = Panko.type.caption, color = Panko.colors.textMuted)
        Spacer(Modifier.height(Space.xs))
        val details = mapOf(
            "Total sleep" to Format.duration(n.asleepMin),
            "Efficiency" to "${n.asleepMin * 100 / Format.approxSpanMin(n.onsetUtc, n.wakeUtc).coerceAtLeast(1)}% of the time in bed",
            // brief stirs are part of any night (a sleep lab sees about twelve); only the long ones count
            "Restfulness" to "${n.longWakeUps} ${if (n.longWakeUps == 1) "wake-up" else "wake-ups"} of ${SleepScorer.LONG_WAKE_MIN} min or more" +
                (n.awakeBouts - n.longWakeUps).let { if (it > 0) ", $it brief" else "" },
            "Timing" to "midpoint ${Format.approxTime((n.onsetUtc + n.wakeUtc) / 2, zone)}",
            "Deep sleep" to "${if (n.asleepMin == 0) 0 else n.deepMin * 100 / n.asleepMin}% of sleep",
        )
        for ((k, v) in n.contributors) {
            Spacer(Modifier.height(Space.m))
            ContributorRow(k, v, details[k] ?: "", Panko.colors.sleep, weightPct = if (k == "Total sleep") 40 else 15)
        }
        if (onWhy != null) LinkText("Why did this change?", onClick = onWhy)
        fun part(k: String) = n.contributors[k] ?: 0
        HowWeKnow("0.40 × ${part("Total sleep")} + 0.15 × (${part("Efficiency")} + ${part("Restfulness")} + ${part("Timing")} + ${part("Deep sleep")}) = ${d.score.value}",
            *listOfNotNull("Weights" to "Our own judgement, not fitted to a study.",
                if (n.source == SleepScorer.Source.RING) null else "Weak spot" to "This night's deep sleep is an estimate from a typical share, so its part says little about you.",
                "Wake-ups" to "From the ring's movement only. On 23 people in a sleep lab (Walch 2019, PhysioNet sleep-accel, a watch on the wrist) the ring's rule found 86 awake minutes a night where the lab saw 31, so Panko trims 2 minutes off each end of an awake stretch: 34. The lab sees about 12 brief wakings a night; only those of ${SleepScorer.LONG_WAKE_MIN} minutes or more count here.",
                "Code" to "core/SleepScorer.kt").toTypedArray())
    }
}

@Composable
private fun HeartDuringSleep(d: NightDetail) {
    val c = Panko.colors
    val n = d.night
    PankoCard {
        CardTitle("Heart while asleep", kind = Kind.MEASURED)
        Spacer(Modifier.height(Space.m))
        StatRow(
            Triple(d.restingHr?.let { "$it" } ?: "–", "resting", c.heart),
            Triple(n.lowestHr?.let { "$it" } ?: "–", "lowest", null),
            Triple(n.averageHr?.let { "$it" } ?: "–", "average", null),
        )
        Text("Resting = the lowest heart rate you held for a few readings in a row.", style = Panko.type.caption, color = c.textMuted,
            modifier = Modifier.padding(top = Space.s))
    }
}

@Composable
private fun WeekCard(state: SleepState) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Last 7 nights")
        Spacer(Modifier.height(Space.s))
        TrendBars(state.week.map { it.asleepMin?.toFloat() }, state.week.map { Format.weekday2(it.date) }, c.sleep,
            target = state.needMin.toFloat(), targetLabel = Format.duration(state.needMin), description = "Time asleep, last seven nights", height = 88.dp)
        val scored = state.week.mapNotNull { it.asleepMin }
        if (scored.isNotEmpty()) Text("Average ${Format.duration(scored.average().roundToInt())} over ${scored.size} ${if (scored.size == 1) "night" else "nights"}",
            style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
    }
}

@Composable
private fun HabitsCard(state: SleepState) {
    val need = Format.duration(state.needMin)
    PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
        CardTitle("Habits", kind = Kind.ESTIMATED)
        Spacer(Modifier.height(Space.s))
        val d = state.debt
        Habit("Sleep debt", d?.let { if (it.minutes < 20) "None" else Format.duration(it.minutes) } ?: "Needs 3 nights",
            d?.let { if (it.nights >= 7) "Below your $need this week" else "Below your $need over ${it.nights} nights" } ?: "How far short of your $need the week fell",
                "The sleep you missed against your $need over the last 7 nights. Recent nights count most, and a night longer than $need " +
                "pays back half of the extra. Nights Panko couldn't score count as nothing, not as zero sleep.")
        Hairline(Modifier.padding(vertical = Space.s))
        val r = state.regularity
        Habit("Regularity", r?.let { "${it.score} / 100" } ?: "Needs 5 nights",
            r?.let { "Bedtime varies ±${it.bedSpreadMin}m, wake ±${it.wakeSpreadMin}m" } ?: "How steady your sleep times are",
                "How much your bedtime and wake time move from night to night over the last two weeks. Within 15 minutes either way " +
                "scores 100; it falls as the bigger of the two spreads grows, reaching 0 at 90 minutes.")
        Hairline(Modifier.padding(vertical = Space.s))
        val b: SleepHabits.BedtimeWindow? = state.bedtime
        Habit("Bedtime window", b?.let { "${Format.clock(it.startMin)}–${Format.clock(it.endMin)}" } ?: "Needs 3 nights",
            b?.let { "To wake rested at your usual ${Format.clock(it.typicalWakeMin)}" } ?: "When to go to bed to wake rested",
            b?.let { w ->
                "Your usual wake-up (${Format.clock(w.typicalWakeMin)}, the middle of the last two weeks), less the $need you need, " +
                "${Format.duration(w.settleMin)} to fall asleep" + (if (w.paybackMin > 0) " and ${Format.duration(w.paybackMin)} toward your sleep debt" else "") +
                (if (w.bankMin > 0) ", ${Format.duration(w.bankMin)} more to bank sleep ahead" else "") +
                ", with 15 minutes either side." })
        Hairline(Modifier.padding(vertical = Space.s))
        val k = state.bodyClock
        Habit("Body clock", k?.lean?.label ?: "Needs ${SleepHabits.BODY_CLOCK_MIN_NIGHTS} nights",
            k?.let { "Middle of your sleep is around ${Format.clock(it.midpointMin)}" } ?: "Whether you lean early or late",
            k?.let { b ->
                "The middle of your sleep over ${b.nights} " + (if (b.freeDays) "weekend mornings, which show your clock best because no alarm sets them" else "nights") +
                ". Before ${Format.clock(SleepHabits.EARLY_BEFORE_MIN)} leans early, after ${Format.clock(SleepHabits.LATE_AFTER_MIN)} leans late. " +
                "It shifts slowly, so a bedtime that fights it is harder to keep." })
    }
}

/** One habit: its value, what it says, and how it is worked out. */
@Composable
private fun Habit(name: String, value: String, says: String, how: String?) {
    val c = Panko.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text(name, style = Panko.type.bodyStrong, color = c.text)
            Text(says, style = Panko.type.label, color = c.text)
        }
        Text(value, style = Panko.type.numberSmall, color = c.text, modifier = Modifier.padding(start = Space.m))
    }
    if (how != null) Text(how, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
}

@Composable
private fun DiscoveriesCard(state: SleepState) {
    val c = Panko.colors
    PankoCard {
        CardTitle("What your tags show")
        Spacer(Modifier.height(Space.s))
        if (state.discoveries.isEmpty()) {
            Text("Nothing clear yet. Tag your days on Today (coffee, alcohol, late workouts). Once a tag has 4 nights with it and 4 without, " +
                "Panko compares them and mentions only differences that are unlikely to be chance.", style = Panko.type.body, color = c.textMuted)
        } else for ((i, entry) in state.discoveries.groupBy { it.tag }.entries.withIndex()) {
            // one entry per tag, however many measures it moved; the strongest decides how sure we are
            val (tag, findings) = entry
            val strongest = findings.maxBy { kotlin.math.abs(it.t) }
            if (i > 0) Hairline(Modifier.padding(vertical = Space.s))
            Column(Modifier.padding(vertical = Space.s)) {
                Text("After “$tag”", style = Panko.type.bodyStrong, color = c.text)
                for (f in findings) Text(f.summary.replaceFirstChar { it.uppercase() }, style = Panko.type.body, color = c.text)
                Text("${strongest.confidence} · ${strongest.taggedNights} nights with it, ${strongest.otherNights} without. " +
                    "A pattern, not proof: other things may explain it.", style = Panko.type.caption, color = c.textMuted,
                    modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}
