package panko.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import panko.app.R
import panko.app.ring.GestureOverride
import panko.app.ui.components.CardTitle
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PankoIcon
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.ProgressBar
import panko.app.ui.components.RoundIconButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.core.GestureTuner
import panko.core.PoseEngine
import panko.core.Vec3

/** One step of practice: a number of tries of one kind. */
private sealed class Drill(val title: String, val how: String, val tries: Int) {
    object Knocks : Drill("Knock", "Knock the ring on a table or with your thumb, one knock at a time, with your hand at rest.", 5)
    object Doubles : Drill("Double knock", "Two quick knocks, then a pause. Do it the way that feels natural.", 5)
    class Pose(val pose: PoseEngine.Pose) : Drill(PoseNames.of(pose), "From rest, ${PoseNames.of(pose).lowercase()} and hold it until the dot turns green, then back to rest.", 2)
}

private val DRILLS: List<Drill> = listOf(Drill.Knocks, Drill.Doubles) +
    listOf(PoseEngine.Pose.LEFT, PoseEngine.Pose.RIGHT, PoseEngine.Pose.UP, PoseEngine.Pose.DOWN, PoseEngine.Pose.START).map { Drill.Pose(it) }

/** How long a pose try may take, and how long to keep watching after it lands (to see how long you held it). */
private const val POSE_TRY_MS = 4_500L
private const val POSE_AFTER_HIT_MS = 1_200L
/** A first knock with no second one within this is a missed double. */
private const val DOUBLE_GIVE_UP_MS = 1_500L

/**
 * Practice (Gestures › Tuning): asks for knocks, double knocks and each pose, shows hit or miss as you go, then
 * proposes "Tilt needed", "Hold time" and the double-knock window fitted to your tries ([GestureTuner]). Nothing
 * changes until you accept. While it's open the ring streams (as in calibration) and knocks are taken by practice
 * only, so they run nothing.
 */
