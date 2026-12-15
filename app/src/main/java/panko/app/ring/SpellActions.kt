package panko.app.ring

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import panko.app.data.Db
import panko.app.data.Prefs
import panko.core.PoseEngine
import panko.core.SpellEngine

/**
 * What a spell can do: every gesture action ([Actions], the Bluetooth remote's keys included), plus switching a
 * preset ([GesturePresets]), Do Not Disturb (the sleep automations' switch, needs Do Not Disturb access) and telling
 * automation apps (the `panko.GESTURE` broadcast with the extra "spell").
 */
object SpellActions {
    val EXTRA = listOf(
        Actions.Action("preset_tv_toggle", "TV remote preset on or off"),
        Actions.Action("preset_music", "Preset: Music"),
        Actions.Action("preset_reader", "Preset: Reader"),
        Actions.Action("dnd_toggle", "Do Not Disturb on or off"),
        Actions.Action("spell_broadcast", "Tell automation apps"),
    )

    val all: List<Actions.Action> get() = Actions.all + EXTRA

    fun label(id: String) = all.firstOrNull { it.id == id }?.label ?: id

    /** Runs [spell]'s action on the main thread. [reload] re-reads gesture settings after a preset change. */
    fun run(ctx: Context, prefs: Prefs, db: Db, spell: SpellEngine.Spell, reload: () -> Unit) {
        val id = spell.action
        // every spell is told to automation apps when "Tell automation apps" is on; "Tell automation apps" as the action always
        if (prefs.broadcastGestures || id == "spell_broadcast")
            try { ctx.sendBroadcast(Intent("panko.GESTURE").putExtra("spell", spell.name).putExtra("action", id)) } catch (_: Exception) {}
        when (id) {
            "spell_broadcast", Actions.NONE -> {}
            "preset_tv_toggle" -> {
                if (GesturePresets.current(prefs) == GesturePresets.Preset.TV) { if (!GesturePresets.restore(prefs)) GesturePresets.apply(prefs, GesturePresets.Preset.MUSIC) }
                else GesturePresets.apply(prefs, GesturePresets.Preset.TV)
                reload()
            }
            "preset_music" -> { GesturePresets.apply(prefs, GesturePresets.Preset.MUSIC); reload() }
            "preset_reader" -> { GesturePresets.apply(prefs, GesturePresets.Preset.READER); reload() }
            "dnd_toggle" -> {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                if (!nm.isNotificationPolicyAccessGranted) { db.log("Spell '${spell.name}': no Do Not Disturb access"); return }
                try {
                    nm.setInterruptionFilter(if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL)
                        NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
                } catch (e: SecurityException) { db.log("Spell '${spell.name}': Do Not Disturb refused (${e.message})") }
            }
            else -> if (!Actions.run(ctx, id, PoseEngine.Command.CLICK)) db.log(Actions.whyNot(id))
        }
    }
}
