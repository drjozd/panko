package panko.app.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import panko.core.MotionLabel
import panko.core.MotionTake

/**
 * The motion recorder's takes (Gestures › Spells › Record moves), in the `motion_take` table of panko.db: one row per
 * take, its readings as text ([MotionTake.encodeSamples]). The table is made on first open
 * ([create], from [Db.onOpen]), so the database version doesn't change for it. In the backup zip as motion-takes.csv.
 */
class MotionStore(private val db: Db) {
    companion object {
        const val TABLE = "motion_take"

        fun create(d: SQLiteDatabase) {
            if (d.isReadOnly) return
            d.execSQL("CREATE TABLE IF NOT EXISTS $TABLE (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, label TEXT NOT NULL, " +
                "hz INTEGER NOT NULL, samples TEXT NOT NULL)")
        }
    }

    fun add(take: MotionTake): Long = db.writableDatabase.insert(TABLE, null, ContentValues().apply {
        put("t", take.recordedMs); put("label", take.label.id); put("hz", take.hz); put("samples", MotionTake.encodeSamples(take.samples))
    })

    fun delete(id: Long) { db.writableDatabase.delete(TABLE, "id=?", arrayOf(id.toString())) }

    fun deleteLabel(label: MotionLabel) { db.writableDatabase.delete(TABLE, "label=?", arrayOf(label.id)) }

    fun all(): List<MotionTake> {
        val out = ArrayList<MotionTake>()
        db.readableDatabase.rawQuery("SELECT id, t, label, hz, samples FROM $TABLE ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val label = MotionLabel.of(c.getString(2)) ?: continue
                out += MotionTake(label, c.getInt(3), MotionTake.decodeSamples(c.getString(4)), c.getLong(1), c.getLong(0))
            }
        }
        return out
    }

    /** Takes per label, without reading the samples. */
    fun counts(): Map<MotionLabel, Int> {
        val out = mutableMapOf<MotionLabel, Int>()
        db.readableDatabase.rawQuery("SELECT label, COUNT(*) FROM $TABLE GROUP BY label", null).use { c ->
            while (c.moveToNext()) MotionLabel.of(c.getString(0))?.let { out[it] = c.getInt(1) }
        }
        return out
    }
}
