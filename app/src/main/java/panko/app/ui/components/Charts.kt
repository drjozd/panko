package panko.app.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import panko.app.ui.theme.Panko
import panko.core.SleepScorer
import panko.core.UsualRange
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/* All charts are drawn on Canvas with the theme's colours and the caption text style, so they look like one family. */

/** How score rings are drawn; picked in Settings > Score rings. */
enum class RingStyle(val label: String) {
    CLASSIC("Classic"), SPRAY("Spray paint"), ONION("Onion rings"), DASHES("Dashes"), GAUGE("Gauge");
    companion object { fun of(name: String?) = values().firstOrNull { it.name == name } ?: CLASSIC }
}

val LocalRingStyle = androidx.compose.runtime.staticCompositionLocalOf { RingStyle.CLASSIC }

/** Circular score that fills clockwise from the top, with the number in the middle, drawn in the chosen [RingStyle]. */
@Composable
fun ScoreRing(value: Int?, color: Color, size: Dp, stroke: Dp, modifier: Modifier = Modifier, style: RingStyle = LocalRingStyle.current,
              content: @Composable () -> Unit = {}) {
    val track = Panko.colors.surfaceRaised
    val frac by animateFloatAsState((value ?: 0).coerceIn(0, 100) / 100f, tween(700), label = "score")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val s = stroke.toPx()
            val f = if (value != null && value > 0) frac else 0f
            when (style) {
                RingStyle.CLASSIC -> classicRing(f, color, track, s)
                RingStyle.SPRAY -> sprayRing(f, color, s)
                RingStyle.ONION -> onionRing(f, color, s)
                RingStyle.DASHES -> dashRing(f, color, track, s)
                RingStyle.GAUGE -> gaugeRing(f, color, track, s)
            }
        }
        content()
    }
}

private fun DrawScope.ringBox(s: Float): Pair<Offset, Size> = Offset(s / 2, s / 2) to Size(size.width - s, size.height - s)

private fun DrawScope.classicRing(f: Float, color: Color, track: Color, s: Float) {
    val (tl, box) = ringBox(s)
    drawArc(track, 0f, 360f, false, tl, box, style = Stroke(s))
    if (f > 0f) drawArc(color, -90f, 360f * f, false, tl, box, style = Stroke(s, cap = StrokeCap.Round))
}

/** A point on the ring's centre line, [deg] clockwise from 3 o'clock, [dr] px off the line. */
private fun DrawScope.onRing(deg: Float, s: Float, dr: Float = 0f): Offset {
    val r = (size.minDimension - s) / 2 + dr
    val a = Math.toRadians(deg.toDouble())
    return Offset(center.x + r * kotlin.math.cos(a).toFloat(), center.y + r * kotlin.math.sin(a).toFloat())
}

/** Like the P in the logo: a sprayed arc with overspray speckles, dripping where it stops. */
private fun DrawScope.sprayRing(f: Float, color: Color, s: Float) {
    val (tl, box) = ringBox(s)
    drawArc(color.copy(alpha = 0.10f), 0f, 360f, false, tl, box, style = Stroke(s))
    if (f <= 0f) return
    val sweep = 360f * f
    drawArc(color.copy(alpha = 0.16f), -90f, sweep, false, tl, box, style = Stroke(s * 1.9f, cap = StrokeCap.Round))
    drawArc(color.copy(alpha = 0.9f), -90f, sweep, false, tl, box, style = Stroke(s, cap = StrokeCap.Round))
    val rnd = kotlin.random.Random(color.hashCode())
    val dot = 1.dp.toPx()
    repeat((110 * f).toInt() + 8) {
        val t = rnd.nextFloat()
        val spread = (rnd.nextFloat() + rnd.nextFloat() - 1f) * s * 1.5f
        drawCircle(color.copy(alpha = 0.25f + rnd.nextFloat() * 0.55f), dot * (0.5f + rnd.nextFloat() * 0.9f), onRing(-90f + sweep * t, s, spread))
    }
    val end = onRing(-90f + sweep, s)
    val drip = s * (1.1f + rnd.nextFloat() * 0.6f)
    drawLine(color.copy(alpha = 0.9f), end, end.copy(y = end.y + drip), strokeWidth = s * 0.32f, cap = StrokeCap.Round)
    drawCircle(color.copy(alpha = 0.9f), s * 0.26f, end.copy(y = end.y + drip))
}

