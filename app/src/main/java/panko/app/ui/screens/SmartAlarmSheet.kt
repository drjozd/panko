package panko.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import panko.app.R
import panko.app.data.AppSettings
import panko.app.ui.Format
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Pill
import panko.app.ui.components.SecondaryButton
import panko.app.ui.components.SettingRow
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.components.TimeDialPicker
import panko.app.ui.theme.Panko
import panko.core.WakeWindow
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale

data class SmartAlarmActions(
    val setOn: (Boolean) -> Unit = {},
    val setTime: (Int) -> Unit = {},
    val setWindow: (Int) -> Unit = {},
    val setDays: (Int) -> Unit = {},
    /** Opens Android's "Alarms and reminders" page for Panko. */
    val allowExact: () -> Unit = {},
    /** Opens Android's full-screen notifications page for Panko. */
    val allowFullScreen: () -> Unit = {},
)

private val DAY_LETTERS = listOf("M", "T", "W", "T", "F", "S", "S")

/** "06:30–07:00 · weekdays", or "Off", for rows that open the sheet. */
fun smartAlarmLine(s: AppSettings): String {
    if (!s.smartAlarmOn) return "Off"
    val days = when (s.smartAlarmDays and 0x7f) {
        0x7f -> "every day"; 0x1f -> "weekdays"; 0x60 -> "weekends"; 0 -> "no days chosen"
        else -> (0..6).filter { s.smartAlarmDays and (1 shl it) != 0 }.joinToString(" ") {
            java.time.DayOfWeek.of(it + 1).getDisplayName(TextStyle.SHORT, Locale.getDefault())
        }
    }
    return "${Format.clock(s.smartAlarmMin - s.smartAlarmWindow)}–${Format.clock(s.smartAlarmMin)} · $days"
}

/**
 * The smart alarm's settings: on/off, the latest wake time, the window before it and the days. Off by default. Says
 * plainly that the phone rings (the ring has no motor) and that it needs the ring connected to pick a good moment.
 */
@Composable
fun SmartAlarmSheet(s: AppSettings, canExact: Boolean, canFullScreen: Boolean, a: SmartAlarmActions, onDismiss: () -> Unit) {
    val c = Panko.colors
    var pickTime by remember { mutableStateOf(false) }
    DetailsSheet("Smart alarm", onDismiss) {
        PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            Text("Wakes you at a good moment in a window before your latest wake time: when you move, your heart rate rises, " +
                "or you look to be in light sleep. It always rings at the latest time. The ring has no vibration, so the phone rings; " +
                "it needs the ring on and connected overnight to pick the moment.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(vertical = Space.s))
            SwitchRow("Smart alarm", s.smartAlarmOn, if (s.smartAlarmOn) nextLine(s) else "Off", onChange = a.setOn)
            Hairline()
            SettingRow("Latest wake time", Format.clock(s.smartAlarmMin), "It rings by then whatever happens", icon = R.drawable.ic_timer) { pickTime = true }
            Hairline()
            Text("Window", style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.m))
            Text("How early it may wake you", style = Panko.type.caption, color = c.textMuted)
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s), modifier = Modifier.padding(vertical = Space.s)) {
                for (w in WakeWindow.WINDOWS) {
                    val on = w == s.smartAlarmWindow
                    Pill("$w min", color = if (on) c.onPrimary else c.text, background = if (on) c.primary else c.surfaceRaised) { a.setWindow(w) }
                }
            }
            Text("Days", style = Panko.type.body, color = c.text, modifier = Modifier.padding(top = Space.s))
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), modifier = Modifier.padding(vertical = Space.s)) {
                DAY_LETTERS.forEachIndexed { i, l ->
                    val on = s.smartAlarmDays and (1 shl i) != 0
                    Pill(l, color = if (on) c.onPrimary else c.text, background = if (on) c.primary else c.surfaceRaised) { a.setDays(s.smartAlarmDays xor (1 shl i)) }
                }
            }
            Text("On the ring while it rings: a knock snoozes ${panko.app.alarm.WakeAlarm.SNOOZE_MIN} minutes (up to ${panko.app.alarm.WakeAlarm.MAX_SNOOZES} times), " +
                "palm up and a knock dismisses. Dismissing marks the time you woke on that night.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(bottom = Space.s))
        }
        if (s.smartAlarmOn && (!canExact || !canFullScreen)) PankoCard {
            CardTitle(if (!canExact) "The alarm may not ring on time" else "Android needs to allow one more thing")
            if (!canExact) {
                Text("Android isn't letting Panko set exact alarms (Alarms and reminders is off). Until you allow it, the alarm " +
                    "can ring late, by minutes or more while the phone sleeps. Don't rely on it for now.", style = Panko.type.caption, color = c.warn,
                    modifier = Modifier.padding(top = Space.xs))
                Spacer(Modifier.height(Space.s))
                SecondaryButton("Allow alarms", Modifier.fillMaxWidth(), onClick = a.allowExact)
            }
            if (!canFullScreen) {
                Text("Full-screen notifications: without it the alarm shows as a notification, not over the lock screen.",
                    style = Panko.type.caption, color = c.warn, modifier = Modifier.padding(top = Space.s))
                Spacer(Modifier.height(Space.s))
                SecondaryButton("Allow full screen", Modifier.fillMaxWidth(), onClick = a.allowFullScreen)
            }
        }
    }
    if (pickTime) TimeDialPicker("Latest wake time", "The alarm rings by this time", s.smartAlarmMin,
        onSave = { a.setTime(it); pickTime = false }, onDismiss = { pickTime = false })
}

private fun nextLine(s: AppSettings): String {
    val next = WakeWindow.nextDeadline(ZonedDateTime.now(), s.smartAlarmMin, s.smartAlarmDays, s.alarmHandledUtc) ?: return "No days chosen"
    val day = next.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
    return "Next: $day, between ${Format.clock(s.smartAlarmMin - s.smartAlarmWindow)} and ${Format.clock(s.smartAlarmMin)}"
}