@Composable
fun TrainerScreen(samples: Flow<Vec3>, calibration: Map<PoseEngine.Pose, Vec3>, current: GestureTuner.Settings,
                  onAccept: (GestureTuner.Settings) -> Unit, onClose: () -> Unit) {
    val c = Panko.colors
    val knocks = remember { MutableSharedFlow<Long>(extraBufferCapacity = 16) }
    DisposableEffect(Unit) {
        GestureOverride.push("trainer", 10) { knocks.tryEmit(android.os.SystemClock.elapsedRealtime()); true }
        onDispose { GestureOverride.pop("trainer") }
    }
    val engine = remember {
        val set = current   // (inside apply, "current" would be the engine's pose)
        PoseEngine(calibration).apply {
            enterFrac = set.enterPct / 100.0; stayFrac = (set.enterPct - 10).coerceAtLeast(10) / 100.0; settleMs = set.settleMs.toLong()
            startHoldToggles = false   // holding palm up must not re-align the poses mid-practice
        }
    }
    var drill by remember { mutableIntStateOf(0) }
    val marks = remember { mutableStateListOf<Boolean>() }
    var note by remember { mutableStateOf<String?>(null) }
    // what the fit gets
    val rest = remember { mutableListOf<Vec3>() }
    val gaps = remember { mutableListOf<Long>() }
    val tries = remember { mutableListOf<GestureTuner.PoseTry>() }
    var proposal by remember { mutableStateOf<GestureTuner.Proposal?>(null) }
    // a pose try in progress
    var reachNow by remember { mutableFloatStateOf(0f) }
    var atRest by remember { mutableStateOf(true) }
    var tryStart by remember { mutableStateOf(-1L) }
    var hitAt by remember { mutableStateOf(-1L) }
    val trySamples = remember { mutableListOf<Pair<Long, Double>>() }
    var pendingFirst by remember { mutableStateOf(-1L) }
    var aligned by remember { mutableStateOf(false) }

    fun next() {
        note = null; marks.clear(); pendingFirst = -1; tryStart = -1; hitAt = -1
        if (drill < DRILLS.lastIndex) drill++
        else proposal = GestureTuner.propose(current, tries.toList(), GestureTuner.restReach(engine.session, rest.toList()), gaps.toList())
    }
    fun mark(hit: Boolean) { marks.add(hit); if (marks.size >= DRILLS[drill].tries) next() }

    // knocks: counted in the knock drills, ignored (but taken, so they run nothing) in the pose drills
    LaunchedEffect(Unit) {
        knocks.collect { t ->
            if (proposal != null) return@collect
            when (DRILLS[drill]) {
                Drill.Knocks -> { note = null; mark(true) }
                Drill.Doubles -> {
                    if (pendingFirst >= 0 && t - pendingFirst <= DOUBLE_GIVE_UP_MS) {
                        val gap = t - pendingFirst; pendingFirst = -1; gaps += gap
                        note = if (gap <= current.doubleKnockMs) "Double: ${gap} ms apart" else "${gap} ms apart: slower than the window now (${current.doubleKnockMs} ms)"
                        mark(gap <= current.doubleKnockMs)
                    } else pendingFirst = t
                }
                else -> {}
            }
        }
    }
    // a first knock left alone is a missed double
    LaunchedEffect(drill) {
        while (true) {
            delay(200)
            val now = android.os.SystemClock.elapsedRealtime()
            if (DRILLS.getOrNull(drill) == Drill.Doubles && pendingFirst >= 0 && now - pendingFirst > DOUBLE_GIVE_UP_MS) {
                pendingFirst = -1; note = "Only one knock heard"; mark(false)
            }
            val d = DRILLS.getOrNull(drill)
            if (d is Drill.Pose && tryStart >= 0 && proposal == null) {
                val elapsed = now - tryStart
                if (hitAt >= 0 && now - hitAt >= POSE_AFTER_HIT_MS || hitAt < 0 && elapsed >= POSE_TRY_MS) {
                    val hit = hitAt >= 0
                    tries += GestureTuner.PoseTry(d.pose, trySamples.toList(), hit)
                    note = if (hit) "Got it" else "Not reached in time"
                    tryStart = -1; hitAt = -1
                    mark(hit)
                }
            }
        }
    }
    // the hand, live
    LaunchedEffect(samples) {
        samples.collect { a ->
            val now = android.os.SystemClock.elapsedRealtime()
            val d = DRILLS.getOrNull(drill)
            if (d == Drill.Knocks || d == Drill.Doubles) {
                // the hand at rest between knocks: how far it drifts sets the floor for "Tilt needed"
                if (a.norm() in 0.8..1.2 && engine.classify(a) == PoseEngine.Pose.NEUTRAL) rest += a
                return@collect
            }
            if (d !is Drill.Pose || proposal != null) return@collect
            // line the poses up with how the ring sits now, once, from the hand at rest
            if (!aligned && rest.size >= 3) { engine.startFromRest(rest.takeLast(20).reduce { x, y -> x + y } * (1.0 / rest.takeLast(20).size)); engine.setInput(false); aligned = true }
            val r = GestureTuner.reach(engine.session, a, d.pose)
            reachNow = r.toFloat()
            engine.onSample(a, now)
            if (tryStart < 0) {
                // a new try starts once you're back at rest
                atRest = engine.current == PoseEngine.Pose.NEUTRAL || r < 0.15
                if (atRest) { tryStart = now; trySamples.clear(); note = null }
                return@collect
            }
            trySamples += (now - tryStart) to r
            if (hitAt < 0 && engine.current == d.pose) hitAt = now
        }
    }

    Column(Modifier.fillMaxSize().background(c.background).padding(Space.gutter)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(R.drawable.ic_close, "Close practice", onClick = onClose)
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Practice", style = Panko.type.bodyStrong, color = c.text)
                Text(if (proposal == null) "Step ${drill + 1} of ${DRILLS.size}" else "Your settings", style = Panko.type.caption, color = c.textMuted)
            }
            Spacer(Modifier.size(48.dp))
        }
        val p = proposal
        if (p != null) { Results(p, current, onAccept, onClose); return@Column }
        val d = DRILLS[drill]
        Spacer(Modifier.weight(1f))
        if (d is Drill.Pose) {
            Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                PankoIcon(PoseNames.icon(d.pose), null, tint = c.text, size = 26.dp)
                Spacer(Modifier.width(Space.s))
                Text(d.title, style = Panko.type.headline, color = c.text)
            }
            Spacer(Modifier.height(Space.l))
            // how far into the pose you are, against the line "Tilt needed" draws now
            Box(Modifier.fillMaxWidth().semantics { contentDescription = "How far into the pose: ${(reachNow * 100).toInt()} percent" }) {
                ProgressBar(reachNow, if (hitAt >= 0) c.good else c.primary, height = 14.dp)
            }
            Text("The line to cross: ${current.enterPct}% (Tilt needed)", style = Panko.type.caption, color = c.textMuted,
                modifier = Modifier.padding(top = Space.xs))
            Spacer(Modifier.height(Space.m))
            Text(when { tryStart < 0 -> "Back to rest first"; hitAt >= 0 -> "Hold it…"; else -> "Go" },
                style = Panko.type.title, color = if (hitAt >= 0) c.good else c.text, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        } else {
            Row(Modifier.align(Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                PankoIcon(R.drawable.ic_vibration, null, tint = c.text, size = 26.dp)
                Spacer(Modifier.width(Space.s))
                Text(d.title, style = Panko.type.headline, color = c.text)
            }
        }
        Spacer(Modifier.height(Space.s))
        Text(d.how, style = Panko.type.body, color = c.textMuted, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.l))
        Marks(marks, d.tries, Modifier.align(Alignment.CenterHorizontally))
        Text(note ?: " ", style = Panko.type.label, color = c.textMuted, modifier = Modifier.fillMaxWidth().padding(top = Space.s), textAlign = TextAlign.Center)
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            // the ring can miss a knock without anyone knowing but you
            if (d == Drill.Knocks) SecondaryButton("I knocked, nothing showed", Modifier.weight(1f)) { note = "Missed"; mark(false) }
            SecondaryButton("Skip", Modifier.weight(if (d == Drill.Knocks) 0.6f else 1f)) { next() }
        }
    }
}