/** The logo's onion ring: a battered ring that gets coated in crumbs as the score climbs. */
private fun DrawScope.onionRing(f: Float, color: Color, s: Float) {
    val (tl, box) = ringBox(s)
    drawArc(color.copy(alpha = 0.16f), 0f, 360f, false, tl, box, style = Stroke(s * 1.25f))
    if (f <= 0f) return
    val sweep = 360f * f
    drawArc(color.copy(alpha = 0.32f), -90f, sweep, false, tl, box, style = Stroke(s * 1.25f, cap = StrokeCap.Round))
    val rnd = kotlin.random.Random(color.hashCode() * 31)
    val dot = 1.dp.toPx()
    repeat(170) {
        val t = rnd.nextFloat()
        val dr = (rnd.nextFloat() - 0.5f) * s * 1.2f
        val r = dot * (0.7f + rnd.nextFloat() * 1.1f)
        val a = 0.6f + rnd.nextFloat() * 0.4f
        if (t <= f) drawCircle(color.copy(alpha = a), r, onRing(-90f + 360f * t, s, dr))
    }
}

/** Twenty ticks with clear gaps; a tick lights for every 5 points. */
private fun DrawScope.dashRing(f: Float, color: Color, track: Color, s: Float) {
    val (tl, box) = ringBox(s)
    val ticks = 20
    val step = 360f / ticks
    val gap = 6f
    val lit = kotlin.math.round(f * ticks).toInt()
    for (i in 0 until ticks) {
        drawArc(if (i < lit) color else track, -90f + i * step + gap / 2, step - gap, false, tl, box, style = Stroke(s, cap = StrokeCap.Butt))
    }
}

/** A dial: 240 degrees open at the bottom, with a knob where the value stops. */
private fun DrawScope.gaugeRing(f: Float, color: Color, track: Color, s: Float) {
    val (tl, box) = ringBox(s)
    drawArc(track, 150f, 240f, false, tl, box, style = Stroke(s, cap = StrokeCap.Round))
    for (i in 0..10) {
        val deg = 150f + 24f * i
        drawLine(track, onRing(deg, s, -s * 0.95f), onRing(deg, s, -s * (if (i % 5 == 0) 1.6f else 1.3f)), strokeWidth = 1.dp.toPx(), cap = StrokeCap.Round)
    }
    if (f <= 0f) return
    drawArc(color, 150f, 240f * f, false, tl, box, style = Stroke(s, cap = StrokeCap.Round))
    val knob = onRing(150f + 240f * f, s)
    drawCircle(color, s * 0.75f, knob)
    drawCircle(Color.White, s * 0.32f, knob)
}

