package panko.app.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import panko.app.ring.FirmwareUpdate
import panko.app.ring.FirmwareUpdate.Phase
import panko.app.ui.components.CardTitle
import panko.app.ui.components.PageHeader
import panko.app.ui.components.PankoCard
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.ProgressRing
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko

data class FirmwareActions(
    val cancel: () -> Unit = {},
    val retry: (() -> Unit)? = null,
    val pickAnother: () -> Unit = {},
    val done: () -> Unit = {},
    val back: () -> Unit = {},
)

/**
 * A firmware update as it happens: the overall progress, where it is in the five stages, packets sent, a live
 * transfer-speed graph and the packets themselves scrolling by. Stays useful afterwards: the outcome, in plain words.
 */
@Composable
fun FirmwareScreen(u: FirmwareUpdate, actions: FirmwareActions) {
    val c = Panko.colors
    val tint = when (u.phase) { Phase.FAILED -> c.bad; Phase.CANCELLED -> c.warn; Phase.DONE -> c.good; else -> c.primary }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = Space.gutter, end = Space.gutter, top = Space.l, bottom = Space.xxl),
        verticalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        item { PageHeader("Ring firmware", actions.back) }
        item {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(Space.s))
                val pct = (u.progress * 100).toInt()
                ProgressRing(if (u.phase == Phase.DONE) 100 else pct, tint, 196.dp, 14.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (u.phase == Phase.DONE) "✓" else "$pct%", style = Panko.type.display, color = c.text)
                        Text(phaseWord(u.phase), style = Panko.type.label, color = c.textMuted)
                    }
                }
                Spacer(Modifier.height(Space.l))
                Text(listOfNotNull(u.from, u.to.ifEmpty { null }).joinToString("  →  "), style = Panko.type.headline, color = c.text)
                Spacer(Modifier.height(Space.xs))
                Text(u.message, style = Panko.type.body, color = if (u.phase == Phase.FAILED) c.bad else c.textMuted, textAlign = TextAlign.Center)
            }
        }
        item { StageRow(u) }
        nowText(u)?.let { (title, body) -> item { NowCard(title, body, tint) } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                StatTile("Packets", "%,d".format(u.sentPackets), "of %,d".format(u.totalPackets), Modifier.weight(1f))
                StatTile("Speed", kb(u.speed), "KB a second", Modifier.weight(1f))
                StatTile("Time", clock(u.elapsedMs), eta(u), Modifier.weight(1f))
            }
        }
        item {
            PankoCard(padding = PaddingValues(Space.l)) {
                CardTitle("Transfer speed", trailing = u.speedHistory.maxOrNull()?.let { "peak ${kb(it)} KB/s" })
                Spacer(Modifier.height(Space.m))
                SpeedGraph(u.speedHistory, tint, live = u.phase == Phase.SENDING)
                Spacer(Modifier.height(Space.xs))
                Text("%,d of %,d bytes".format(u.sentBytes, u.totalBytes), style = Panko.type.caption, color = c.textMuted)
            }
        }
        if (u.recent.isNotEmpty() || u.running) item { PacketLog(u.recent, tint) }
        item {
            when {
                u.cancellable -> SecondaryButton("Stop the update", Modifier.fillMaxWidth(), tint = c.bad, onClick = actions.cancel)
                u.running -> Text("Keep the phone next to the ring: it is installing and will reconnect by itself.", style = Panko.type.caption,
                    color = c.textMuted, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                u.phase == Phase.DONE -> PrimaryButton("Done", Modifier.fillMaxWidth(), onClick = actions.done)
                else -> Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                    actions.retry?.let { PrimaryButton("Try again", Modifier.fillMaxWidth(), onClick = it) }
                    SecondaryButton("Pick another file", Modifier.fillMaxWidth(), onClick = actions.pickAnother)
                }
            }
        }
    }
}

/**
 * What the ring and Panko are doing right now, for the stages where nothing on the page moves: the wait for the link,
 * the ring's own check of the file (the progress ring sits at 100 % for as long as that takes), the install and the
 * wait for the ring to come back. Null while sending (the page is busy enough) and once it is over.
 */
private fun nowText(u: FirmwareUpdate): Pair<String, String>? = when (u.phase) {
    Phase.CONNECTING -> "Connecting to the ring" to
        "Panko opens a separate link to the ring for the update. This takes a few seconds. Keep the ring close to the phone."
    Phase.CHECKING -> "The ring is checking the file" to
        "Everything has been sent. The ring now reads the whole file back and checks it before it accepts the update. " +
        "This usually takes a few seconds and can take up to 45. Keep the ring close and Panko open. " +
        "Nothing has been installed yet."
    Phase.RESTARTING -> "The ring is installing ${u.to}" to
        "The file passed the ring's check. The ring is copying it into place and restarting, which takes about 10 seconds. " +
        "There is nothing to do: Panko reconnects by itself."
    Phase.REJOINING -> "Waiting for the ring to come back" to
        "The ring has restarted. Panko is reconnecting and will ask which firmware it runs now. This can take up to a minute."
    else -> null
}

/** [nowText] with a bar that keeps moving, so a long wait doesn't look like a frozen page. */
@Composable
private fun NowCard(title: String, body: String, tint: Color) {
    val c = Panko.colors
    PankoCard(padding = PaddingValues(Space.l)) {
        CardTitle(title)
        Spacer(Modifier.height(Space.s))
        LinearProgressIndicator(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape), color = tint, trackColor = c.surfaceRaised)
        Spacer(Modifier.height(Space.s))
        Text(body, style = Panko.type.body, color = c.textMuted)
    }
}

