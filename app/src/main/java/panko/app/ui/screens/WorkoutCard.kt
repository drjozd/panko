package panko.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import panko.app.ring.LiveRing
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Pill
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.components.StatRow
import panko.app.ui.theme.Panko
import panko.core.Workout
import java.time.Instant
import java.time.ZoneId

/**
 * What the Activity tab's workout card shows. [live] is the workout in progress (or the note the last one left),
 * [history] the saved ones, newest first, [maxHr] the wearer's estimated highest heart rate for the zones.
 */
data class WorkoutUi(
    val live: LiveRing.Workout? = null,
    val connected: Boolean = false,
    val history: List<Workout.Record> = emptyList(),
    val maxHr: Int = 0,
    val start: (Workout.Kind) -> Unit = {},
    val stop: () -> Unit = {},
    /** A watch or chest strap's heart rate right now (Developer › Reference heart rate), shown beside the ring's. */
    val referenceBpm: Int? = null,
    /** Whether continuous reading is on. Null (previews): no switch shown. */
    val continuous: Boolean? = null,
    val setContinuous: (Boolean) -> Unit = {},
)

/** Start a workout, watch it, and see the last few. Experimental: the card says so. */
@Composable
fun WorkoutCard(w: WorkoutUi, zone: ZoneId) {
    val c = Panko.colors
    val run = w.live?.takeIf { it.running && it.kind != Workout.Kind.CONTINUOUS }
    PankoCard {
        CardTitle(if (run != null) run.kind.label else "Workout", trailing = if (run != null) "Running" else "Experimental")
        Spacer(Modifier.height(Space.s))
        if (run != null) {
            var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(run.startUtc) { while (true) { nowMs = System.currentTimeMillis(); delay(1000) } }
            val elapsed = (nowMs / 1000 - run.startUtc).coerceAtLeast(0)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(run.bpm?.toString() ?: "–", style = Panko.type.display, color = if (run.held || run.bpm == null) c.textMuted else c.text)
                Text("  bpm", style = Panko.type.label, color = c.textMuted, modifier = Modifier.padding(bottom = Space.s))
                Spacer(Modifier.weight(1f))
                Text(clock(elapsed), style = Panko.type.number, color = c.text)
            }
            val bpm = run.bpm
            val line = when {
                run.message.isNotEmpty() -> run.message
                run.held -> "Last value I was sure of. Your pulse is hidden by the movement right now."
                bpm != null && w.maxHr > 0 -> "Zone ${Workout.zone(bpm, w.maxHr)} · ${Workout.zoneNames[Workout.zone(bpm, w.maxHr)]}"
                else -> ""
            }
            if (line.isNotEmpty()) Text(line, style = Panko.type.body, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
            // while the method is being proven: the ring's own count beside the phone's
            if (run.ringBpm > 0) Text("The ring's own count: ${run.ringBpm}", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
            if (run.sun) Text("New method: light is reaching the sensor", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
            else run.newBpm?.let { Text("New method: $it" + if (run.newSure) "" else " (not sure)", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs)) }
            w.referenceBpm?.let { Text("Your watch: $it", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs)) }
            Spacer(Modifier.height(Space.m))
            SecondaryButton("Stop", Modifier.fillMaxWidth(), onClick = w.stop)
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                for (k in Workout.Kind.entries.filter { it != Workout.Kind.DAY && it != Workout.Kind.CONTINUOUS }) Pill(k.label, color = if (w.connected) c.onPrimary else c.textMuted,
                    background = if (w.connected) c.primary else c.surfaceRaised, onClick = if (w.connected) ({ w.start(k) }) else null)
            }
            val note = w.live?.message.orEmpty()
            Text(when {
                !w.connected -> "Connect the ring to start one."
                note.isNotEmpty() -> note
                else -> "Tap one to start. The ring's light stays on and Panko stays connected until you stop."
            }, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
        }
        if (run == null) w.continuous?.let { on ->
            val now = w.live?.takeIf { it.running && it.kind == Workout.Kind.CONTINUOUS }
            Spacer(Modifier.height(Space.m))
            Hairline()
            Row(Modifier.padding(top = Space.m), verticalAlignment = Alignment.CenterVertically) {
                Pill(if (on) "Continuous reading: on" else "Continuous reading: off", color = if (on) c.onPrimary else c.textMuted,
                    background = if (on) c.primary else c.surfaceRaised, onClick = { w.setContinuous(!on) })
                Spacer(Modifier.weight(1f))
                if (on && now != null) Text(when {
                    now.sun -> "light on the sensor"
                    now.newBpm != null && now.newSure -> "${now.newBpm} bpm"
                    now.recording -> "looking…"
                    else -> "waiting for the ring"
                }, style = Panko.type.label, color = c.textMuted)
            }
            Text(if (on) "Outside your night hours the ring's green light stays on and Panko follows your heart rate all the time, in place of a reading " +
                "every few minutes. It uses about 6 to 8 % of the ring's battery an hour, so a full charge lasts 12 to 16 hours of it. " +
                "Expect gaps while you move a lot or when sunlight reaches the sensor, and the phone has to stay in reach of the ring."
                else "Turn this on to follow your heart rate all day instead of a reading every few minutes. It costs about 6 to 8 % of the ring's battery an hour.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.s))
        }
        for ((i, r) in w.history.filter { it.kind != Workout.Kind.CONTINUOUS }.take(3).withIndex()) {
            if (i == 0) Spacer(Modifier.height(Space.s))
            Hairline()
            val s = r.summary
            Column(Modifier.padding(vertical = Space.m)) {
                val start = Instant.ofEpochSecond(r.startUtc).atZone(zone)
                Text("${r.kind.label} · ${Format.shortDate(start.toLocalDate())} ${Format.time(r.startUtc, zone)}", style = Panko.type.bodyStrong, color = c.text)
                Spacer(Modifier.height(Space.s))
                StatRow(
                    Triple(Format.duration((r.seconds + 30) / 60), "Time", null),
                    Triple(s.avg?.toString() ?: "–", "Average", null),
                    Triple(s.max?.toString() ?: "–", "Highest", null),
                )
                if (s.avg != null && s.covered < 0.5f) Text("A pulse was found for ${(s.covered * 100).toInt()} % of this one.",
                    style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
            }
        }
    }
}

private fun clock(seconds: Long): String =
    if (seconds >= 3600) "%d:%02d:%02d".format(seconds / 3600, seconds / 60 % 60, seconds % 60) else "%d:%02d".format(seconds / 60, seconds % 60)
