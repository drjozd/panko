package panko.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneId
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Export = one zip with CSV files for every table plus a copy of the database itself.
 * Restore = put that database back (replaces everything on this phone).
 */
object Backup {
    fun export(ctx: Context, db: Db, uri: Uri) {
        ctx.contentResolver.openOutputStream(uri)?.use { export(ctx, db, it) }
    }

    /** Just the packet and event logs, as CSV, before they're cleared from the phone. */
    fun exportLogs(ctx: Context, db: Db, uri: Uri) {
        ctx.contentResolver.openOutputStream(uri)?.use { export(ctx, db, it, logsOnly = true) } ?: error("couldn't open the file")
    }

    fun export(ctx: Context, db: Db, os: java.io.OutputStream, logsOnly: Boolean = false) {
        val zone = ZoneId.systemDefault()
        fun iso(t: Long, ms: Boolean) = Instant.ofEpochMilli(if (ms) t else t * 1000).atZone(zone).toOffsetDateTime().toString()
        run {
            ZipOutputStream(os).use { zip ->
                // made-up data from the simulated ring is marked, so it can never be restored as yours
                if (db.databaseName == Db.DEMO_NAME) { zip.putNextEntry(ZipEntry(DEMO_MARKER)); zip.write("Simulated ring data".toByteArray()); zip.closeEntry() }
                fun csv(name: String, header: String, sql: String, row: (android.database.Cursor) -> String) {
                    if (logsOnly && name != "packets.csv" && name != "log.csv" && name != "reference-heart.csv" && name != "workouts.csv") return
                    zip.putNextEntry(ZipEntry(name))
                    val w = OutputStreamWriter(zip, Charsets.UTF_8)
                    w.write(header + "\n")
                    db.readableDatabase.rawQuery(sql, null).use { c -> while (c.moveToNext()) w.write(row(c) + "\n") }
                    w.flush(); zip.closeEntry()
                }
                csv("minutes.csv", "time,kind,value", "SELECT t, kind, v FROM minute ORDER BY kind, t") { c ->
                    "${iso(c.getLong(0), false)},${(MinuteKind.of(c.getInt(1))?.csvName ?: "kind${c.getInt(1)}")},${c.getInt(2)}" }
                csv("readings.csv", "time,kind,value1,value2,value3,note", "SELECT t, kind, v1, v2, v3, note FROM reading ORDER BY t") { c ->
                    "${iso(c.getLong(0), false)},${c.getString(1)},${c.getInt(2)},${c.getString(3) ?: ""},${c.getString(4) ?: ""},${quote(c.getString(5) ?: "")}" }
                csv("daily.csv", "day,steps,metres,kcal", "SELECT day, steps, metres, kcal FROM daily ORDER BY day") { c ->
                    "${c.getString(0)},${c.getInt(1)},${c.getInt(2)},${c.getInt(3)}" }
                csv("packets.csv", "time,direction,hex", "SELECT t, dir, hex FROM raw ORDER BY id") { c ->
                    "${iso(c.getLong(0), true)},${c.getString(1)},${c.getString(2)}" }
                csv("tags.csv", "day,time,tag", "SELECT day, t, name FROM tag ORDER BY t") { c ->
                    "${c.getString(0)},${iso(c.getLong(1), false)},${quote(c.getString(2))}" }
                // readings you typed in from other devices, with their context and the ring's chip at that moment
                csv("your-readings.csv", "time,kind,value,value2,unit,site,posture,context,note,ring_chip_c,entered",
                    "SELECT t, kind, v1, v2, site, posture, context, note, chip, entered FROM manual ORDER BY t") { c ->
                    val kind = panko.core.ManualReading.Kind.of(c.getString(1))
                    listOf(iso(c.getLong(0), false), c.getString(1), c.getDouble(2).toString(), if (c.isNull(3)) "" else c.getDouble(3).toString(),
                        kind?.unit ?: "", c.getString(4) ?: "", c.getString(5) ?: "", quote(c.getString(6) ?: ""), quote(c.getString(7) ?: ""),
                        if (c.isNull(8)) "" else c.getDouble(8).toString(), iso(c.getLong(9), false)).joinToString(",") }
                // your corrections to nights (Sleep › Fix this night), one row per change in the order made
                csv("not_worn.csv", "from,to,made", "SELECT a, b, t FROM not_worn ORDER BY a") { c -> "${c.getLong(0)},${c.getLong(1)},${c.getLong(2)}" }
                csv("night_edit.csv", "night,kind,from,to,made", "SELECT day, kind, a, b, t FROM night_edit ORDER BY id") { c ->
                    "${c.getString(0)},${c.getString(1)},${iso(c.getLong(2), false)},${iso(c.getLong(3), false)},${iso(c.getLong(4), false)}" }
                // a watch or strap worn beside the ring (Developer › Reference heart rate), and the workouts, to compare by time
                csv("reference-heart.csv", "time,bpm,device", "SELECT t, bpm, src FROM ref_hr ORDER BY t") { c ->
                    "${iso(c.getLong(0), true)},${c.getInt(1)},${quote(c.getString(2) ?: "")}" }
                csv("workouts.csv", "start,end,kind,steps,points", "SELECT t, t_end, kind, steps, points FROM workout ORDER BY t") { c ->
                    "${iso(c.getLong(0), false)},${iso(c.getLong(1), false)},${c.getString(2)},${c.getInt(3)},${quote(c.getString(4))}" }
                csv("log.csv", "time,message", "SELECT t, msg FROM log ORDER BY id") { c ->
                    "${iso(c.getLong(0), true)},${quote(c.getString(1))}" }
                if (logsOnly) return@use
                // the database itself, as a consistent snapshot even while the ring service writes
                val snap = File(ctx.cacheDir, "export.db"); snap.delete()
                val ok = try { db.writableDatabase.execSQL("VACUUM INTO ?", arrayOf(snap.path)); true } catch (e: Exception) { false }
                zip.putNextEntry(ZipEntry(Db.NAME))
                if (ok) FileInputStream(snap).use { it.copyTo(zip) } else {
                    // Android 10's SQLite has no VACUUM INTO. Fold the log into the main file, then hold the write lock
                    // while copying it: nothing can commit (or checkpoint) halfway through the copy.
                    val w = db.writableDatabase
                    w.rawQuery("PRAGMA wal_checkpoint(FULL)", null).use { it.moveToFirst() }
                    w.beginTransaction()
                    try { FileInputStream(ctx.getDatabasePath(db.databaseName)).use { it.copyTo(zip) } } finally { w.endTransaction() }
                }
                zip.closeEntry()
                snap.delete()
            }
        }
    }

