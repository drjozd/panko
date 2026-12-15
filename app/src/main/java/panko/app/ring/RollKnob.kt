package panko.app.ring

/**
 * What the roll knob ([panko.core.RollDial]) turns, by preset: Music turns the phone's volume (media keys reach a cast
 * device too), TV remote the TV's volume over the Bluetooth remote, Reader scrolls a short way. Your own layout
 * turns the volume. Returns (step up, step down).
 */
object RollKnob {
    fun targets(preset: GesturePresets.Preset?): Pair<String, String> = when (preset) {
        GesturePresets.Preset.TV -> "hid_vol_up" to "hid_vol_down"
        GesturePresets.Preset.READER -> "scroll_down" to "scroll_up"
        else -> "vol_up" to "vol_down"
    }

    /** A line for the Gestures screen: what turning does right now. */
    fun describe(preset: GesturePresets.Preset?): String = when (preset) {
        GesturePresets.Preset.TV -> "the TV's volume"
        GesturePresets.Preset.READER -> "scrolling (needs Control other apps)"
        else -> "the volume"
    }
}
