package panko.app.data

import android.content.Context
import panko.core.FirmwareImage
import java.io.File

/**
 * Where Panko finds ring firmware to offer on its own:
 *  - inside the app (the .bin files in `assets/firmware`): each Panko release can carry the newest ring firmware;
 *  - a folder on the phone, `Android/data/io.usucap.panko/files/firmware/`, where a file copied over USB
 *    (`adb push x.bin /sdcard/Android/data/io.usucap.panko/files/firmware/`) is picked up the next time Panko looks.
 * A `.txt` beside a `.bin` (same name) holds what's new, in a line or two, for the update sheet.
 * Files that aren't valid firmware are left out (and named in the event log by the caller).
 */
class FirmwareLibrary(private val ctx: Context) {
    data class Entry(val image: FirmwareImage, val notes: String?, val source: String)

    private val prefs = ctx.getSharedPreferences("firmware", Context.MODE_PRIVATE)

    /** The folder on the phone Panko watches, created on first use. */
    val folder: File? get() = ctx.getExternalFilesDir("firmware")?.also { it.mkdirs() }

    /** Every valid firmware file Panko can see, and the files it had to skip (name → why). */
    fun scan(): Pair<List<Entry>, List<Pair<String, String>>> {
        val ok = mutableListOf<Entry>()
        val bad = mutableListOf<Pair<String, String>>()
        val assets = ctx.assets
        for (name in assets.list("firmware").orEmpty().filter { it.endsWith(".bin", true) }) {
            try {
                val img = FirmwareImage.parse(assets.open("firmware/$name").use { it.readBytes() })
                val notes = runCatching { assets.open("firmware/${name.dropLast(4)}.txt").use { it.readBytes().decodeToString() } }.getOrNull()
                ok += Entry(img, notes?.trim(), "Panko")
            } catch (e: Exception) { bad += name to (e.message ?: e.javaClass.simpleName) }
        }
        folder?.listFiles { f -> f.isFile && f.name.endsWith(".bin", true) && f.length() <= FirmwareImage.SLOT }?.forEach { f ->
            try {
                val img = FirmwareImage.parse(f.readBytes())
                val notes = File(f.parentFile, f.name.dropLast(4) + ".txt").takeIf { it.isFile }?.readText()
                ok += Entry(img, notes?.trim(), "phone")
            } catch (e: Exception) { bad += f.name to (e.message ?: e.javaClass.simpleName) }
        }
        return ok to bad
    }

    /** Labels the user put off with "Install later", while that still holds. */
    fun snoozed(nowMs: Long): Set<String> =
        prefs.all.entries.filter { (k, v) -> k.startsWith("later_") && (v as? Long ?: 0L) > nowMs }.map { it.key.removePrefix("later_") }.toSet()

    /** "Install later": don't ask about [label] again for [forMs]. */
    fun snooze(label: String, nowMs: Long, forMs: Long = LATER_MS) { prefs.edit().putLong("later_$label", nowMs + forMs).apply() }

    companion object {
        /** "Later" means tomorrow: the sheet comes back after a day if the ring still isn't updated. */
        const val LATER_MS = 24 * 3_600_000L
    }
}
