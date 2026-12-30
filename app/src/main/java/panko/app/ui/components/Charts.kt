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

/** Progress as a ring that fills clockwise from the top, with [content] in the middle. */
@Composable
fun ProgressRing(value: Int?, color: Color, size: Dp, stroke: Dp, modifier: Modifier = Modifier, content: @Composable () -> Unit = {}) {
    val track = Panko.colors.surfaceRaised
    val frac by animateFloatAsState((value ?: 0).coerceIn(0, 100) / 100f, motion(tween(700)), label = "progress")
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val s = stroke.toPx()
            val box = Size(this.size.width - s, this.size.height - s)
            drawArc(track, 0f, 360f, false, Offset(s / 2, s / 2), box, style = Stroke(s))
            if (frac > 0f) drawArc(color, -90f, 360f * frac, false, Offset(s / 2, s / 2), box, style = Stroke(s, cap = StrokeCap.Round))
        }
        content()
    }
}

/** A day's score beside its measurement: the number, its verdict, and the mark that says the score is ours. */
@Composable
fun HeroScore(value: Int?, verdict: String) {
    Column(horizontalAlignment = Alignment.End, modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Text(value?.toString() ?: "–", style = Panko.type.number, color = Panko.colors.text)
        Text(verdict, style = Panko.type.label, color = Panko.colors.text)
        KindTag(Kind.OURS)
    }
}

/** Rounded horizontal progress bar. */
@Composable
fun ProgressBar(fraction: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 8.dp, track: Color = Panko.colors.surfaceRaised) {
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), motion(tween(600)), label = "progress")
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
 * The night as one soft shape hanging from the line you surface to: the deeper the sleep, the lower it hangs. Its edge
 * is blurred because the stages are estimates; being awake is drawn crisp above the line. Heart rate runs underneath.
 */
