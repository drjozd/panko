package panko.app.ring

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import panko.core.PoseEngine

/**
 * What a gesture command does. Media and volume work everywhere with no extra permission;
 * navigation and swipes need Panko's accessibility service switched on in Android settings.
 * With "Tell automation apps" on, every command is also broadcast as `panko.GESTURE` (extra "command") for Tasker;
 * off by default, since any app can listen to it.
 */
object Actions {
    const val NONE = "none"

    data class Action(val id: String, val label: String, val needsAccessibility: Boolean = false)

    val all = listOf(
        Action(NONE, "Nothing"),
        Action("media_play_pause", "Play / pause"),
        Action("media_next", "Next track"),
        Action("media_prev", "Previous track"),
        Action("vol_up", "Volume up"),
        Action("vol_down", "Volume down"),
        Action("nav_back", "Back", true),
        Action("nav_home", "Home", true),
        Action("nav_recents", "Recent apps", true),
        Action("nav_notifications", "Notifications", true),
        Action("swipe_up", "Swipe up (next video)", true),
        Action("swipe_down", "Swipe down (previous video)", true),
        Action("swipe_left", "Swipe left", true),
        Action("swipe_right", "Swipe right", true),
        Action("tap_center", "Tap screen centre", true),
        Action("double_tap", "Double-tap screen (like)", true),
    ) + HidRemote.ACTIONS.map { (id, label) -> Action(id, label) }

    /** Why [id] couldn't run, for the event log. */
    fun whyNot(id: String) = if (id.startsWith("hid_")) "Action '${label(id)}': the Bluetooth remote isn't connected to anything"
        else "Action '${label(id)}' needs Panko's accessibility service"

    /**
     * Gestures as a TV remote: tilt and knock for the four arrows (fingers up/down = up/down), a knock at rest is OK,
     * a double knock at rest is Back.
     */
    val TV_REMOTE = linkedMapOf(
        PoseEngine.Command.LEFT to "hid_left", PoseEngine.Command.RIGHT to "hid_right",
        PoseEngine.Command.SELECT to "hid_up", PoseEngine.Command.BACK to "hid_down",
        PoseEngine.Command.CLICK to "hid_ok", PoseEngine.Command.DOUBLE_KNOCK to "hid_back",
    )

    fun label(id: String) = all.firstOrNull { it.id == id }?.label ?: id

    fun defaultFor(cmd: PoseEngine.Command): String = when (cmd) {
        PoseEngine.Command.LEFT -> "media_prev"
        PoseEngine.Command.RIGHT -> "media_next"
        // a music remote out of the box, needing no extra permission: one gesture per action
        PoseEngine.Command.SELECT -> "vol_up"
        PoseEngine.Command.BACK -> "vol_down"
        PoseEngine.Command.CLICK -> "media_play_pause"
        PoseEngine.Command.DOUBLE_KNOCK -> "media_next"
        else -> NONE
    }

    /** Runs [id]. Returns false if it needs the accessibility service and that is off. */
    fun run(ctx: Context, id: String, cmd: PoseEngine.Command, broadcast: Boolean = false): Boolean {
        if (broadcast) ctx.sendBroadcast(Intent("panko.GESTURE").putExtra("command", cmd.name).putExtra("action", id))
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        fun media(code: Int) {
            val now = SystemClock.uptimeMillis()
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            am.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        }
        when (id) {
            NONE -> {}
            "media_play_pause" -> media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "media_next" -> media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "media_prev" -> media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            // "suggested" stream: when something is casting (a Chromecast, a cast speaker) Android sends it to that device,
            // exactly like the phone's own volume buttons; otherwise it changes the media volume here
            "vol_up" -> am.adjustSuggestedStreamVolume(AudioManager.ADJUST_RAISE, AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI)
            "vol_down" -> am.adjustSuggestedStreamVolume(AudioManager.ADJUST_LOWER, AudioManager.STREAM_MUSIC, AudioManager.FLAG_SHOW_UI)
            else -> {
                // keys for the TV or computer Panko is connected to as a Bluetooth remote
                if (id.startsWith("hid_")) return (ctx.applicationContext as panko.app.PankoApp).remote.send(id)
                val svc = PankoAccessibility.instance ?: return false
                return svc.perform(id)
            }
        }
        return true
    }
}

/** Optional accessibility service: lets ring gestures press Back/Home and swipe on any app. */
class PankoAccessibility : AccessibilityService() {
    companion object {
        @Volatile var instance: PankoAccessibility? = null
    }

    override fun onServiceConnected() { instance = this }
    // without the service nobody sees the app in front change: forget it (drops the camera knock and app presets)
    override fun onUnbind(intent: Intent?): Boolean { instance = null; ForegroundApp.clear(); return super.onUnbind(intent) }
    override fun onDestroy() { instance = null; ForegroundApp.clear(); super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // the app in front, for automatic presets and the camera knock (window changes only; no content is read here)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) event.packageName?.toString()?.let { ForegroundApp.seen(it) }
    }

    /**
     * The camera knock: a tap where camera apps put the shutter (bottom centre upright, right edge sideways). Panko
     * still reads nothing on the screen, so it can't look for the button; this fits the usual camera apps.
     */
    fun pressShutter(): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
        return if (h >= w) swipe(w / 2, h * 0.86f, w / 2, h * 0.86f, 60) else swipe(w * 0.9f, h / 2, w * 0.9f, h / 2, 60)
    }
    override fun onInterrupt() {}

    fun perform(id: String): Boolean {
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
        return when (id) {
            "nav_back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "nav_home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "nav_recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "nav_notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "swipe_up" -> swipe(w / 2, h * 0.75f, w / 2, h * 0.25f)
            "swipe_down" -> swipe(w / 2, h * 0.25f, w / 2, h * 0.75f)
            "swipe_left" -> swipe(w * 0.8f, h / 2, w * 0.2f, h / 2)
            "swipe_right" -> swipe(w * 0.2f, h / 2, w * 0.8f, h / 2)
            // the roll knob in Reader: a short drag, about a fifth of the screen (not listed as a gesture action)
            "scroll_down" -> swipe(w / 2, h * 0.6f, w / 2, h * 0.4f, 150)
            "scroll_up" -> swipe(w / 2, h * 0.4f, w / 2, h * 0.6f, 150)
            "tap_center" -> swipe(w / 2, h / 2, w / 2, h / 2, 60)
            // two quick taps a little above the middle: "like" in short-video apps, zoom in some readers
            "double_tap" -> doubleTap(w / 2, h * 0.45f)
            else -> false
        }
    }

    private fun doubleTap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(p, 0, 40))
            .addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 140, 40)).build()
        return dispatchGesture(g, null, null)
    }

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 250): Boolean {
        val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        return dispatchGesture(g, null, null)
    }
}
