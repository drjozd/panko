package panko.app.alarm

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import panko.app.ui.components.PrimaryButton
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.Space
import panko.app.ui.theme.Panko
import panko.app.ui.theme.PankoTheme
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** The ringing alarm, over the lock screen: a sunrise that brightens over a minute, Snooze and Dismiss. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true); setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            val ringing by WakeAlarm.ringing.collectAsStateWithLifecycle()
            // nothing ringing (dismissed elsewhere, or opened late): nothing to show
            LaunchedEffect(ringing) { if (ringing == null) finish() }
            val animations = remember { panko.app.data.Prefs(this).animations }
            PankoTheme(dark = true) {
                androidx.compose.runtime.CompositionLocalProvider(panko.app.ui.components.LocalAnimations provides animations) {
                    ringing?.let { r -> AlarmScreen(r, onSnooze = { WakeAlarm.snooze(this) }, onDismiss = { WakeAlarm.dismiss(this) }) }
                }
            }
        }
    }
}

@Composable
private fun AlarmScreen(r: WakeAlarm.Ringing, onSnooze: () -> Unit, onDismiss: () -> Unit) {
    // night blue to dawn over the minute the sound takes to rise
    // with animations off (Settings, or the phone's own switch) it is dawn from the start
    val moving = panko.app.ui.components.animationsOn()
    val dawn = remember { Animatable(if (moving) 0f else 1f) }
    LaunchedEffect(Unit) { if (moving) dawn.animateTo(1f, tween(60_000, easing = LinearEasing)) }
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalTime.now(); delay(1_000) } }
    val f = dawn.value
    val sky = Brush.verticalGradient(listOf(
        lerp(Color(0xFF0B1026), Color(0xFF5B7DB8), f),
        lerp(Color(0xFF1A1540), Color(0xFFF2A65A), f),
        lerp(Color(0xFF2A1B3D), Color(0xFFFFD58A), f),
    ))
    val ink = lerp(Color.White, Color(0xFF1C1B1F), (f - 0.6f).coerceAtLeast(0f) / 0.4f)
    Box(Modifier.fillMaxSize().background(sky).safeDrawingPadding().padding(Space.gutter)) {
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), color = ink, style = Panko.type.display.copy(fontSize = 72.sp, lineHeight = 80.sp))
            Text("Good morning", color = ink, style = Panko.type.title)
            Spacer(Modifier.height(Space.s))
            Text(r.reason, color = ink.copy(alpha = 0.8f), style = Panko.type.body, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Space.xxl))
            Text(if (r.snoozesLeft > 0) "On the ring: knock to snooze, palm up and knock to dismiss" else "On the ring: palm up and knock to dismiss",
                color = ink.copy(alpha = 0.8f), style = Panko.type.caption, textAlign = TextAlign.Center)
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Space.s)) {
            if (r.snoozesLeft > 0) SecondaryButton("Snooze ${WakeAlarm.SNOOZE_MIN} min (${r.snoozesLeft} left)", Modifier.fillMaxWidth(), onClick = onSnooze)
            PrimaryButton("Dismiss", Modifier.fillMaxWidth().height(64.dp), onClick = onDismiss)
        }
    }
}