    const val STAGED = "restore-staged.db"

    /** RFC 4180: quotes doubled, newlines kept inside the quotes, so a multi-line log message stays one row. */
    internal fun quote(s: String) = "\"" + s.replace("\"", "\"\"") + "\""
    private const val DEMO_MARKER = "simulated-ring.txt"

    /**
     * Stages the database inside an export zip; it replaces the local one when Panko next starts (the caller restarts
     * the process). Nothing is replaced unless the file is a healthy Panko database this version can open. Returns an
     * error message or null.
     */
    fun restore(ctx: Context, uri: Uri): String? =
        ctx.contentResolver.openInputStream(uri)?.use { restore(ctx, it) } ?: "Couldn't open that file"

    fun restore(ctx: Context, input: java.io.InputStream): String? {
        val tmp = File(ctx.filesDir, "restore.tmp")
        try {
            var found = false
            var demo = false
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    when (e.name) {
                        Db.NAME -> { tmp.outputStream().use { zip.copyTo(it) }; found = true }
                        DEMO_MARKER -> demo = true
                    }
                }
            }
            if (demo) return "That export is from the simulated ring, not your own data"
            if (!found) return "That file is not a Panko export (no ${Db.NAME} inside)"
            check(tmp)?.let { return it }
            if (!tmp.renameTo(File(ctx.filesDir, STAGED))) return "Could not stage the backup"
            return null
        } finally { tmp.delete() }
    }

    /**
     * Swaps a staged restore in, before anything opens the database (called at startup). The current database and
     * its WAL are set aside, not deleted, until the restored file has passed the same checks again; if it doesn't,
     * they go back untouched. Returns true if the restore took effect.
     */
    fun swapIn(ctx: Context, name: String = Db.NAME, verify: (File) -> String? = ::check): Boolean {
        val staged = File(ctx.filesDir, STAGED)
        if (!staged.exists()) return false
        if (verify(staged) != null) { staged.delete(); return false }
        val target = ctx.getDatabasePath(name)
        target.parentFile?.mkdirs()
        val parts = listOf("", "-wal", "-shm", "-journal")
        val kept = parts.associateWith { File(target.path + it + ".before-restore") }
        kept.values.forEach { it.delete() }
        for (p in parts) { val f = File(target.path + p); if (f.exists() && !f.renameTo(kept.getValue(p))) { undo(target, kept); staged.delete(); return false } }
        val moved = staged.renameTo(target) || runCatching { staged.copyTo(target, overwrite = true); staged.delete() }.isSuccess
        if (moved && verify(target) == null) { kept.values.forEach { it.delete() }; return true }
        undo(target, kept); staged.delete()
        return false
    }

    private fun undo(target: File, kept: Map<String, File>) {
        listOf("", "-wal", "-shm", "-journal").forEach { File(target.path + it).delete() }
        for ((p, f) in kept) if (f.exists()) f.renameTo(File(target.path + p))
    }

    /** Null if [f] is a Panko database this version can open, otherwise why not. Never modifies or deletes [f]. */
    internal fun check(f: File): String? {
        val header = f.inputStream().use { val b = ByteArray(16); it.read(b); String(b, Charsets.US_ASCII) }
        if (!header.startsWith("SQLite format 3")) return "The database in that file is damaged"
        return try {
            // a no-op error handler: Android's default one deletes a file it finds corrupt
            SQLiteDatabase.openDatabase(f.path, null, SQLiteDatabase.OPEN_READONLY) { }.use { d ->
                val version = d.version
                val tables = d.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
                    buildSet { while (c.moveToNext()) add(c.getString(0)) } }
                val healthy = d.rawQuery("PRAGMA quick_check", null).use { c -> c.moveToFirst() && c.getString(0) == "ok" }
                when {
                    !tables.containsAll(listOf("minute", "reading", "daily", "raw", "log")) -> "That database isn't one of Panko's"
                    version > Db.VERSION -> "That backup is from a newer Panko. Update Panko first, then restore."
                    version < 1 -> "That database isn't one of Panko's"
                    !healthy -> "The database in that file is damaged"
                    else -> null
                }
            }
        } catch (e: Exception) { "The database in that file can't be opened (${e.message})" }
    }
}
