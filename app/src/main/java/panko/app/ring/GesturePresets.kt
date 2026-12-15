package panko.app.ring

import panko.app.data.Prefs
import panko.core.PoseEngine

/**
 * Whole gesture layouts in one tap. Music is the out-of-the-box layout; TV remote is a d-pad with OK in the middle;
 * Reader scrolls short videos and pages (knock = next, tilt left + knock = previous, double knock = like).
 * Switching away from Music keeps your own layout so it can be put back (by hand, or when the TV disconnects or the
 * reader app goes to the background).
 *
 * Reader does in the app what the ring's own short-video mode (the `shortVideo` device setting, byte 11 of 0x1b) did
 * for the stock app, using Panko's knocks and the accessibility swipes; that ring setting itself stays as it is.
 */
object GesturePresets {
    enum class Preset(val label: String) { MUSIC("Music"), TV("TV remote"), READER("Reader") }

    /** Reader: swipes need Panko allowed to control other apps (Gestures › Control other apps). */
    val READER = linkedMapOf(
        PoseEngine.Command.CLICK to "swipe_up",          // knock at rest: next video or page
        PoseEngine.Command.RIGHT to "swipe_up",          // tilt right + knock: next
        PoseEngine.Command.LEFT to "swipe_down",         // tilt left + knock: previous
        PoseEngine.Command.SELECT to "vol_up", PoseEngine.Command.BACK to "vol_down",
        PoseEngine.Command.DOUBLE_KNOCK to "double_tap", // like
    )

    private val COMMANDS = PoseEngine.Command.values().filter { it != PoseEngine.Command.INPUT_ON && it != PoseEngine.Command.INPUT_OFF }

    fun layout(p: Preset): Map<PoseEngine.Command, String> = when (p) {
        Preset.MUSIC -> COMMANDS.associateWith { Actions.defaultFor(it) }
        Preset.TV -> Actions.TV_REMOTE
        Preset.READER -> READER
    }

    /** The preset the current layout matches, or null for your own. */
    fun current(prefs: Prefs): Preset? = Preset.values().firstOrNull { p -> layout(p).all { (c, id) -> prefs.action(c) == id } }

    /** Applies [p]. Going to TV from your own layout saves it first. Returns false if it was already in use. */
    fun apply(prefs: Prefs, p: Preset): Boolean {
        val was = current(prefs)
        if (was == p) return false
        if (p != Preset.MUSIC && prefs.savedActions == null) prefs.savedActions = save(prefs)   // Music or your own, to put back
        if (p == Preset.MUSIC) prefs.savedActions = null
        layout(p).forEach { (c, id) -> prefs.setAction(c, id) }
        if (p == Preset.TV || p == Preset.READER) { prefs.knockToConfirm = true; prefs.doubleKnockOn = true }
        // Music is the out-of-the-box setup, knocks included: no double knock, so a knock at rest runs at once
        if (p == Preset.MUSIC) { prefs.knockToConfirm = true; prefs.doubleKnockOn = false }
        return true
    }

    /** Puts back the layout saved when TV remote was switched on. Returns false if there was none. */
    fun restore(prefs: Prefs): Boolean {
        val saved = prefs.savedActions ?: return false
        for (kv in saved.split(";")) {
            val (k, v) = kv.split("=", limit = 2).takeIf { it.size == 2 } ?: continue
            when (k) {
                "knockOn" -> prefs.knockOn = v.toBoolean()
                "doubleKnockOn" -> prefs.doubleKnockOn = v.toBoolean()
                "knockToConfirm" -> prefs.knockToConfirm = v.toBoolean()
                else -> PoseEngine.Command.values().firstOrNull { it.name == k }?.let { prefs.setAction(it, v) }
            }
        }
        prefs.savedActions = null
        return true
    }

    private fun save(prefs: Prefs) = PoseEngine.Command.values().joinToString(";") { "${it.name}=${prefs.action(it)}" } +
        ";knockOn=${prefs.knockOn};doubleKnockOn=${prefs.doubleKnockOn};knockToConfirm=${prefs.knockToConfirm}"
}