/** Picks a [RingStyle], each option drawn as it will look: Ready, Sleep and Activity at sample scores. */
@Composable
fun RingStyleDialog(current: RingStyle, onPick: (RingStyle) -> Unit, onDismiss: () -> Unit) {
    val c = Panko.colors
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.surface,
        title = { Text("Score rings", style = Panko.type.title, color = c.text) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                for (st in RingStyle.values()) {
                    val selected = st == current
                    androidx.compose.foundation.layout.Row(
                        Modifier.fillMaxWidth().clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                            .background(if (selected) c.surfaceRaised else Color.Transparent)
                            .clickable(role = androidx.compose.ui.semantics.Role.RadioButton) { onPick(st) }
                            .semantics(mergeDescendants = true) { contentDescription = st.label + if (selected) ", selected" else "" }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(st.label, style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.weight(1f))
                        for ((v, col) in listOf(83 to c.ready, 85 to c.sleep, 74 to c.accent)) {
                            ScoreRing(v, col, 40.dp, 4.dp, Modifier.padding(start = 6.dp), style = st) {
                                Text("$v", style = Panko.type.caption, color = c.text)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onDismiss) { Text("Close", style = Panko.type.bodyStrong, color = c.text) } },
    )
}

/**
 * The ring at the top of a day screen: the score inside, its verdict underneath. With [onClick] the whole ring is a
 * button that opens what shaped the score, and a chevron after the verdict says so (as on Today's scores). The
 * chevron hangs past the verdict into the card's margin, so the ring sits where it does without one.
 */
@Composable
fun HeroScore(value: Int?, verdict: String, color: Color, onClick: (() -> Unit)? = null) {
    val tappable = if (onClick == null) Modifier else Modifier.clickable(
        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
        indication = androidx.compose.material3.ripple(bounded = false, radius = 60.dp),
        role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "See what shaped the score", onClick = onClick)
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = tappable.semantics(mergeDescendants = true) {}) {
        ScoreRing(value, color, size = 84.dp, stroke = 8.dp) {
            Text(value?.toString() ?: "–", style = Panko.type.number, color = Panko.colors.text)
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
        Box {
            Text(verdict, style = Panko.type.caption, color = Panko.colors.textMuted)
            if (onClick != null) PankoIcon(panko.app.R.drawable.ic_chevron_right, null, tint = Panko.colors.textFaint, size = 16.dp,
                modifier = Modifier.align(Alignment.CenterEnd).offset(x = 15.dp))
        }
    }
}

/** Rounded horizontal progress bar. */
@Composable
fun ProgressBar(fraction: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 8.dp, track: Color = Panko.colors.surfaceRaised) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(600), label = "progress")
    Canvas(modifier.fillMaxWidth().height(height)) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(track, cornerRadius = r)
        if (f > 0) drawRoundRect(color, size = Size(max(size.height, size.width * f), size.height), cornerRadius = r)
    }
}

private fun DrawScope.label(tm: TextMeasurer, text: String, style: TextStyle, x: Float, y: Float, center: Boolean = true) {
    val m = tm.measure(text, style)
    drawText(m, topLeft = Offset(if (center) x - m.size.width / 2 else x, y))
}

/**
 * Hypnogram: three lanes (awake on top, light, deep at the bottom), one rounded block per run of a stage, with thin
 * connectors between lanes, and heart rate as a faint line across the whole night.
 */
