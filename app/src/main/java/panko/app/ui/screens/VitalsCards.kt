package panko.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import panko.app.data.NightDetail
import panko.app.data.RestCard
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.StatRow
import panko.app.ui.theme.Panko
import panko.core.CardioFitness
import panko.core.NightVitals
import panko.core.RestMode
import kotlin.math.abs

internal fun oneDecimal(v: Double) = (Math.round(v * 10) / 10.0).toString()

/** What the ring's rest windows measured through the night: variability, breathing, oxygen, rhythm. */
@Composable
fun NightVitalsCard(d: NightDetail) {
    val c = Panko.colors
    val v = d.vitals ?: return
    PankoCard {
        CardTitle("Night vitals", trailing = "${v.steady} of ${v.windows} readings steady")
        Spacer(Modifier.height(Space.m))
        StatRow(
            Triple(v.hrvMs?.let { "$it" } ?: "–", "variability, ms", c.heart),
            Triple(v.breaths?.let(::oneDecimal) ?: "–", "breaths/min", null),
            Triple(v.oxygen?.let { "$it%" } ?: "–", "oxygen", null),
        )
        val lines = buildList {
            if (v.hrvMs != null && d.usualHrv != null) add(against("Variability", v.hrvMs!! - d.usualHrv, "ms", "${d.usualHrv} ms"))
            if (v.breaths != null && d.usualBreaths != null) add(against("Breathing", v.breaths!! - d.usualBreaths, "a minute", oneDecimal(d.usualBreaths)))
            if (v.oxygen != null) add("Oxygen: lowest ${v.oxygenLow}% in ${v.oxygenReadings} readings" + when (v.oxygenDips) {
                0 -> ", no dips."; 1 -> ", 1 dip of ${NightVitals.DIP_POINTS} points or more."
                else -> ", ${v.oxygenDips} dips of ${NightVitals.DIP_POINTS} points or more." })
            if (v.irregular) add("Rhythm: ${v.irregularWindows} of ${v.steady} readings had irregular beats.")
            else if (v.steady >= NightVitals.MIN_RHYTHM_WINDOWS) add("Rhythm: regular.")
            if (v.hrvMs == null) add("Fewer than ${NightVitals.MIN_WINDOWS} steady readings: not enough for the night's figures.")
        }
        Text(lines.joinToString("\n"), style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
        Text("Two minutes of pulse every ten while you lie still. Each figure is the middle of the night's readings. The oxygen level " +
            "from this sensor can sit several points off; the dips against your own night are the part to watch.",
            style = Panko.type.caption, color = c.textFaint, modifier = Modifier.padding(top = Space.s))
    }
}

private fun against(what: String, diff: Number, unit: String, usual: String): String {
    val d = diff.toDouble()
    val size = if (diff is Int) "${abs(diff)}" else oneDecimal(abs(d))
    return when {
        abs(d) < (if (diff is Int) 2.0 else 0.5) -> "$what: at your usual $usual."
        d > 0 -> "$what: $size $unit above your usual $usual."
        else -> "$what: $size $unit below your usual $usual."
    }
}

/** How long it took to fall asleep, for the night's contributors. */
fun latencyLine(min: Int): String = (if (min < 5) "Under 5 minutes" else "About ${Format.duration(min)}") + " to fall asleep: from your last steps to your heart settling at its sleeping rate."

/** Cardio fitness: the estimate, how it has moved, and what it is made of. */
@Composable
fun CardioCard(r: CardioFitness.Result?) {
    val c = Panko.colors
    PankoCard {
        CardTitle("Cardio fitness", kind = panko.app.ui.components.Kind.ESTIMATED)
        Spacer(Modifier.height(Space.m))
        if (r == null) {
            Text("Appears after ${CardioFitness.MIN_NIGHTS} nights with the ring on in two weeks.", style = Panko.type.body, color = c.textMuted)
            return@PankoCard
        }
        StatRow(
            Triple(oneDecimal(r.vo2), "VO2 max", c.heart),
            Triple(r.change?.let { (if (it > 0) "+" else "") + oneDecimal(it) } ?: "–", "in 4 weeks", null),
            Triple("${r.restingHr}", "heart at rest", null),
        )
        if (r.weekly.size >= 3) {
            Spacer(Modifier.height(Space.s))
            Text("Week by week: " + r.weekly.joinToString(" · ") { oneDecimal(it.second) }, style = Panko.type.label, color = c.text)
        }
        Text("VO2 max in ml per kg a minute, from maximum over resting heart rate (15.3 × ${r.maxHr} / ${r.restingHr}). " +
            (if (r.ageAssumed) "Maximum assumes age ${panko.core.HeartZones.DEFAULT_AGE} until you set yours in Settings, " else "Maximum comes from your age, ") +
            "resting is your sleeping average over ${r.nights} nights. No run is measured, so read the direction more than the number: " +
            "as you get fitter your heart rests slower and this climbs.", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
    }
}

/** Rest mode on Today: the suggestion to start, or the state while it runs. */
@Composable
fun RestModeCard(r: RestCard, setRestMode: (Boolean) -> Unit) {
    val c = Panko.colors
    PankoCard {
        CardTitle(if (r.on) "Rest mode is on" else "Take a rest day?")
        Spacer(Modifier.height(Space.s))
        val text = when {
            !r.on -> "Your body shows strain this morning" + (r.reasons?.let { ": $it." } ?: ".") +
                " Rest mode puts the step goal and move reminders away until you're back to your usual."
            r.advice == RestMode.Advice.SUGGEST_END -> "Your signals are back to your usual this morning. No step goal and no move reminders while it's on."
            else -> "No step goal and no move reminders." + (r.reasons?.let { " Still out of your usual range: $it." } ?: "")
        }
        Text(text, style = Panko.type.body, color = c.textMuted)
        Spacer(Modifier.height(Space.m))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            if (!r.on) PrimaryButton("Start rest mode") { setRestMode(true) }
            else if (r.advice == RestMode.Advice.SUGGEST_END) PrimaryButton("End rest mode") { setRestMode(false) }
            else SecondaryButton("End rest mode") { setRestMode(false) }
        }
    }
}
