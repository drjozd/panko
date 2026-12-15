package panko.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import panko.app.data.CaffeineState
import panko.app.data.UserSettings
import panko.app.ui.Format
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Pill
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.Caffeine
import java.time.ZoneId

/** Tonight's caffeine: the last time for one more drink, and what's in you now and at bedtime. Compact, for Sleep. */
@Composable
fun CaffeineCard(s: CaffeineState, zone: ZoneId, nowUtc: Long) {
    val c = Panko.colors
    val p = s.plan
    PankoCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Caffeine", style = Panko.type.label, color = c.textMuted)
                val cutoff = p.cutoffUtc
                Text(when {
                    p.overAlready -> "No more today"
                    cutoff == null -> "No more today"
                    cutoff <= nowUtc -> "Past today's cut-off"
                    cutoff >= p.bedtimeUtc -> "Fine until bedtime"
                    else -> "Last caffeine by ${Format.time(cutoff, zone)}"
                }, style = Panko.type.bodyStrong, color = if (p.overAlready || (cutoff != null && cutoff <= nowUtc)) c.warn else c.text)
                Text("${p.nowMg} mg now · about ${p.bedtimeMg} mg at bedtime ${Format.time(p.bedtimeUtc, zone)}",
                    style = Panko.type.caption, color = c.textMuted)
            }
            Text("${s.drinksToday}", style = Panko.type.numberSmall, color = c.text)
            Spacer(Modifier.width(Space.xs))
            Text(if (s.drinksToday == 1) "drink\ntoday" else "drinks\ntoday", style = Panko.type.caption, color = c.textMuted)
        }
        Text("An estimate: each drink halves every ${s.halfLifeH} hours, and the cut-off keeps one more ${p.drinkMg} mg drink " +
            "under ${Caffeine.BEDTIME_LIMIT_MG.toInt()} mg by " + (if (s.bedtimeFromWindow) "your bedtime window." else "the night start in Settings."),
            style = Panko.type.caption, color = c.textFaint, modifier = Modifier.padding(top = Space.s))
    }
}

/** The quick drink buttons for the tag sheet: each adds a tag and its caffeine. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun CaffeineButtons(mg: (Caffeine.Drink) -> Int, onAdd: (Caffeine.Drink) -> Unit) {
    Text("Caffeine", style = Panko.type.label, color = Panko.colors.textMuted, modifier = Modifier.padding(bottom = Space.xs))
    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        for (d in Caffeine.Drink.entries) TagChip("${d.label} · ${mg(d)} mg", selected = false, icon = panko.app.R.drawable.ic_add) { onAdd(d) }
    }
    Spacer(Modifier.height(Space.m))
}

/** Settings › Caffeine: how fast you clear it, and the size of each quick drink. */
@Composable
fun CaffeineSheet(u: UserSettings, setHalfLife: (Int) -> Unit, setMg: (Caffeine.Drink, Int) -> Unit, onDismiss: () -> Unit) {
    val c = Panko.colors
    DetailsSheet("Caffeine", onDismiss) {
        PankoCard {
            Text("Half-life", style = Panko.type.bodyStrong, color = c.text)
            Text("How long your body takes to clear half of it: about 5 hours for most people, 3 to 8 between people. " +
                "Shorter if you smoke, longer in pregnancy or with some medicines.", style = Panko.type.caption, color = c.textMuted)
            Spacer(Modifier.height(Space.s))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                for (h in Caffeine.MIN_HALF_LIFE_H..Caffeine.MAX_HALF_LIFE_H)
                    TagChip("$h h", selected = h == u.caffeineHalfLifeH) { setHalfLife(h) }
            }
        }
        PankoCard {
            Text("Drink sizes", style = Panko.type.bodyStrong, color = c.text)
            Text("Used for the quick buttons on the tag sheet. A mug of filter coffee is often 120–150 mg, an espresso about 65.",
                style = Panko.type.caption, color = c.textMuted)
            Caffeine.Drink.entries.forEachIndexed { i, d ->
                if (i > 0) Hairline()
                val mg = u.caffeineMg(d)
                Row(Modifier.fillMaxWidth().padding(vertical = Space.s), verticalAlignment = Alignment.CenterVertically) {
                    Text(d.label, style = Panko.type.body, color = c.text, modifier = Modifier.weight(1f))
                    Pill("−", color = c.text, onClick = { setMg(d, mg - 5) })
                    Text("$mg mg", style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.padding(horizontal = Space.s))
                    Pill("+", color = c.text, onClick = { setMg(d, mg + 5) })
                }
            }
        }
    }
}

/** Sleep › More about this night: phone screen minutes in the hour before sleep, night by night, with last night's figures. */
@Composable
fun ScreenTimeCard(w: panko.app.data.ScreenWeek) {
    val c = Panko.colors
    PankoCard {
        panko.app.ui.components.CardTitle("Screen before sleep", trailing = "Phone only")
        Spacer(Modifier.height(Space.s))
        val last = w.last
        Text(if (last == null) "Nothing recorded for this night." else
            "${last.beforeMin} min in the hour before you fell asleep · ${last.afterMin} min in the half hour after waking.",
            style = Panko.type.body, color = c.text)
        Spacer(Modifier.height(Space.s))
        panko.app.ui.components.TrendBars(w.nights.map { it?.beforeMin?.toFloat() }, w.dates.map { Format.weekday2(it) }, c.sleep,
            target = panko.core.ScreenTime.LATE_MIN.toFloat(), targetLabel = "${panko.core.ScreenTime.LATE_MIN} min",
            description = "Screen minutes in the hour before sleep, last seven nights", height = 88.dp)
        Text("Nights with ${panko.core.ScreenTime.LATE_MIN} minutes or more are tagged “${panko.core.ScreenTime.LATE_TAG}”, so " +
            "“What your tags show” can compare them with the rest. Glasses and other screens only count when they keep the phone's screen on.",
            style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
    }
}
