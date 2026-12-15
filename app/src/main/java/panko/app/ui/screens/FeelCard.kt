package panko.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import panko.app.data.FeelState
import panko.app.ui.components.CardTitle
import panko.app.ui.components.InfoDialog
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Pill
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.ReadinessTuning
import kotlin.math.roundToInt

/** The 1–5 answers, worst first. */
private val FEELS = listOf("Awful", "Low", "OK", "Good", "Great")

/**
 * "How do you feel?": one tap each morning, 1 (awful) to 5 (great). After [ReadinessTuning.MIN_ANSWERS] answers
 * Ready's weights are tuned to agree with you more often, within bounds; the line under the buttons says how far
 * that has got, and the tuning can be reset.
 */
@Composable
fun FeelCard(state: FeelState, onFeel: (Int) -> Unit, onReset: () -> Unit) {
    val c = Panko.colors
    var explain by remember { mutableStateOf(false) }
    PankoCard {
        CardTitle("How do you feel?", trailing = state.today?.let { FEELS[it - 1] })
        Spacer(Modifier.height(Space.s))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            for (v in 1..5) Pill("$v", color = if (state.today == v) c.onPrimary else c.text,
                background = if (state.today == v) c.primary else c.surfaceRaised, onClick = { onFeel(v) })
        }
        Spacer(Modifier.height(Space.xs))
        Text(feelLine(state), style = Panko.type.caption, color = c.textMuted,
            modifier = Modifier.clickableText { explain = true })
        if (state.tuning?.changed == true) Text("Reset to plain Ready", style = Panko.type.label, color = c.primary,
            modifier = Modifier.clickableText(onReset))
    }
    if (explain) InfoDialog("How do you feel?", "1 is awful, 5 is great. Once ${ReadinessTuning.MIN_ANSWERS} mornings have an answer, " +
        "Panko checks how often Ready told the same story (under ${ReadinessTuning.LOW_BELOW} on a 1–2 morning, ${ReadinessTuning.HIGH_FROM} or " +
        "more on a 4–5) and tries giving each part of Ready up to 30% more or less weight, and the score up to " +
        "${ReadinessTuning.MAX_BIAS} points either way. It keeps the change only if Ready then agrees with you clearly more often. " +
        "Meds, a CPAP or a cold can make a number read worse than you feel; this lets Ready learn that. Reset any time.") { explain = false }
}

private fun pct(v: Double) = "${(v * 100).roundToInt()}%"

private fun feelLine(s: FeelState): String {
    val t = s.tuning
    return when {
        t == null -> "Ready learns from your answers: ${s.answers} of ${ReadinessTuning.MIN_ANSWERS} so far. How it works"
        t.changed -> "Tuned to you: Ready matches how you feel on ${pct(t.agreementAfter)} of ${t.answers} mornings (${pct(t.agreementBefore)} before)"
        else -> "Ready already matches how you feel on ${pct(t.agreementBefore)} of ${t.answers} mornings: left as it is"
    }
}

private fun Modifier.clickableText(onClick: () -> Unit): Modifier =
    this.clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick).padding(vertical = Space.xs)
