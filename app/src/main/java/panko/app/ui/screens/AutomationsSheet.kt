package panko.app.ui.screens

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import panko.app.data.AppSettings
import panko.app.ring.SleepAutomations
import panko.app.ui.components.CardTitle
import panko.app.ui.components.Hairline
import panko.app.ui.components.PankoCard
import panko.app.ui.components.Space
import panko.app.ui.components.SwitchRow
import panko.app.ui.theme.Panko

data class AutomationsActions(
    val setPauseMedia: (Boolean) -> Unit = {},
    val setRemotePause: (Boolean) -> Unit = {},
    /** Turns it on, or opens Android's Do Not Disturb access page first when Panko doesn't have it. */
    val setDnd: (Boolean) -> Unit = {},
    val setBroadcast: (Boolean) -> Unit = {},
)

/** "2 on" or "Off", for the row that opens the sheet. */
fun automationsLine(s: AppSettings): String {
    val n = listOf(s.autoPauseMedia, s.autoRemotePause, s.autoDnd, s.autoBroadcast).count { it }
    return if (n == 0) "Off" else "$n on"
}

/**
 * The sleep automations ([SleepAutomations]): what happens when Panko sees you fall asleep or wake. All off by default.
 * Says plainly that the moment is an estimate and comes late (about 15 to 30 minutes after you drift off).
 */
@Composable
fun AutomationsSheet(s: AppSettings, dndAccess: Boolean, a: AutomationsActions, onDismiss: () -> Unit) {
    val c = Panko.colors
    DetailsSheet("Automations", onDismiss) {
        PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            Text("When the ring sees you've fallen asleep (about 15 minutes still with a calm heart rate, in or near your night) " +
                "or woken up (moving again), Panko can do these for you. It's an estimate and comes a little late; nothing " +
                "happens while the ring is off your finger or charging.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(vertical = Space.s))
            CardTitle("When you fall asleep", Modifier.padding(top = Space.s, bottom = Space.xs))
            SwitchRow("Pause the phone's media", s.autoPauseMedia, "Pauses music or a video playing on this phone",
                onChange = a.setPauseMedia)
            Hairline()
            SwitchRow("Pause the TV", s.autoRemotePause, "Presses pause on the TV or computer Panko is connected to as a Bluetooth remote",
                enabled = s.remoteOn || s.autoRemotePause, onChange = a.setRemotePause)
            Hairline()
            SwitchRow("Do Not Disturb", s.autoDnd,
                if (s.autoDnd && !dndAccess) "Waiting for Do Not Disturb access: switch off and on to open Android's page"
                else "On while you sleep and off when you wake, only if Panko turned it on. Needs Do Not Disturb access, which Android's next screen asks for",
                onChange = a.setDnd)
        }
        PankoCard(padding = PaddingValues(horizontal = Space.xl, vertical = Space.m)) {
            CardTitle("For automation apps", Modifier.padding(top = Space.s, bottom = Space.xs))
            SwitchRow("Tell other apps", s.autoBroadcast,
                "Sends fell asleep, woke up, ring off and ring on as Android broadcasts for Tasker or Home Assistant. Any app on the phone can receive them",
                onChange = a.setBroadcast)
            Text("${SleepAutomations.ACTION_FELL_ASLEEP}\n${SleepAutomations.ACTION_WOKE_UP}\n${SleepAutomations.ACTION_RING_OFF}\n${SleepAutomations.ACTION_RING_ON}\n" +
                "Each carries \"utc\": when it happened, in seconds.",
                style = Panko.type.caption, color = c.textMuted, modifier = Modifier.padding(vertical = Space.s))
        }
    }
}