/** One dot per try: green filled for a hit, an outlined red for a miss, faint for still to come. */
@Composable
private fun Marks(marks: List<Boolean>, total: Int, modifier: Modifier) {
    val c = Panko.colors
    Row(modifier.semantics(mergeDescendants = true) { contentDescription = "${marks.count { it }} hits, ${marks.count { !it }} misses of $total" },
        horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        for (i in 0 until total) {
            val m = marks.getOrNull(i)
            Box(Modifier.size(18.dp).clip(CircleShape).then(
                when (m) {
                    true -> Modifier.background(c.good)
                    false -> Modifier.border(2.dp, c.bad, CircleShape)
                    null -> Modifier.background(c.surfaceRaised)
                }))
        }
    }
}

@Composable
private fun Results(p: GestureTuner.Proposal, was: GestureTuner.Settings, onAccept: (GestureTuner.Settings) -> Unit, onClose: () -> Unit) {
    val c = Panko.colors
    val now = p.settings
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = Space.l), verticalArrangement = Arrangement.spacedBy(Space.m)) {
        PankoCard {
            CardTitle("Fitted to your tries")
            Text("An estimate from this session. You can change any of them later in Tuning.", style = Panko.type.caption, color = c.textMuted)
            SettingRow("Tilt needed", if (now.enterPct == was.enterPct) "${was.enterPct}%" else "${was.enterPct}% → ${now.enterPct}%", "How far into a pose before it counts", chevron = false)
            SettingRow("Hold time", if (now.settleMs == was.settleMs) "${was.settleMs} ms" else "${was.settleMs} → ${now.settleMs} ms", "How long a pose must hold before it fires", chevron = false)
            SettingRow("Double knock", if (now.doubleKnockMs == was.doubleKnockMs) "${was.doubleKnockMs} ms" else "${was.doubleKnockMs} → ${now.doubleKnockMs} ms", "Two knocks within this count as one double", chevron = false)
            for (n in p.notes) Text(n, style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(top = Space.xs))
        }
        if (p.changes(was)) {
            PrimaryButton("Use these", Modifier.fillMaxWidth()) { onAccept(now) }
            SecondaryButton("Keep mine", Modifier.fillMaxWidth(), onClick = onClose)
        } else PrimaryButton("Done: your settings already fit", Modifier.fillMaxWidth(), onClick = onClose)
    }
}
