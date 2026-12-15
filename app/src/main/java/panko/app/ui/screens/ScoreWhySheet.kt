package panko.app.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.ScoreExplain
import kotlin.math.roundToInt

/**
 * "Why did this change?": each part of a score this morning, against yesterday and against the week before, with
 * the points each change moved the score. [name] is "Ready" or "Sleep".
 */
@Composable
fun ScoreWhySheet(name: String, load: suspend () -> ScoreExplain.Explained?, onDismiss: () -> Unit) {
    val c = Panko.colors
    var e by remember { mutableStateOf<ScoreExplain.Explained?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { e = load(); loading = false }
    PankoSheet(onDismiss) {
        Text("Why did this change?", style = Panko.type.headline, color = c.text)
        Spacer(Modifier.height(Space.s))
        val x = e
        when {
            loading -> Text("Working it out…", style = Panko.type.body, color = c.textMuted)
            x == null -> Text("There's no $name score for this morning yet.", style = Panko.type.body, color = c.textMuted)
            else -> {
                Text(ScoreExplain.sentence(name, x), style = Panko.type.body, color = c.text)
                x.vsUsual?.let { Text("$name ${x.score}: ${ScoreExplain.signed(it)} against your last ${x.usualDays} days.", style = Panko.type.label, color = c.textMuted) }
                Spacer(Modifier.height(Space.l))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CardTitle("Part", Modifier.weight(1f))
                    Text("Now", style = Panko.type.label, color = c.textMuted, modifier = Modifier.weight(0.4f), textAlign = TextAlign.End)
                    Text("Yesterday", style = Panko.type.label, color = c.textMuted, modifier = Modifier.weight(0.75f), textAlign = TextAlign.End)
                    Text("Usual", style = Panko.type.label, color = c.textMuted, modifier = Modifier.weight(0.45f), textAlign = TextAlign.End)
                }
                for (r in x.rows) {
                    Hairline(Modifier.padding(vertical = Space.xs))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.label, style = Panko.type.body, color = c.text)
                            Text("${r.weightPct}% of the score", style = Panko.type.caption, color = c.textMuted)
                        }
                        Text("${r.value}", style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.weight(0.4f), textAlign = TextAlign.End)
                        Text(r.vsYesterday?.let { d -> ScoreExplain.signed(d) + (r.pointsVsYesterday?.roundToInt()?.takeIf { it != 0 }?.let { " (${ScoreExplain.signed(it)} pts)" } ?: "") } ?: "new",
                            style = Panko.type.body, color = tone(r.vsYesterday), modifier = Modifier.weight(0.75f), textAlign = TextAlign.End)
                        Text(r.vsUsual?.let(ScoreExplain::signed) ?: "–", style = Panko.type.body, color = tone(r.vsUsual),
                            modifier = Modifier.weight(0.45f), textAlign = TextAlign.End)
                    }
                }
                Spacer(Modifier.height(Space.l))
                Text("Each part scores 0–100. Its change times its share of the score gives the points it moved $name; " +
                    "usual is the average of the mornings before yesterday and yesterday, up to a week. Parts that came or went " +
                    "(heart-rate variability on nights without rest windows) shift the shares a little.",
                    style = Panko.type.caption, color = c.textMuted, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun tone(d: Int?) = when {
    d == null || kotlin.math.abs(d) < 3 -> Panko.colors.textMuted
    d > 0 -> Panko.colors.good
    else -> Panko.colors.warn
}