private fun phaseWord(p: Phase) = when (p) {
    Phase.IDLE -> "Ready"; Phase.CONNECTING -> "Connecting"; Phase.SENDING -> "Sending"; Phase.CHECKING -> "Checking"
    Phase.RESTARTING -> "Installing"; Phase.REJOINING -> "Reconnecting"; Phase.DONE -> "Done"; Phase.FAILED -> "Stopped"
    Phase.CANCELLED -> "Cancelled"
}

private fun kb(bytesPerS: Float) = "%.1f".format(bytesPerS / 1024f)
private fun clock(ms: Long): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }
private fun eta(u: FirmwareUpdate): String {
    if (u.phase != Phase.SENDING || u.speed < 50f) return "elapsed"
    val left = ((u.totalBytes - u.sentBytes) / u.speed).toInt()
    return "about ${clock(left * 1000L)} left"
}

/** Connect · Send · Check · Install · Back: done stages filled, the current one ringed. */
@Composable
private fun StageRow(u: FirmwareUpdate) {
    val c = Panko.colors
    val p = u.phase
    val stopped = p == Phase.FAILED || p == Phase.CANCELLED
    val stages = listOf("Connect", "Send", "Check", "Install", "Back")
    val at = when (p) {
        Phase.IDLE, Phase.CONNECTING -> 0; Phase.SENDING -> 1; Phase.CHECKING -> 2; Phase.RESTARTING -> 3
        Phase.REJOINING -> 4; Phase.DONE -> 5
        // where it stopped: before any data, while sending, or after (checking, or the ring not coming back)
        else -> when { u.sentBytes == 0 -> 0; u.sentBytes < u.totalBytes -> 1; else -> 2 }
    }
    PankoCard(padding = PaddingValues(horizontal = Space.m, vertical = Space.l)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            stages.forEachIndexed { i, name ->
                val done = at > i
                val now = at == i
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(when {
                        done -> c.good; now && stopped -> if (p == Phase.CANCELLED) c.warn else c.bad; now -> c.primary; else -> c.surfaceRaised }))
                    Spacer(Modifier.height(Space.xs))
                    Text(name, style = Panko.type.caption, color = if (done || now) c.text else c.textFaint)
                }
            }
        }
    }
}

@Composable
private fun StatTile(label: String, value: String, sub: String, modifier: Modifier) {
    val c = Panko.colors
    PankoCard(modifier, padding = PaddingValues(Space.m)) {
        Text(label, style = Panko.type.label, color = c.textMuted)
        Text(value, style = Panko.type.numberSmall, color = c.text, maxLines = 1)
        Text(sub, style = Panko.type.caption, color = c.textFaint, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The smoothed speed, one point every 200 ms, as a filled line that grows to the right while sending. */
@Composable
private fun SpeedGraph(points: List<Float>, color: Color, live: Boolean) {
    val c = Panko.colors
    Canvas(Modifier.fillMaxWidth().height(120.dp)) {
        val w = size.width; val h = size.height
        // faint guide lines at quarters
        for (i in 1..3) drawLine(c.outline, Offset(0f, h * i / 4), Offset(w, h * i / 4), 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        if (points.size < 2) return@Canvas
        val top = (points.maxOrNull() ?: 1f).coerceAtLeast(256f) * 1.15f
        // fit the whole transfer: spread the points over at least 150 slots so the line grows instead of squashing
        val slots = maxOf(points.size - 1, 150)
        fun x(i: Int) = w * i / slots
        fun y(v: Float) = h - h * (v / top)
        val line = Path().apply { points.forEachIndexed { i, v -> if (i == 0) moveTo(x(i), y(v)) else lineTo(x(i), y(v)) } }
        val area = Path().apply { addPath(line); lineTo(x(points.lastIndex), h); lineTo(0f, h); close() }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), color.copy(alpha = 0.02f))))
        drawPath(line, color, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (live) {
            val end = Offset(x(points.lastIndex), y(points.last()))
            drawCircle(color.copy(alpha = 0.25f), 9.dp.toPx(), end)
            drawCircle(color, 4.dp.toPx(), end)
        }
    }
}

/** The last packets sent, newest at the bottom, like a terminal. */
@Composable
private fun PacketLog(recent: List<FirmwareUpdate.Packet>, color: Color) {
    val c = Panko.colors
    PankoCard(padding = PaddingValues(Space.l), color = c.surfaceSunken) {
        CardTitle("Packets", trailing = "20 bytes each")
        Spacer(Modifier.height(Space.s))
        val mono = Panko.type.caption.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp)
        if (recent.isEmpty()) Text("Waiting for the first packet…", style = mono, color = c.textFaint)
        recent.forEachIndexed { i, p ->
            val newest = i == recent.lastIndex
            val alpha = 0.35f + 0.65f * (i + 1) / recent.size
            Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                Text("#%-5d".format(p.number), style = mono, color = (if (newest) color else c.textMuted).copy(alpha = alpha), modifier = Modifier.width(52.dp))
                Text("%05x".format(p.offset), style = mono, color = c.textFaint.copy(alpha = alpha), modifier = Modifier.width(48.dp))
                Text(p.hex, style = mono, color = c.text.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Clip)
            }
        }
    }
}
