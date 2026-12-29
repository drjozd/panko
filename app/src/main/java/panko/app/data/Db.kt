package panko.app.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import panko.core.ManualReading
import java.time.LocalDate

/**
 * Everything Panko knows lives in one SQLite file on the phone (panko.db). Nothing leaves the phone unless you
 * export it.
 *
 *  raw      every packet sent to / received from the ring, verbatim (re-analysable later)
 *  minute   one value per (kind, minute): steps, ring sleep code, heart rate, motion
 *  reading  spot measurements and other one-off values
 *  daily    the ring's own day totals (steps, metres, kcal)
 *  tag      things you noted about a day ("coffee", "late workout")
 *  manual   readings you took with another device and typed in, with their context ([ManualReading])
 *  not_worn    stretches you marked as "ring not worn" ([NotWorn]); their readings are left out, not deleted
 *  night_edit  your corrections to a night's times ([panko.core.NightEdits]), one row per change
 *  log      human-readable event log
 */
class Db(ctx: Context, name: String = NAME, private val historyComplete: () -> Long) : SQLiteOpenHelper(ctx, name, null, VERSION), panko.app.ring.SessionStore {
    companion object {
        const val NAME = "panko.db"
        /** The simulated ring writes here, so trying demo mode never mixes made-up data into yours. */
        const val DEMO_NAME = "panko-demo.db"
        const val VERSION = 5
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE raw (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, dir TEXT NOT NULL, hex TEXT NOT NULL)")
        db.execSQL("CREATE INDEX raw_t ON raw(t)")
        db.execSQL("CREATE TABLE minute (kind INTEGER NOT NULL, t INTEGER NOT NULL, v INTEGER NOT NULL, PRIMARY KEY(kind, t))")
        db.execSQL("CREATE TABLE reading (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, kind TEXT NOT NULL, v1 INTEGER, v2 INTEGER, v3 INTEGER, note TEXT)")
        db.execSQL("CREATE INDEX reading_kt ON reading(kind, t)")
        db.execSQL("CREATE TABLE daily (day TEXT PRIMARY KEY, t INTEGER NOT NULL, steps INTEGER, metres INTEGER, kcal INTEGER)")
        db.execSQL("CREATE TABLE log (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, msg TEXT NOT NULL)")
        createTags(db)
        createManual(db)
        createNightEdits(db)
        createNotWorn(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createTags(db)
        if (oldVersion < 3) createManual(db)
        if (oldVersion < 4) createNightEdits(db)
        if (oldVersion < 5) createNotWorn(db)
    }

    private fun createNotWorn(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE not_worn (id INTEGER PRIMARY KEY AUTOINCREMENT, a INTEGER NOT NULL, b INTEGER NOT NULL, t INTEGER NOT NULL)")
    }

    /** Marks [n] as not worn. Returns its id. */
    fun addNotWorn(n: NotWorn, madeUtc: Long): Long = writableDatabase.insert("not_worn", null, ContentValues().apply {
        put("a", n.fromUtc); put("b", n.toUtc); put("t", madeUtc)
    })

    /** Takes a "not worn" mark away again: the readings of that stretch are back. */
    fun removeNotWorn(id: Long) { writableDatabase.delete("not_worn", "id=?", arrayOf(id.toString())) }

    override fun notWorn(fromUtc: Long, toUtc: Long): List<NotWorn> {
        val out = ArrayList<NotWorn>()
        readableDatabase.rawQuery("SELECT id, a, b FROM not_worn WHERE b > ? AND a < ? ORDER BY a, id", arrayOf(fromUtc.toString(), toUtc.toString())).use { c ->
            while (c.moveToNext()) out += NotWorn(c.getLong(1), c.getLong(2), c.getLong(0))
        }
        return out
    }

    private fun createNightEdits(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE night_edit (id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT NOT NULL, kind TEXT NOT NULL, a INTEGER NOT NULL, b INTEGER NOT NULL, t INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX night_edit_day ON night_edit(day)")
    }

    /** Saves one correction to a night. Returns its id. */
    fun addNightEdit(e: panko.core.NightEdits.Edit): Long = writableDatabase.insert("night_edit", null, ContentValues().apply {
        put("day", e.date.toString()); put("kind", e.kind.key); put("a", e.aUtc); put("b", e.bUtc); put("t", e.madeUtc)
    })

    /** Undo: removes the last correction to the night of [day]. */
    fun undoNightEdit(day: LocalDate) {
        val last = nightEdits(day).lastOrNull() ?: return
        writableDatabase.delete("night_edit", "id=?", arrayOf(last.id.toString()))
    }

    /** Reset to detected: removes every correction to the night of [day]. */
    fun resetNight(day: LocalDate) { writableDatabase.delete("night_edit", "day=?", arrayOf(day.toString())) }

    override fun nightEdits(date: LocalDate): List<panko.core.NightEdits.Edit> {
        val out = ArrayList<panko.core.NightEdits.Edit>()
        readableDatabase.rawQuery("SELECT id, kind, a, b, t FROM night_edit WHERE day=? ORDER BY id", arrayOf(date.toString())).use { c ->
            while (c.moveToNext()) {
                val kind = panko.core.NightEdits.Kind.of(c.getString(1)) ?: continue
                out += panko.core.NightEdits.Edit(date, kind, c.getLong(2), c.getLong(3), c.getLong(0), c.getLong(4))
            }
        }
        return out
    }

    private fun createManual(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE manual (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, kind TEXT NOT NULL, v1 REAL NOT NULL, v2 REAL, " +
            "site TEXT, posture TEXT, context TEXT, note TEXT, chip REAL, entered INTEGER NOT NULL)")
        db.execSQL("CREATE INDEX manual_t ON manual(t)")
    }

    private fun createTags(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE tag (id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT NOT NULL, t INTEGER NOT NULL, name TEXT NOT NULL)")
        db.execSQL("CREATE INDEX tag_day ON tag(day)")
    }

    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }

    /** Tables made on open rather than by version: workouts. */
    override fun onOpen(db: SQLiteDatabase) { createWorkouts(db); createReferenceHeart(db) }

    // ---- workouts ([panko.core.Workout]): made on open, so the version stays ----

    /** Heart rate from a watch or chest strap worn beside the ring ([panko.app.ring.ReferenceHeart]): phone time in ms, value, device. */
    private fun createReferenceHeart(d: SQLiteDatabase) {
        if (d.isReadOnly) return
        d.execSQL("CREATE TABLE IF NOT EXISTS ref_hr (t INTEGER PRIMARY KEY, bpm INTEGER NOT NULL, src TEXT)")
    }

    fun putReferenceHeart(tMs: Long, bpm: Int, source: String?) {
        writableDatabase.insertWithOnConflict("ref_hr", null, ContentValues().apply { put("t", tMs); put("bpm", bpm); put("src", source) }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun createWorkouts(d: SQLiteDatabase) {
        if (d.isReadOnly) return
        d.execSQL("CREATE TABLE IF NOT EXISTS workout (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, t_end INTEGER NOT NULL, " +
            "kind TEXT NOT NULL, steps INTEGER NOT NULL, points TEXT NOT NULL)")
    }

    override fun putWorkout(w: panko.core.Workout.Record) {
        writableDatabase.insert("workout", null, ContentValues().apply {
            put("t", w.startUtc); put("t_end", w.endUtc); put("kind", w.kind.name); put("steps", w.steps); put("points", panko.core.Workout.encode(w.points))
        })
    }

    /** The latest workouts, newest first. */
    fun workouts(limit: Int = 20): List<panko.core.Workout.Record> =
        workoutRows("SELECT id, t, t_end, kind, steps, points FROM workout ORDER BY t DESC LIMIT ?", arrayOf(limit.toString()))

    override fun workouts(fromUtc: Long, toUtc: Long): List<panko.core.Workout.Record> =
        workoutRows("SELECT id, t, t_end, kind, steps, points FROM workout WHERE t < ? AND t_end > ? ORDER BY t", arrayOf(toUtc.toString(), fromUtc.toString()))

    private fun workoutRows(sql: String, args: Array<String>): List<panko.core.Workout.Record> {
        val out = ArrayList<panko.core.Workout.Record>()
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val kind = panko.core.Workout.Kind.entries.firstOrNull { it.name == c.getString(3) } ?: panko.core.Workout.Kind.OTHER
                out += panko.core.Workout.Record(c.getLong(0), kind, c.getLong(1), c.getLong(2), panko.core.Workout.decode(c.getString(5)), c.getInt(4))
            }
        }
        return out
    }

    // ---- writes ----------------------------------------------------------------------------

    // The two debug logs never throw: they are written from error handlers all over the app, and a full disk or a
    // database closed for a restart must not turn "note what went wrong" into a second failure.

    override fun raw(dir: String, hex: String, tMs: Long) {
        try { writableDatabase.insert("raw", null, ContentValues().apply { put("t", tMs); put("dir", dir); put("hex", hex) }) }
        catch (e: Exception) { android.util.Log.w("Panko", "Packet not logged: ${e.javaClass.simpleName}: ${e.message}") }
    }

    override fun log(msg: String) {
        android.util.Log.i("Panko", msg)
        try { writableDatabase.insert("log", null, ContentValues().apply { put("t", System.currentTimeMillis()); put("msg", msg) }) }
        catch (e: Exception) { android.util.Log.w("Panko", "Event not logged: ${e.javaClass.simpleName}: ${e.message}") }
    }

    /**
     * Stretches the ring is known to have lain unworn while it logged sleep and heart rates anyway (firmware before
     * 1.209). Sleep codes and heart rates inside them are not stored, however often a sync sends them again.
     */
    @Volatile var unworn: List<LongRange> = emptyList()

    /** Upserts minute values; a later sync of the same minute replaces the earlier value. */
    override fun putMinutes(kind: MinuteKind, values: List<Pair<Long, Int>>) {
        @Suppress("NAME_SHADOWING")
        val values = if ((kind == MinuteKind.SLEEP_CODE || kind == MinuteKind.HEART_RATE) && unworn.isNotEmpty())
            values.filter { (t, _) -> unworn.none { t in it } } else values
        if (values.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val st = db.compileStatement("INSERT OR REPLACE INTO minute(kind, t, v) VALUES (?, ?, ?)")
            for ((t, v) in values) {
                st.bindLong(1, kind.code.toLong()); st.bindLong(2, t); st.bindLong(3, v.toLong()); st.executeInsert(); st.clearBindings()
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    override fun putReading(kind: ReadingKind, tUtc: Long, v1: Int, v2: Int?, v3: Int?, note: String?) {
        writableDatabase.insert("reading", null, ContentValues().apply {
            put("t", tUtc); put("kind", kind.key); put("v1", v1); v2?.let { put("v2", it) }; v3?.let { put("v3", it) }; note?.let { put("note", it) }
        })
    }

    /** Day totals only ever grow during a day (the ring's counter can restart after a reboot). */
    override fun putDaily(day: LocalDate, tUtc: Long, totals: DailyTotals) {
        val old = dailyTotals(day)
        writableDatabase.insertWithOnConflict("daily", null, ContentValues().apply {
            put("day", day.toString()); put("t", tUtc)
            put("steps", maxOf(totals.steps, old?.steps ?: 0)); put("metres", maxOf(totals.metres, old?.metres ?: 0))
            put("kcal", maxOf(totals.kcal, old?.kcal ?: 0))
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun addTag(day: LocalDate, name: String, tUtc: Long): Long =
        writableDatabase.insert("tag", null, ContentValues().apply { put("day", day.toString()); put("t", tUtc); put("name", name.trim()) })

    fun removeTag(id: Long) { writableDatabase.delete("tag", "id=?", arrayOf(id.toString())) }

    /** Saves a reading you typed in; a non-zero [ManualReading.id] replaces that entry. Returns its id. */
    fun putManual(r: ManualReading): Long {
        val v = ContentValues().apply {
            if (r.id != 0L) put("id", r.id)
            put("t", r.utc); put("kind", r.kind.key); put("v1", r.value); r.value2?.let { put("v2", it) }
            r.site?.let { put("site", it.key) }; r.posture?.let { put("posture", it.key) }
            put("context", r.contextKeys); put("note", r.note.trim()); r.ringChip?.let { put("chip", it) }; put("entered", r.enteredUtc)
        }
        return writableDatabase.insertWithOnConflict("manual", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun removeManual(id: Long) { writableDatabase.delete("manual", "id=?", arrayOf(id.toString())) }

    /** The packet and event logs are for debugging; keep [keepDays] of them. Health data is never pruned. */
    override fun prune(keepDays: Int) {
        val cutoffMs = System.currentTimeMillis() - keepDays * 86_400_000L
        writableDatabase.delete("raw", "t<?", arrayOf(cutoffMs.toString()))
        writableDatabase.delete("log", "t<?", arrayOf(cutoffMs.toString()))
    }

    /**
     * What Panko's database takes on this phone, split into health data and the two debug logs. SQLite can't report
     * per-table sizes on Android, so the file size is shared out in proportion to each part's estimated bytes.
     */
    fun storageUse(): StorageUse {
        val r = readableDatabase
        fun q(sql: String): LongArray = r.rawQuery(sql, null).use { c -> if (c.moveToFirst()) LongArray(c.columnCount) { c.getLong(it) } else LongArray(c.columnCount) }
        val raw = q("SELECT COUNT(*), COALESCE(SUM(LENGTH(hex) + LENGTH(dir)), 0), COALESCE(MIN(t), 0) FROM raw")
        val log = q("SELECT COUNT(*), COALESCE(SUM(LENGTH(msg)), 0) FROM log")
        val health = q("SELECT (SELECT COUNT(*) FROM minute) * 14 + (SELECT COUNT(*) FROM reading) * 40 + (SELECT COUNT(*) FROM daily) * 40 + (SELECT COUNT(*) FROM tag) * 40 + (SELECT COUNT(*) FROM manual) * 80")
        val rawEst = raw[1] + raw[0] * 40   // row + id/time + the time index
        val logEst = log[1] + log[0] * 24
        val healthEst = health[0]
        val path = java.io.File(r.path)
        val file = path.length() + java.io.File(path.path + "-wal").length()
        val sum = (rawEst + logEst + healthEst).coerceAtLeast(1)
        return StorageUse(file, file * healthEst / sum, file * rawEst / sum, file * logEst / sum, raw[0], raw[2].takeIf { it > 0 })
    }

    /**
     * Deletes the packet and event logs (never health data), all of them or only those before [beforeMs], and shrinks
     * the file so the space goes back to the phone.
     */
    fun clearLogs(beforeMs: Long? = null) {
        val where = if (beforeMs == null) null else "t<?"
        val args = if (beforeMs == null) null else arrayOf(beforeMs.toString())
        writableDatabase.delete("raw", where, args)
        writableDatabase.delete("log", where, args)
        try { writableDatabase.execSQL("VACUUM") } catch (e: Exception) { /* busy: the space is reused by new rows anyway */ }
    }

    /** Everything or nothing: a wipe interrupted halfway never leaves half the tables. */
    fun wipe() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (t in listOf("raw", "minute", "reading", "daily", "tag", "manual", "night_edit", "not_worn", "workout", "log")) db.delete(t, null, null)
            db.execSQL("DROP TABLE IF EXISTS motion_take")   // takes of the old motion recorder (spells, removed)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    // ---- HealthStore -------------------------------------------------------------------------

    override val historyCompleteUtc: Long get() = historyComplete()

    /** Removes stored minutes of [kind] in [fromUtc, toUtc): for repairs, never part of a sync. Returns how many. */
    fun deleteMinutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Int =
        writableDatabase.delete("minute", "kind=? AND t>=? AND t<?", arrayOf(kind.code.toString(), fromUtc.toString(), toUtc.toString()))

    override fun minutes(kind: MinuteKind, fromUtc: Long, toUtc: Long): Map<Long, Int> {
        val out = HashMap<Long, Int>()
        readableDatabase.rawQuery("SELECT t, v FROM minute WHERE kind=? AND t>=? AND t<?",
            arrayOf(kind.code.toString(), fromUtc.toString(), toUtc.toString())).use { c ->
            while (c.moveToNext()) out[c.getLong(0)] = c.getInt(1)
        }
        return out
    }

    override fun readings(kind: ReadingKind, fromUtc: Long, toUtc: Long, limit: Int): List<Reading> {
        val out = ArrayList<Reading>()
        readableDatabase.rawQuery("SELECT t, kind, v1, v2, v3, note FROM reading WHERE kind=? AND t>=? AND t<? ORDER BY t DESC LIMIT ?",
            arrayOf(kind.key, fromUtc.toString(), toUtc.toString(), limit.toString())).use { c ->
            while (c.moveToNext()) out.add(Reading(c.getLong(0), c.getString(1), c.getInt(2),
                if (c.isNull(3)) null else c.getInt(3), if (c.isNull(4)) null else c.getInt(4), c.getString(5)))
        }
        return out
    }

    override fun latest(kind: ReadingKind): Reading? = readings(kind, 0, Long.MAX_VALUE, 1).firstOrNull()

    override fun dailyTotals(day: LocalDate): DailyTotals? =
        readableDatabase.rawQuery("SELECT steps, metres, kcal FROM daily WHERE day=?", arrayOf(day.toString())).use { c ->
            if (c.moveToFirst()) DailyTotals(c.getInt(0), c.getInt(1), c.getInt(2)) else null
        }

    override fun tags(from: LocalDate, toInclusive: LocalDate): List<Tag> {
        val out = ArrayList<Tag>()
        readableDatabase.rawQuery("SELECT id, day, name, t FROM tag WHERE day>=? AND day<=? ORDER BY t",
            arrayOf(from.toString(), toInclusive.toString())).use { c ->
            while (c.moveToNext()) out.add(Tag(c.getLong(0), LocalDate.parse(c.getString(1)), c.getString(2), c.getLong(3)))
        }
        return out
    }

    override fun manual(fromUtc: Long, toUtc: Long): List<ManualReading> {
        val out = ArrayList<ManualReading>()
        readableDatabase.rawQuery("SELECT id, t, kind, v1, v2, site, posture, context, note, chip, entered FROM manual WHERE t>=? AND t<? ORDER BY t",
            arrayOf(fromUtc.toString(), toUtc.toString())).use { c ->
            while (c.moveToNext()) {
                val kind = ManualReading.Kind.of(c.getString(2)) ?: continue
                out += ManualReading(c.getLong(0), c.getLong(1), kind, c.getDouble(3), if (c.isNull(4)) null else c.getDouble(4),
                    ManualReading.Site.of(c.getString(5)), ManualReading.Posture.of(c.getString(6)), ManualReading.contextOf(c.getString(7)),
                    c.getString(8).orEmpty(), if (c.isNull(9)) null else c.getDouble(9), c.getLong(10))
            }
        }
        return out
    }

    // ---- developer views -----------------------------------------------------------------------

    data class Packet(val tMs: Long, val dir: String, val hex: String)

    fun recentRaw(limit: Int): List<Packet> {
        val out = ArrayList<Packet>()
        readableDatabase.rawQuery("SELECT t, dir, hex FROM raw ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) out.add(Packet(c.getLong(0), c.getString(1), c.getString(2)))
        }
        return out
    }

    fun recentLog(limit: Int): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        readableDatabase.rawQuery("SELECT t, msg FROM log ORDER BY id DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            while (c.moveToNext()) out.add(c.getLong(0) to c.getString(1))
        }
        return out
    }

    fun count(table: String): Long {
        require(table in setOf("raw", "minute", "reading", "daily", "tag", "manual", "night_edit", "not_worn", "log"))
        return readableDatabase.rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> if (c.moveToFirst()) c.getLong(0) else 0 }
    }
}

/** Bytes on this phone: [fileBytes] in all, shared between health data and the two debug logs. */
data class StorageUse(val fileBytes: Long, val healthBytes: Long, val packetBytes: Long, val logBytes: Long, val packetRows: Long, val oldestPacketMs: Long?)
