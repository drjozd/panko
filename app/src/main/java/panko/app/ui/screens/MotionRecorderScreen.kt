package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import panko.app.data.MotionStore
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PageHeader
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko
import panko.core.FlickTuner
import panko.core.MotionClip
import panko.core.MotionLabel
import panko.core.MotionTake
import panko.core.Vec3

/** Takes of each move to aim for. */
const val TAKES_PER_MOVE = 20
private const val COUNT_MS = 650L
/** How long to keep recording after "Now": the 1.5 s window is cut out of this around the move. */
private const val CAPTURE_MS = 2_000L

/**
 * Gestures › Spells › Record moves. Records labelled takes of each move (flicks, the wrist snap, the shake, and the
 * knocks and poses gestures already use) from the ring's 50 Hz stream: a countdown, "Now", and 1.5 s kept around the
 * move ([MotionClip.window]). Takes stay on the phone ([MotionStore]); redo or delete them here, export all as one CSV.
 * "Fit to my takes" runs [FlickTuner] and shows how often the detector gets each move right; spells use that.
 *
 * While it's open the ring streams 50 readings a second and gestures and knocks run nothing ([onKeepAlive] keeps that
 * on: it's called on every take).
 */
@Composable
fun MotionRecorderScreen(samples: Flow<Vec3>, store: MotionStore, connected: Boolean, fit: FlickTuner.Fit?,
                         onKeepAlive: () -> Unit, onSaveFit: (FlickTuner.Fit) -> Unit, onExport: () -> Unit, onBack: () -> Unit) {
    val c = Panko.colors
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    var label by remember { mutableStateOf(MotionLabel.FLICK_UP) }
    val counts = remember { mutableStateMapOf<MotionLabel, Int>() }
    var status by remember { mutableStateOf("Pick a move, then Record. Panko counts down, says Now, and keeps 1.5 s around your move.") }
    var big by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var keepGoing by remember { mutableStateOf(true) }
    var lastId by remember { mutableStateOf(0L) }
    var fitting by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf(fit) }
    var confirmDelete by remember { mutableStateOf(false) }
    // every reading as it arrives; a take reads from the index where it started
    val buffer = remember { ArrayList<Vec3>() }
    var received by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) { counts.putAll(withContext(Dispatchers.IO) { store.counts() }) }
    LaunchedEffect(samples) {
        samples.collect { a ->
            buffer.add(a)
            // keep a few seconds when idle; a take in progress needs everything since its countdown
            if (job?.isActive != true && buffer.size > 500) buffer.subList(0, buffer.size - 250).clear()
            received++
        }
    }

    fun record() {
        job?.cancel()
        confirmDelete = false
        job = scope.launch {
            while (true) {
                onKeepAlive()
                for (n in 3 downTo 1) { big = "$n"; status = "${label.title}: get ready"; delay(COUNT_MS) }
                val start = buffer.size
                val goAt = android.os.SystemClock.elapsedRealtime()
                val pre = (MotionClip.PRE_MS * 50 / 1000).toInt()
                val from = (start - pre).coerceAtLeast(0)
                big = "Now"; status = label.how
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                delay(CAPTURE_MS)
                val got = buffer.subList(from.coerceAtMost(buffer.size), buffer.size).toList()
                val after = buffer.size - start
                val secs = (android.os.SystemClock.elapsedRealtime() - goAt) / 1000.0
                val measured = if (secs > 0) after / secs else 0.0
                val hz = when { measured in 35.0..70.0 -> 50; measured in 12.0..28.0 -> 20; else -> measured.toInt() }
                if (after < 10 || hz <= 0) {
                    big = ""; status = if (connected) "No readings came from the ring. Try again; if it keeps happening, reconnect the ring." else "Connect the ring first."
                    break
                }
                val take = MotionTake(label, hz, MotionClip.window(got, start - from, hz), System.currentTimeMillis())
                lastId = withContext(Dispatchers.IO) { store.add(take) }
                val n = (counts[label] ?: 0) + 1
                counts[label] = n
                big = "✓"
                status = "Saved take $n of $TAKES_PER_MOVE" + if (hz != 50) " ($hz readings a second: the ring's firmware may not do 50)" else ""
                if (!keepGoing || n >= TAKES_PER_MOVE) break
                delay(900)
            }
            if (big == "✓") big = ""
        }
    }

    Column(Modifier.fillMaxSize().background(c.background).verticalScroll(rememberScrollState()).padding(Space.gutter),
        verticalArrangement = Arrangement.spacedBy(Space.m)) {
        PageHeader("Record moves", { job?.cancel(); onBack() })
        PankoCard {
            CardTitle(label.title, trailing = "${counts[label] ?: 0} of $TAKES_PER_MOVE")
            Text(label.how, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
            Text(big.ifEmpty { " " }, style = Panko.type.headline, color = if (big == "Now") c.primary else c.text,
                textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = Space.m))
            Text(status, style = Panko.type.label, color = c.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(Space.m))
            if (job?.isActive == true) SecondaryButton("Stop", Modifier.fillMaxWidth()) { job?.cancel(); big = ""; status = "Stopped" }
            else PrimaryButton("Record", Modifier.fillMaxWidth(), enabled = connected) { record() }
            Spacer(Modifier.height(Space.s))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                SecondaryButton("Redo last", Modifier.weight(1f), enabled = lastId > 0 && job?.isActive != true) {
                    val id = lastId; lastId = 0
                    scope.launch {
                        withContext(Dispatchers.IO) { store.delete(id) }
                        counts[label] = ((counts[label] ?: 1) - 1).coerceAtLeast(0)
                        record()
                    }
                }
                SecondaryButton(if (confirmDelete) "Tap again to delete" else "Delete this move's takes", Modifier.weight(1f),
                    tint = if (confirmDelete) c.bad else c.text, enabled = (counts[label] ?: 0) > 0 && job?.isActive != true) {
                    if (!confirmDelete) { confirmDelete = true; return@SecondaryButton }
                    confirmDelete = false
                    val l = label
                    scope.launch { withContext(Dispatchers.IO) { store.deleteLabel(l) }; counts[l] = 0; lastId = 0; status = "Deleted the takes of ${l.title.lowercase()}" }
                }
            }
            SwitchRow("Keep going", keepGoing, "Start the next take by itself until there are $TAKES_PER_MOVE", onChange = { keepGoing = it })
            if (!connected) Text("Connect the ring to record.", style = Panko.type.caption, color = c.warn)
            Text("${if (received > 0) "Readings are coming in" else "No readings yet"}. The ring streams 50 a second while this page is open; gestures and knocks do nothing meanwhile.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        }
        PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            CardTitle("Moves", Modifier.padding(top = Space.s))
            Text("Flicks, the snap and the shake are what spells are made of. Knocks and poses are recorded too, to check they aren't taken for one.",
                style = Panko.type.caption, color = c.textMuted)
            MotionLabel.values().forEachIndexed { i, l ->
                if (i > 0) Hairline()
                val stats = shown?.stats?.get(l)
                val acc = stats?.let { " · " + FlickTuner.pct(it.accuracy) } ?: ""
                SettingRow((if (l == label) "● " else "") + l.title, "${counts[l] ?: 0}/$TAKES_PER_MOVE$acc",
                    stats?.summary()?.let { "Last fit: $it" }, chevron = false) { if (job?.isActive != true) { label = l; confirmDelete = false } }
            }
        }
        PankoCard {
            CardTitle("How well flicks are recognised")
            Text("Fits the flick detector to your takes and counts how often it gets each move right (an estimate from these takes). " +
                "A spell can be switched on once each move in it is right at least 90 % of the time, from ${FlickTuner.MIN_TAKES} takes or more.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs, bottom = Space.s))
            shown?.let { f ->
                Text("Right: ${f.correct} of ${f.takes} takes", style = Panko.type.bodyStrong, color = c.text)
                val ready = MotionLabel.dynamicLabels.filter { f.ready(it) }
                Text(if (ready.isEmpty()) "No move is ready for spells yet." else "Ready for spells: " + ready.joinToString { it.title.lowercase() },
                    style = Panko.type.caption, color = c.textMuted)
                Text("Thresholds: move ${"%.1f".format(f.config.aMin)} g, sharpness ${f.config.jMin}, cleanness ${f.config.dom}×, snap ${"%.1f".format(f.config.snapG)} g",
                    style = Panko.type.caption, color = c.textFaint)
                Spacer(Modifier.height(Space.s))
            }
            PrimaryButton(if (fitting) "Fitting…" else "Fit to my takes", Modifier.fillMaxWidth(), enabled = !fitting && job?.isActive != true) {
                fitting = true
                scope.launch {
                    val f = withContext(Dispatchers.Default) { FlickTuner.fit(withContext(Dispatchers.IO) { store.all() }) }
                    fitting = false
                    if (f == null) status = "Record some flicks, snaps or shakes first." else { shown = f; onSaveFit(f) }
                }
            }
            Spacer(Modifier.height(Space.s))
            SecondaryButton("Export all takes (CSV)", Modifier.fillMaxWidth(), enabled = counts.values.sum() > 0, onClick = onExport)
        }
    }
}