@Composable
fun NightShape(
    stages: IntArray,
    onsetUtc: Long,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    heartRate: List<Pair<Int, Int>> = emptyList(),
    /** Times you were up in the night ([panko.core.NightWake]), minutes from onset: a mark along the top. */
    up: List<Pair<Int, Int>> = emptyList(),
) {
    val c = Panko.colors
    val tm = rememberTextMeasurer()
    val caption = Panko.type.caption.copy(color = c.textMuted)
    val withHr = heartRate.size >= 2
    val drawn = remember(stages) { mergeSlivers(stages, 8) }
    val depth = remember(drawn) { depths(drawn) }
    Canvas(modifier.fillMaxWidth().height(if (withHr) 262.dp else 200.dp).semantics { contentDescription = "Sleep stages through the night" }) {
        if (drawn.isEmpty()) return@Canvas
        val left = 48.dp.toPx()
        val ticks = 24.dp.toPx()
        val hrBand = if (withHr) 58.dp.toPx() else 0f
        val line = 24.dp.toPx()
        val deepest = size.height - ticks - hrBand - line - 10.dp.toPx()
        val colW = (size.width - left) / drawn.size
        for ((name, d) in listOf("Light" to LIGHT_DEPTH, "REM" to REM_DEPTH, "Deep" to 1f)) {
            drawLine(c.outline, Offset(left, line + d * deepest), Offset(size.width, line + d * deepest), 1f)
            label(tm, name, caption, 0f, line + d * deepest - 10.dp.toPx(), center = false)
        }
        label(tm, "Awake", caption, 0f, line - 16.dp.toPx(), center = false)
        val stops = stageStops(drawn, c)
        val fill = androidx.compose.ui.graphics.Brush.horizontalGradient(*stops, startX = left, endX = size.width)
        val soft = 7.dp.toPx()
        for (k in 0 until 8) {
            // from a little over the estimate to a little under it, fainter to fuller
            val grow = soft * (1f - k / 3.5f)
            val p = Path()
            p.moveTo(left, line)
            var i = 0
            while (i < depth.size) { p.lineTo(left + i * colW, line + max(0f, depth[i] * deepest + grow)); i += 2 }
            p.lineTo(size.width, line + max(0f, depth.last() * deepest + grow))
            p.lineTo(size.width, line)
            p.close()
            drawPath(p, fill, alpha = SOFT_FILL[k])
        }
        forRuns(drawn) { from, to, stage ->
            if (stage == SleepScorer.AWAKE) {
                // at least 3 dp wide: a one-minute wake-up still has to be seen
                val w = max((to - from) * colW, 3.dp.toPx())
                drawRect(c.awake, Offset((left + (from + to) / 2f * colW - w / 2).coerceIn(left, size.width - w), line - 14.dp.toPx()), Size(w, 14.dp.toPx()))
            }
        }
        drawLine(c.text, Offset(left, line), Offset(size.width, line), 1.5.dp.toPx())
        for ((a, b) in up) {
            val w = max((b - a) * colW, 4.dp.toPx())
            drawRoundRect(c.text, Offset(left + a * colW, 0f), Size(w, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
        }
        if (withHr) {
            val top = size.height - ticks - hrBand + 14.dp.toPx(); val bottom = size.height - ticks - 6.dp.toPx()
            val lo = heartRate.minOf { it.second }; val hi = maxOf(heartRate.maxOf { it.second }, lo + 1)
            label(tm, "Heart", caption, 0f, (top + bottom) / 2 - 10.dp.toPx(), center = false)
            val p = Path()
            heartRate.forEachIndexed { k, (m, bpm) ->
                val x = left + m * colW
                val y = bottom - (bpm - lo).toFloat() / (hi - lo) * (bottom - top)
                if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            drawPath(p, c.heart, style = Stroke(2.dp.toPx(), join = StrokeJoin.Round))
        }
        val start = Instant.ofEpochSecond(onsetUtc).atZone(zone)
        val step = if (drawn.size > 8 * 60) 2 else 1
        var tick = start.withMinute(0).withSecond(0).plusHours(1)
        val end = onsetUtc + drawn.size * 60L
        while (tick.toEpochSecond() < end) {
            if (tick.hour % step == 0) label(tm, "%02d".format(tick.hour), caption, left + (tick.toEpochSecond() - onsetUtc) / 60f * colW, size.height - ticks + 4.dp.toPx())
            tick = tick.plusHours(1)
        }
    }
}

private const val LIGHT_DEPTH = 0.42f
private const val REM_DEPTH = 0.68f
private val SOFT_FILL = floatArrayOf(0.12f, 0.16f, 0.2f, 0.28f, 0.4f, 0.55f, 0.8f, 1f)

/** How low each minute hangs, 0..1, eased between stages; a wake-up pulls the shape up to the line. */
private fun depths(stages: IntArray): FloatArray {
    val raw = FloatArray(stages.size) { when (stages[it]) { SleepScorer.AWAKE -> 0f; SleepScorer.REM -> REM_DEPTH; SleepScorer.DEEP -> 1f; else -> LIGHT_DEPTH } }
    // two passes of a short running mean: round shoulders, no corners
    fun smooth(v: FloatArray) = FloatArray(v.size) { i -> var s = 0f; var n = 0; for (k in max(0, i - 5)..min(v.lastIndex, i + 5)) { s += v[k]; n++ }; s / n }
    return if (raw.isEmpty()) raw else smooth(smooth(raw))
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
/** An activity on [HeartDayChart]: when it ran, its heart rate (time, bpm) and whether to shade the stretch. */
data class HeartSpan(val fromUtc: Long, val toUtc: Long, val line: List<Pair<Long, Int>>, val band: Boolean = true)

/**
 * A day of heart rate: readings as a line (broken where readings are more than 20 minutes apart), spot checks as
 * rings, and optionally your usual resting band as a soft stripe. [moving] readings (taken while the hand moved, with
 * nothing to stand by them) are small faint dots off the line: there to see, not to trust. [activities] are stretches
 * whose heart rate the phone worked out from the ring's stream: a line in the activity colour, on a soft band from
 * start to stop when [HeartSpan.band]. [phoneMoving] are single readings the phone worked out while the hand moved:
 * dots in the same colour, which on this chart always means "worked out by the phone from the ring's signal".
 *
 * With [onExplore] the chart can be explored by touch: put a finger on it and drag sideways, and the reading nearest
 * the finger is reported and marked ([selected]) until [onExploreEnd]. A drag that starts up or down is left to the
 * page, so the screen still scrolls from the chart.
 */
@Composable
fun HeartDayChart(dayStartUtc: Long, minutes: List<Pair<Long, Int>>, spots: List<Pair<Long, Int>>, modifier: Modifier = Modifier,
                  restingBand: UsualRange? = null, moving: List<Pair<Long, Int>> = emptyList(), activities: List<HeartSpan> = emptyList(),
                  phoneMoving: List<Pair<Long, Int>> = emptyList(), selected: Pair<Long, Int>? = null,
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
        val all = minutes.map { it.second } + spots.map { it.second } + moving.map { it.second } + activities.flatMap { a -> a.line.map { it.second } } + phoneMoving.map { it.second } +
            listOfNotNull(restingBand?.low?.toInt())
        val lo = ((all.minOrNull() ?: 50) - 8).coerceAtLeast(30) / 10 * 10
        val hi = ((all.maxOrNull() ?: 110) + 12) / 10 * 10
        fun x(t: Long) = left + (t - dayStartUtc) / 86_400f * (size.width - left)
        fun y(b: Number) = bottom - (b.toFloat() - lo) / (hi - lo) * (bottom - top)
        restingBand?.let { drawRect(c.usual.copy(alpha = 0.4f), Offset(left, y(it.high)), Size(size.width - left, y(it.low) - y(it.high))) }
        var g = lo
        while (g <= hi) {
            drawLine(c.outline, Offset(left, y(g)), Offset(size.width, y(g)), 1f)
            label(tm, "$g", caption, 0f, y(g) - 8.dp.toPx(), center = false)
            g += 20
        }
        for (hh in listOf(0, 6, 12, 18)) label(tm, "%02d".format(hh), caption, x(dayStartUtc + hh * 3600L), bottom + 4.dp.toPx())
        for (a in activities) {
            val x0 = x(a.fromUtc.coerceAtLeast(dayStartUtc)); val x1 = x(a.toUtc.coerceAtMost(dayStartUtc + 86_400))
            if (a.band) drawRect(c.accent.copy(alpha = if (c.isDark) 0.16f else 0.12f), Offset(x0, top), Size((x1 - x0).coerceAtLeast(2.dp.toPx()), bottom - top))
            var seg = Path(); var open = false; var last = 0L
            for ((t, b) in a.line) {
                if (!open || t - last > 3 * 60) { if (open) drawPath(seg, c.accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)); seg = Path(); seg.moveTo(x(t), y(b)); open = true }
                else seg.lineTo(x(t), y(b))
                last = t
                // a minute on its own would draw nothing as a line
                drawCircle(c.accent, 1.dp.toPx(), Offset(x(t), y(b)))
            }
            if (open) drawPath(seg, c.accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        for ((t, b) in phoneMoving) drawCircle(c.accent, 2.5.dp.toPx(), Offset(x(t), y(b)))
        // under the line, so a trusted reading is never covered by one that isn't
        for ((t, b) in moving) drawCircle(c.heart.copy(alpha = if (c.isDark) 0.45f else 0.75f), 2.dp.toPx(), Offset(x(t), y(b)))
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
            drawCircle(c.background, 7.dp.toPx(), Offset(x(t), y(b)))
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
        band?.let { drawRoundRect(c.usual.copy(alpha = 0.4f), Offset(left, y(it.high)), Size(right - left, y(it.low) - y(it.high)), CornerRadius(6.dp.toPx())) }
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

/** One part of a score: its name and points, how much it counts, what was measured, and a bar of the points. */
@Composable
fun ContributorRow(name: String, value: Int?, detail: String, color: Color, weightPct: Int? = null) {
    val c = Panko.colors
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {
        contentDescription = "$name ${value?.let { "$it out of 100" } ?: "not known"}, $detail" }) {
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth()) {
            Text(name, style = Panko.type.bodyStrong, color = c.text, modifier = Modifier.weight(1f).alignByBaseline())
            // the points, then how much they count, so the parts can be added up
            Text(value?.toString() ?: "–", style = Panko.type.numberSmall, color = c.text, modifier = Modifier.alignByBaseline())
            if (weightPct != null) Text(" × $weightPct%", style = Panko.type.caption, color = c.textMuted, modifier = Modifier.alignByBaseline())
        }
        Text(detail, style = Panko.type.caption, color = c.textMuted)
        androidx.compose.foundation.layout.Spacer(Modifier.height(6.dp))
        // unknown parts stay empty
        ProgressBar((value ?: 0) / 100f, color, height = 6.dp)
    }
}