@Composable
fun Hypnogram(
    stages: IntArray,
    onsetUtc: Long,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    heartRate: List<Pair<Int, Int>> = emptyList(),
    compact: Boolean = false,
    /** Times you were up in the night ([panko.core.NightWake]), minutes from onset: a mark along the awake lane. */
    up: List<Pair<Int, Int>> = emptyList(),
) {
    val c = Panko.colors
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    val withHr = !compact && heartRate.size >= 2
    val h = if (compact) 64.dp else if (withHr) 228.dp else 176.dp
    val drawn = remember(stages) { mergeSlivers(stages) }
    Canvas(modifier.fillMaxWidth().height(h).semantics { contentDescription = "Sleep stages through the night" }) {
        val stages = drawn
        if (stages.isEmpty()) return@Canvas
        val left = if (compact) 0f else 44.dp.toPx()
        val ticks = if (compact) 0f else 22.dp.toPx()
        val hrBand = if (withHr) 52.dp.toPx() else 0f
        val lanesBottom = size.height - ticks - hrBand
        val lane = lanesBottom / 4f
        val colW = (size.width - left) / stages.size
        val gap = 3.dp.toPx()
        fun row(stage: Int) = when (stage) { SleepScorer.AWAKE -> 0; SleepScorer.REM -> 1; SleepScorer.DEEP -> 3; else -> 2 }
        fun color(stage: Int) = when (stage) { SleepScorer.AWAKE -> c.awake; SleepScorer.REM -> c.sleepRem; SleepScorer.DEEP -> c.sleepDeep; else -> c.sleepLight }
        if (!compact) {
            listOf("Awake", "REM", "Light", "Deep").forEachIndexed { i, s -> label(tm, s, caption, 0f, lane * i + lane / 2 - 8.dp.toPx(), center = false) }
            for (i in 0..4) drawLine(c.outline, Offset(left, lane * i), Offset(size.width, lane * i), 1f,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
        }
        // one block per run of a stage, joined by thin connectors
        var i = 0
        var prevRow = -1; var prevX = 0f
        while (i < stages.size) {
            var j = i
            while (j < stages.size && stages[j] == stages[i]) j++
            val r = row(stages[i])
            val x0 = left + i * colW; val x1 = left + j * colW
            if (prevRow >= 0 && prevRow != r) {
                val y0 = lane * minOf(prevRow, r) + lane / 2; val y1 = lane * maxOf(prevRow, r) + lane / 2
                drawLine(c.outline, Offset(prevX, y0), Offset(prevX, y1), 1.5.dp.toPx())
            }
            // at least 3 dp wide: a one-minute wake-up still has to be seen
            val w = max(x1 - x0, 3.dp.toPx())
            drawRoundRect(color(stages[i]), Offset(x0 - (w - (x1 - x0)) / 2, r * lane + gap), Size(w, lane - 2 * gap), CornerRadius(min(5.dp.toPx(), w / 2)))
            prevRow = r; prevX = x1; i = j
        }
        for ((a, b) in up) {
            val x0 = left + a * colW; val w = max((b - a) * colW, 4.dp.toPx())
            drawRoundRect(c.warn, Offset(x0, 0f), Size(w, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
        }
        if (withHr) {
            val top = lanesBottom + 12.dp.toPx(); val bottom = lanesBottom + hrBand - 4.dp.toPx()
            val lo = heartRate.minOf { it.second }; val hi = maxOf(heartRate.maxOf { it.second }, lo + 1)
            label(tm, "Heart", caption, 0f, (top + bottom) / 2 - 8.dp.toPx(), center = false)
            val p = Path()
            heartRate.forEachIndexed { k, (m, bpm) ->
                val x = left + m * colW
                val y = bottom - (bpm - lo).toFloat() / (hi - lo) * (bottom - top)
                if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            drawPath(p, c.heart, style = Stroke(1.5.dp.toPx(), join = StrokeJoin.Round))
        }
        val bottom = size.height - ticks
        if (!compact) {
            val start = Instant.ofEpochSecond(onsetUtc).atZone(zone)
            val totalH = stages.size / 60.0
            val step = if (totalH > 8) 2 else 1
            var tick = start.withMinute(0).withSecond(0).plusHours(1)
            val end = onsetUtc + stages.size * 60L
            while (tick.toEpochSecond() < end) {
                if (tick.hour % step == 0) {
                    val x = left + (tick.toEpochSecond() - onsetUtc) / 60f * colW
                    label(tm, "%02d".format(tick.hour), caption, x, bottom + 4.dp.toPx())
                }
                tick = tick.plusHours(1)
            }
        }
    }
}

/**
 * For drawing only: a light, deep or REM run shorter than [minRun] minutes joins the sleep stage beside it, so the chart
 * shows the night's shape instead of slivers. Awake runs always stay, even a minute: waking up is the news.
 */
internal fun mergeSlivers(stages: IntArray, minRun: Int = 5): IntArray {
    val out = stages.copyOf()
    fun runs(): List<IntArray> {
        val r = ArrayList<IntArray>() // start, end (exclusive)
        var i = 0
        while (i < out.size) { var j = i; while (j < out.size && out[j] == out[i]) j++; r += intArrayOf(i, j); i = j }
        return r
    }
    // shortest first, each into its longer sleeping neighbour, so a sliver never decides what a longer run becomes
    while (true) {
        val r = runs()
        var best = -1; var into = 0
        for ((k, run) in r.withIndex()) {
            val len = run[1] - run[0]
            if (out[run[0]] == SleepScorer.AWAKE || len >= minRun || (best >= 0 && len >= r[best][1] - r[best][0])) continue
            val n = listOfNotNull(r.getOrNull(k - 1), r.getOrNull(k + 1)).filter { out[it[0]] != SleepScorer.AWAKE }
                .maxByOrNull { it[1] - it[0] } ?: continue
            best = k; into = out[n[0]]
        }
        if (best < 0) break
        for (m in r[best][0] until r[best][1]) out[m] = into
    }
    // a moment of sleep between two wake-ups is drawn as one wake-up, as SleepScorer.wakeUps counts it
    val r = runs()
    for ((k, run) in r.withIndex()) {
        if (out[run[0]] == SleepScorer.AWAKE || run[1] - run[0] >= SleepScorer.WAKE_MERGE_MIN) continue
        val prev = r.getOrNull(k - 1); val next = r.getOrNull(k + 1)
        if (prev != null && next != null && out[prev[0]] == SleepScorer.AWAKE && out[next[0]] == SleepScorer.AWAKE)
            for (m in run[0] until run[1]) out[m] = SleepScorer.AWAKE
    }
    return out
}

/** Steps (or anything) per hour as rounded bars; [highlight] marks the current hour. */
@Composable
fun HourBars(values: IntArray, color: Color, modifier: Modifier = Modifier, highlight: Int = -1, height: Dp = 96.dp) {
    val c = Panko.colors
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    Canvas(modifier.fillMaxWidth().height(height).semantics { contentDescription = "Steps by hour" }) {
        val bottom = size.height - 18.dp.toPx()
        val mx = max(values.maxOrNull() ?: 0, 1)
        val slot = size.width / values.size
        val bw = slot * 0.62f
        // a baseline instead of stubs for empty hours, and the hour in progress in full colour like the week charts
        drawLine(c.outline, Offset(0f, bottom), Offset(size.width, bottom), 1.dp.toPx())
        values.forEachIndexed { i, v ->
            if (v <= 0) return@forEachIndexed
            val x = i * slot + (slot - bw) / 2
            val bh = max(1.5.dp.toPx(), v.toFloat() / mx * (bottom - 4.dp.toPx()))
            val col = if (highlight < 0 || i == highlight) color else color.copy(alpha = 0.55f)
            drawRoundRect(col, Offset(x, bottom - bh), Size(bw, bh), CornerRadius(min(bw / 2, 4.dp.toPx())))
        }
        for (hh in listOf(0, 6, 12, 18)) label(tm, "%02d".format(hh), caption, hh * slot + slot / 2, bottom + 4.dp.toPx())
    }
}

/** The reading (timed or spot check) nearest in time to [t], or null when the day has none. */
internal fun nearestReading(minutes: List<Pair<Long, Int>>, spots: List<Pair<Long, Int>>, t: Long): Pair<Long, Int>? =
    (minutes + spots).minByOrNull { abs(it.first - t) }

/** The time of day under a touch at [px] on a [HeartDayChart] that is [width] wide with a [left] gutter, kept inside the day. */
internal fun heartChartTime(dayStartUtc: Long, px: Float, left: Float, width: Float): Long =
    dayStartUtc + ((px - left) / (width - left).coerceAtLeast(1f) * 86_400f).toLong().coerceIn(0L, 86_399L)

/**
 * A day of heart rate: readings as a line (broken where readings are more than 20 minutes apart), spot checks as
 * rings, and optionally your usual resting band as a soft stripe.
 *
 * With [onExplore] the chart can be explored by touch: put a finger on it and drag sideways, and the reading nearest
 * the finger is reported and marked ([selected]) until [onExploreEnd]. A drag that starts up or down is left to the
 * page, so the screen still scrolls from the chart.
 */
@Composable
fun HeartDayChart(dayStartUtc: Long, minutes: List<Pair<Long, Int>>, spots: List<Pair<Long, Int>>, modifier: Modifier = Modifier,
                  restingBand: UsualRange? = null, selected: Pair<Long, Int>? = null,
                  onExplore: ((Pair<Long, Int>) -> Unit)? = null, onExploreEnd: () -> Unit = {}) {
    val data = rememberUpdatedState(Triple(dayStartUtc, minutes, spots))
    val explore = rememberUpdatedState(onExplore)
    val exploreEnd = rememberUpdatedState(onExploreEnd)
    val touch = if (onExplore == null) Modifier else Modifier.pointerInput(Unit) {
        val left = 30.dp.toPx()
        fun pick(px: Float) {
            val (day, m, sp) = data.value
            nearestReading(m, sp, heartChartTime(day, px, left, size.width.toFloat()))?.let { explore.value?.invoke(it) }
        }
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            pick(down.position.x)
            var sideways = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                val d = change.position - down.position
                if (!sideways) {
                    // up or down first: that is the page scrolling, not a look at the chart
                    if (abs(d.y) > viewConfiguration.touchSlop && abs(d.y) > abs(d.x)) break
                    if (abs(d.x) > viewConfiguration.touchSlop / 2 && abs(d.x) > abs(d.y)) sideways = true
                }
                if (sideways) change.consume()
                pick(change.position.x)
            }
            exploreEnd.value()
        }
    }
    val c = Panko.colors
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    Canvas(modifier.fillMaxWidth().height(180.dp).semantics { contentDescription = "Heart rate through the day" }.then(touch)) {
        val left = 30.dp.toPx(); val bottom = size.height - 20.dp.toPx(); val top = 6.dp.toPx()
        val all = minutes.map { it.second } + spots.map { it.second } + listOfNotNull(restingBand?.low?.toInt())
        val lo = ((all.minOrNull() ?: 50) - 8).coerceAtLeast(30) / 10 * 10
        val hi = ((all.maxOrNull() ?: 110) + 12) / 10 * 10
        fun x(t: Long) = left + (t - dayStartUtc) / 86_400f * (size.width - left)
        fun y(b: Number) = bottom - (b.toFloat() - lo) / (hi - lo) * (bottom - top)
        restingBand?.let { drawRect(c.ready.copy(alpha = if (c.isDark) 0.14f else 0.22f), Offset(left, y(it.high)), Size(size.width - left, y(it.low) - y(it.high))) }
        var g = lo
        while (g <= hi) {
            drawLine(c.outline, Offset(left, y(g)), Offset(size.width, y(g)), 1f)
            label(tm, "$g", caption, 0f, y(g) - 8.dp.toPx(), center = false)
            g += 20
        }
        for (hh in listOf(0, 6, 12, 18)) label(tm, "%02d".format(hh), caption, x(dayStartUtc + hh * 3600L), bottom + 4.dp.toPx())
        var path = Path(); var started = false; var prevT = 0L
        for ((t, b) in minutes) {
            if (!started || t - prevT > 20 * 60) { if (started) drawPath(path, c.heart, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)); path = Path(); path.moveTo(x(t), y(b)); started = true }
            else path.lineTo(x(t), y(b))
            prevT = t
        }
        if (started) drawPath(path, c.heart, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (minutes.size < 40) for ((t, b) in minutes) drawCircle(c.heart, 2.5.dp.toPx(), Offset(x(t), y(b)))
        // spot checks sit on a knocked-out disc, so they read above the line instead of getting lost in it
        for ((t, b) in spots) {
            drawCircle(c.surface, 7.dp.toPx(), Offset(x(t), y(b)))
            drawCircle(c.heart, 5.dp.toPx(), Offset(x(t), y(b)), style = Stroke(2.5.dp.toPx()))
        }
        // the reading being explored: a hairline down to the time axis and a dot on the reading itself
        selected?.let { (t, b) ->
            drawLine(c.textMuted, Offset(x(t), top), Offset(x(t), bottom), 1.dp.toPx())
            drawCircle(c.surface, 7.dp.toPx(), Offset(x(t), y(b)))
            drawCircle(c.heart, 5.dp.toPx(), Offset(x(t), y(b)))
        }
    }
}

/**
 * Vertical bars for a week or month. The goal is a dashed line labelled at its right end, in a gutter of its own so it
 * never sits on a bar; null values draw as a stub. Every bar chart in Panko uses this, so they all read the same.
 */
@Composable
fun TrendBars(values: List<Float?>, labels: List<String>, color: Color, modifier: Modifier = Modifier, target: Float? = null,
              targetLabel: String? = null, highlightLast: Boolean = true, height: Dp = 140.dp, description: String = "Trend") {
    val c = Panko.colors
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    Canvas(modifier.fillMaxWidth().height(height).semantics { contentDescription = description }) {
        val bottom = size.height - 20.dp.toPx()
        val gutter = if (target != null && targetLabel != null) 44.dp.toPx() else 0f
        val width = size.width - gutter
        val headroom = 1.1f
        val mx = max((values.filterNotNull() + listOfNotNull(target)).maxOrNull() ?: 1f, 1f) * headroom
        val slot = width / values.size
        val bw = min(slot * 0.56f, 28.dp.toPx())
        values.forEachIndexed { i, v ->
            val x = i * slot + (slot - bw) / 2
            val last = highlightLast && i == values.lastIndex
            if (v == null || v <= 0f) drawRoundRect(c.surfaceRaised, Offset(x, bottom - 4.dp.toPx()), Size(bw, 4.dp.toPx()), CornerRadius(2.dp.toPx()))
            else {
                val bh = v / mx * (bottom - 4.dp.toPx())
                drawRoundRect(if (last) color else color.copy(alpha = 0.55f), Offset(x, bottom - bh), Size(bw, bh), CornerRadius(min(bw / 2, 6.dp.toPx())))
            }
            labels.getOrNull(i)?.let { label(tm, it, caption, x + bw / 2, bottom + 4.dp.toPx()) }
        }
        if (target != null) {
            val y = bottom - target / mx * (bottom - 4.dp.toPx())
            drawLine(c.textMuted, Offset(0f, y), Offset(width, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
            if (targetLabel != null) {
                val m = tm.measure(targetLabel, caption)
                drawText(m, topLeft = Offset(size.width - m.size.width, y - m.size.height / 2))
            }
        }
    }
}

/** A line over days with your usual range shaded behind it; gaps where a value is missing. */
@Composable
fun TrendLine(values: List<Int?>, color: Color, modifier: Modifier = Modifier, band: UsualRange? = null, height: Dp = 120.dp,
              description: String = "Trend", startLabel: String? = null, endLabel: String? = null) {
    val c = Panko.colors
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    Canvas(modifier.fillMaxWidth().height(height).semantics { contentDescription = description }) {
        val present = values.filterNotNull()
        if (present.isEmpty()) return@Canvas
        val left = 28.dp.toPx(); val right = size.width - 8.dp.toPx(); val top = 8.dp.toPx()
        val bottom = size.height - (if (startLabel != null || endLabel != null) 22.dp.toPx() else 8.dp.toPx())
        // round gridlines (every 5, or 10 for a wide range) rather than the data's own min and max
        val rawLo = min(present.min().toDouble(), band?.low ?: Double.MAX_VALUE) - 2
        val rawHi = max(present.max().toDouble(), band?.high ?: 0.0) + 2
        val step = if (rawHi - rawLo > 30) 10 else 5
        val lo = (kotlin.math.floor(rawLo / step) * step).toFloat()
        val hi = (kotlin.math.ceil(rawHi / step) * step).toFloat()
        fun x(i: Int) = left + i * (right - left) / max(1, values.size - 1)
        fun y(v: Number) = bottom - (v.toFloat() - lo) / (hi - lo) * (bottom - top)
        band?.let { drawRoundRect(c.ready.copy(alpha = if (c.isDark) 0.16f else 0.24f), Offset(left, y(it.high)), Size(right - left, y(it.low) - y(it.high)), CornerRadius(6.dp.toPx())) }
        startLabel?.let { label(tm, it, caption, left, bottom + 6.dp.toPx(), center = false) }
        endLabel?.let { val m = tm.measure(it, caption); drawText(m, topLeft = Offset(size.width - m.size.width, bottom + 6.dp.toPx())) }
        var g = lo.toInt()
        while (g <= hi.toInt()) {
            drawLine(c.outline, Offset(left, y(g)), Offset(right, y(g)), 1f)
            label(tm, "$g", caption, 0f, y(g) - 8.dp.toPx(), center = false)
            g += step
        }
        val line = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        var segment: Path? = null
        for (i in values.indices) {
            val v = values[i]
            if (v == null) { segment?.let { drawPath(it, color, style = line) }; segment = null; continue }
            val pt = Offset(x(i), y(v))
            val path = segment
            if (path == null) segment = Path().apply { moveTo(pt.x, pt.y) } else path.lineTo(pt.x, pt.y)
            drawCircle(color, 2.5.dp.toPx(), pt)
        }
        segment?.let { drawPath(it, color, style = line) }
        values.lastOrNull()?.let { drawCircle(color, 5.dp.toPx(), Offset(x(values.lastIndex), y(it))) }
    }
}

/** A tiny line for cards. */
@Composable
fun Sparkline(points: List<Pair<Long, Int>>, color: Color, modifier: Modifier = Modifier, height: Dp = 36.dp) {
    Canvas(modifier.fillMaxWidth().height(height)) {
        if (points.size < 2) return@Canvas
        val t0 = points.first().first; val t1 = points.last().first
        val lo = points.minOf { it.second } - 2; val hi = points.maxOf { it.second } + 2
        val p = Path()
        points.forEachIndexed { i, (t, v) ->
            val x = if (t1 == t0) 0f else (t - t0).toFloat() / (t1 - t0) * size.width
            val y = size.height - (v - lo).toFloat() / (hi - lo) * size.height
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        drawPath(p, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * The live pulse line: [heights] 0..1 (0.5 = baseline), oldest first. The width always stands for
 * [panko.core.PulseLine.KEEP] samples, so the line grows from the left and then scrolls.
 */
@Composable
fun PulseTrace(heights: FloatArray, color: Color, modifier: Modifier = Modifier, height: Dp = 56.dp) {
    Canvas(modifier.fillMaxWidth().height(height).semantics { contentDescription = "Your pulse, live" }) {
        if (heights.size < 2) return@Canvas
        val step = size.width / (panko.core.PulseLine.KEEP - 1)
        val pad = 2.dp.toPx()
        val p = Path()
        heights.forEachIndexed { i, h ->
            val x = i * step
            val y = pad + (1f - h.coerceIn(0f, 1f)) * (size.height - 2 * pad)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        drawPath(p, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** Legend dot + label. */
@Composable
fun LegendDot(color: Color, text: String, hollow: Boolean = false) {
    androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(10.dp)) { if (hollow) drawCircle(color, style = Stroke(2.dp.toPx())) else drawCircle(color, radius = 4.dp.toPx()) }
        androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
        Text(text, style = Panko.type.caption, color = Panko.colors.textMuted)
    }
}

/** Contributor: name, the measured value, its score out of 100, and a bar of that score in the metric's colour. */
@Composable
fun ContributorRow(name: String, value: Int?, detail: String, color: Color, weightPct: Int? = null) {
    val c = Panko.colors
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        contentDescription = "$name ${value?.let { "$it out of 100" } ?: "not known"}, $detail" }) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
            Text(name, style = Panko.type.label, color = c.text)
            // how much this part counts towards the score, so the parts can be added up
            if (weightPct != null) Text("  counts $weightPct%", style = Panko.type.caption, color = c.textFaint)
            androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
            Text(detail, style = Panko.type.caption, color = c.textMuted)
            // the part's own score, so the bar can be read as a number too
            Text(value?.toString() ?: "–", style = Panko.type.label.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                color = c.text, textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(32.dp))
        }
        androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
        // the score's own colour: how full the bar is says how much this part gives; unknown parts stay empty
        ProgressBar((value ?: 0) / 100f, color, height = 6.dp)
    }
}
