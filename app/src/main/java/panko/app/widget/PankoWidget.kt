package panko.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import panko.app.MainActivity
import panko.app.PankoApp
import panko.app.data.ScreenInputs
import panko.app.ring.RingService
import panko.app.data.ReadingKind
import panko.app.data.ReadyCard
import panko.app.data.SleepCard
import panko.app.ui.Format
import panko.app.ui.theme.DarkPanko
import panko.app.ui.theme.LightPanko
import java.time.ZoneId

/** Home-screen widget: Ready, last night, steps, ring battery and the morning brief's verdict at a glance. Tapping it opens Panko. */
class PankoWidget : GlanceAppWidget() {

    data class Snapshot(val ready: String, val readyNote: String, val sleep: String, val sleepNote: String,
                        val steps: String, val stepsNote: String, val battery: String,
                        /** The morning brief's one-line verdict ([panko.core.MorningBrief.verdict]); empty before last night is in. */
                        val verdict: String = "")

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val s = withContext(Dispatchers.IO) { snapshot(context) }
        provideContent { Content(s) }
    }

    private fun snapshot(context: Context): Snapshot {
        val app = context.applicationContext as PankoApp
        val now = System.currentTimeMillis() / 1000
        // the app's own engine: nights already scored for the screens aren't scored again for the widget
        val t = app.screenEngine().compute(ScreenInputs(app.prefs.settings(), dataVersion = RingService.live.value.dataVersion, storeVersion = app.storeVersion.value), now).today
            ?: return Snapshot("–", "", "–", "", "–", "", "Ring")
        val ready = when (val r = t.ready) {
            is ReadyCard.Ready -> r.score.value.toString() to r.score.verdict
            is ReadyCard.Calibrating -> (r.score?.value?.toString() ?: "–") to "learning"
            is ReadyCard.Unavailable -> "–" to "no night"
        }
        val sleep = when (val n = t.sleep) {
            is SleepCard.Night -> Format.duration(n.asleepMin) to "score ${n.score.value}"
            is SleepCard.None -> "–" to "no night"
        }
        val battery = app.db.latest(ReadingKind.BATTERY)?.let { "Ring ${it.v1}%" } ?: "Ring"
        val readyScore = (t.ready as? ReadyCard.Ready)?.score?.value ?: (t.ready as? ReadyCard.Calibrating)?.score?.value
        val verdict = (t.sleep as? SleepCard.Night)?.let { n ->
            panko.core.MorningBrief.verdict(readyScore, t.ready !is ReadyCard.Ready, n.score.value,
                strain = t.rest?.advice == panko.core.RestMode.Advice.SUGGEST_START)
        } ?: ""
        return Snapshot(ready.first, ready.second, sleep.first, sleep.second, Format.steps(t.activity.steps),
            "of ${Format.steps(t.activity.goal)}", battery, verdict)
    }

    @Composable
    private fun Content(s: Snapshot) {
        val bg = ColorProvider(day = LightPanko.surface, night = DarkPanko.surface)
        val text = ColorProvider(day = LightPanko.text, night = DarkPanko.text)
        val muted = ColorProvider(day = LightPanko.textMuted, night = DarkPanko.textMuted)
        Column(GlanceModifier.fillMaxSize().background(bg).cornerRadius(24.dp).padding(16.dp).clickable(actionStartActivity<MainActivity>())) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Panko", style = TextStyle(color = muted, fontSize = 12.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.defaultWeight())
                Text(s.battery, style = TextStyle(color = muted, fontSize = 12.sp))
            }
            Spacer(GlanceModifier.height(10.dp))
            Row(GlanceModifier.fillMaxWidth()) {
                Metric("Ready", s.ready, s.readyNote, ColorProvider(LightPanko.ready, DarkPanko.ready), text, muted, GlanceModifier.defaultWeight())
                Metric("Sleep", s.sleep, s.sleepNote, ColorProvider(LightPanko.sleep, DarkPanko.sleep), text, muted, GlanceModifier.defaultWeight())
                Metric("Steps", s.steps, s.stepsNote, ColorProvider(LightPanko.accent, DarkPanko.accent), text, muted, GlanceModifier.defaultWeight())
            }
            if (s.verdict.isNotEmpty()) {
                Spacer(GlanceModifier.height(6.dp))
                Text(s.verdict, style = TextStyle(color = muted, fontSize = 11.sp), maxLines = 1)
            }
        }
    }

    @Composable
    private fun Metric(label: String, value: String, note: String, accent: androidx.glance.unit.ColorProvider,
                       text: androidx.glance.unit.ColorProvider, muted: androidx.glance.unit.ColorProvider, modifier: GlanceModifier) {
        Column(modifier) {
            Text(label, style = TextStyle(color = accent, fontSize = 12.sp, fontWeight = FontWeight.Medium))
            Text(value, style = TextStyle(color = text, fontSize = 22.sp, fontWeight = FontWeight.Bold))
            Text(note, style = TextStyle(color = muted, fontSize = 11.sp), maxLines = 1)
        }
    }

    companion object {
        /** Re-renders every placed widget; cheap, safe to call after each sync. */
        suspend fun refresh(context: Context) = PankoWidget().updateAll(context)
    }
}

class PankoWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = PankoWidget()
}

