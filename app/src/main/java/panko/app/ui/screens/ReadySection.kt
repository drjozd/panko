package panko.app.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import panko.app.data.ReadyCard
import panko.app.ui.components.CardTitle
import panko.app.ui.components.ContributorRow
import panko.app.ui.components.HowWeKnow
import panko.app.ui.components.Kind
import panko.app.ui.components.LinkText
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.Readiness
import panko.core.ReadinessTuning
import kotlin.math.abs
import kotlin.math.roundToInt

/** How Ready was worked out, part by part, with the sum and what it can't see. */
@Composable
fun ReadySection(card: ReadyCard, tuning: ReadinessTuning.Tuning? = null, onWhy: (() -> Unit)? = null, onResetTuning: () -> Unit = {}) {
    val c = Panko.colors
    PankoCard {
        CardTitle("What makes Ready", kind = Kind.OURS)
        val value = when (card) { is ReadyCard.Ready -> card.score.value; is ReadyCard.Calibrating -> card.score?.value; is ReadyCard.Unavailable -> null }
        Row(Modifier.padding(top = Space.xs), verticalAlignment = Alignment.Bottom) {
            Text(value?.toString() ?: "–", style = Panko.type.display, color = c.text)
            Spacer(Modifier.width(Space.s))
            Text(when (card) {
                is ReadyCard.Ready -> card.score.verdict
                is ReadyCard.Calibrating -> "Learning your baseline: ${card.nightsToGo} more ${if (card.nightsToGo == 1) "night" else "nights"}"
                is ReadyCard.Unavailable -> card.reason
            }, style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(bottom = 8.dp))
        }
        val result = (card as? ReadyCard.Ready)?.result
        val tuned = tuning?.takeIf { it.changed }
        fun weight(p: Readiness.Part) = tuned?.weight(p) ?: p.weight
        if (result != null) {
            val total = result.contributors.sumOf { weight(it.part) }
            for (k in result.contributors) {
                Spacer(Modifier.height(Space.m))
                ContributorRow(k.part.label, k.value, k.detail, c.ready, weightPct = (weight(k.part) / total * 100).roundToInt())
            }
            if (tuned != null) {
                Text("Tuned to you: from ${tuned.answers} answers to \"How do you feel?\", Ready now matches you on " +
                    "${(tuned.agreementAfter * 100).roundToInt()}% of those mornings (${(tuned.agreementBefore * 100).roundToInt()}% before)" +
                    (if (tuned.bias != 0) ", and leans ${if (tuned.bias > 0) "+" else "−"}${abs(tuned.bias)} points" else "") + ".",
                    style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.m))
                LinkText("Reset to plain Ready", onClick = onResetTuning)
            }
            if (onWhy != null) LinkText("Why did this change?", onClick = onWhy)
        }
        HowWeKnow(result?.let { r -> readyFormula(r.contributors, ::weight, tuned?.bias ?: 0, card.score.value) },
            "Compares" to "This morning with your own normal: resting heart rate and variability with your last 30 nights, sleep owed this week, yesterday's activity, and how regular your sleep is.",
            "Weights" to "Our own judgement, not fitted to a study. They shift a little towards you once ${ReadinessTuning.MIN_ANSWERS} mornings have an answer to \"How do you feel?\".",
            "Can't see" to "Illness, stress at work, how you feel. Treat it as a nudge, not a verdict.",
            "Code" to "core/Readiness.kt")
    }
}

/** "(0.30 × 100 + 0.30 × 85 + …) ÷ 1.20 = 91", with exactly the parts and weights that were used. */
internal fun readyFormula(parts: List<Readiness.Contributor>, weight: (Readiness.Part) -> Double, bias: Int, score: Int): String =
    parts.joinToString(" + ", "(", ")") { "%.2f × %d".format(weight(it.part), it.value) } + " ÷ %.2f".format(parts.sumOf { weight(it.part) }) +
        (if (bias != 0) " ${if (bias > 0) "+" else "−"} ${abs(bias)}" else "") + " = $score"
