package panko.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import panko.core.ManualReading
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The database and backups on Android's real SQLite (Robolectric): what's written reads back, the logs are pruned
 * but health data never is, an old database upgrades, and a restore can't destroy what's there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageTest {
    private lateinit var ctx: Context
    private val t0 = 1_793_000_000L

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.deleteDatabase(Db.NAME)
        File(ctx.filesDir, Backup.STAGED).delete()
    }

    private fun db() = Db(ctx, Db.NAME) { 0 }

    private fun Db.fill() {
        putMinutes(MinuteKind.STEPS, (0 until 60).map { t0 + it * 60L to it })
        putMinutes(MinuteKind.HEART_RATE, listOf(t0 to 61, t0 + 60 to 62))
        putReading(ReadingKind.SPO2, t0, 97)
        addTag(LocalDate.of(2026, 10, 26), "Late coffee", t0)
    }

    @Test fun writesReadBackAndALaterSyncReplacesAMinute() {
        val d = db(); d.fill()
        d.putMinutes(MinuteKind.HEART_RATE, listOf(t0 to 64))
        assertEquals(64, d.minutes(MinuteKind.HEART_RATE, t0, t0 + 120)[t0])
        assertEquals(60, d.minutes(MinuteKind.STEPS, t0, t0 + 3600).size)
        assertEquals(97, d.latest(ReadingKind.SPO2)?.v1)
        assertEquals("Late coffee", d.tags(LocalDate.of(2026, 10, 26), LocalDate.of(2026, 10, 26)).single().name)
        d.close()
    }

    /** Sleep and heart rates logged while the ring lay unworn are removed and kept out of later syncs. */
    @Test fun anUnwornStretchIsRemovedAndStaysOut() {
        val d = db()
        d.putMinutes(MinuteKind.HEART_RATE, listOf(t0 to 61, t0 + 600 to 124, t0 + 1200 to 121, t0 + 3600 to 63))
        d.putMinutes(MinuteKind.SLEEP_CODE, listOf(t0 + 600 to 99, t0 + 660 to 99))
        d.putMinutes(MinuteKind.STEPS, listOf(t0 + 600 to 0))
        val span = t0 + 300 until t0 + 1800
        assertEquals(2, d.deleteMinutes(MinuteKind.HEART_RATE, span.first, span.last + 1))
        assertEquals(2, d.deleteMinutes(MinuteKind.SLEEP_CODE, span.first, span.last + 1))
        d.unworn = listOf(span)
        // the ring sends the same minutes again on the next sync
        d.putMinutes(MinuteKind.HEART_RATE, listOf(t0 + 600 to 124, t0 + 1200 to 121, t0 + 1800 to 66))
        d.putMinutes(MinuteKind.SLEEP_CODE, listOf(t0 + 600 to 99))
        d.putMinutes(MinuteKind.STEPS, listOf(t0 + 660 to 12))
        assertEquals(mapOf(t0 to 61, t0 + 1800 to 66, t0 + 3600 to 63), d.minutes(MinuteKind.HEART_RATE, t0, t0 + 7200))
        assertTrue(d.minutes(MinuteKind.SLEEP_CODE, t0, t0 + 7200).isEmpty())
        assertEquals("steps are kept: the ring counts none on a table", 2, d.minutes(MinuteKind.STEPS, t0, t0 + 7200).size)
        d.close()
    }

    @Test fun pruningDropsOldLogsButNeverHealthData() {
        val d = db(); d.fill()
        d.raw("rx", "0b4c", 1_000L) // a 1970 packet: far older than 30 days
        d.log("hello")
        d.prune(keepDays = 30)
        assertEquals(0L, d.count("raw"))
        assertEquals(60, d.minutes(MinuteKind.STEPS, t0, t0 + 3600).size)
        d.close()
    }

    @Test fun aVersion1DatabaseUpgradesAndKeepsItsData() {
        val path = ctx.getDatabasePath(Db.NAME).also { it.parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(path, null).use { v1 ->
            v1.execSQL("CREATE TABLE raw (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, dir TEXT NOT NULL, hex TEXT NOT NULL)")
            v1.execSQL("CREATE TABLE minute (kind INTEGER NOT NULL, t INTEGER NOT NULL, v INTEGER NOT NULL, PRIMARY KEY(kind, t))")
            v1.execSQL("CREATE TABLE reading (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, kind TEXT NOT NULL, v1 INTEGER, v2 INTEGER, v3 INTEGER, note TEXT)")
            v1.execSQL("CREATE TABLE daily (day TEXT PRIMARY KEY, t INTEGER NOT NULL, steps INTEGER, metres INTEGER, kcal INTEGER)")
            v1.execSQL("CREATE TABLE log (id INTEGER PRIMARY KEY AUTOINCREMENT, t INTEGER NOT NULL, msg TEXT NOT NULL)")
            v1.execSQL("INSERT INTO minute VALUES (1, $t0, 42)")
            v1.version = 1
        }
        val d = db()
        assertEquals(42, d.minutes(MinuteKind.STEPS, t0, t0 + 60)[t0])
        d.addTag(LocalDate.of(2026, 10, 26), "Alcohol", t0) // the v2 table exists
        d.putManual(ManualReading(utc = t0, kind = ManualReading.Kind.WEIGHT, value = 60.0)) // and the v3 one
        assertEquals(Db.VERSION, d.readableDatabase.version)
        d.close()
    }

    @Test fun yourReadingsReadBackWithTheirContextAndTravelInBackups() {
        val d = db()
        val r = ManualReading(utc = t0, kind = ManualReading.Kind.TEMPERATURE, value = 36.7, site = ManualReading.Site.EAR,
            posture = ManualReading.Posture.SITTING, context = setOf(ManualReading.Context.ALCOHOL, ManualReading.Context.UNWELL),
            note = "after dinner, \"tired\"", ringChip = 37.4, enteredUtc = t0 + 5)
        val id = d.putManual(r)
        d.putManual(ManualReading(utc = t0 + 60, kind = ManualReading.Kind.BLOOD_PRESSURE, value = 118.0, value2 = 76.0))
        assertEquals(r.copy(id = id), d.manual(t0, t0 + 1).single())
        assertEquals(2L, d.count("manual"))
        // an edit replaces, a delete removes
        d.putManual(r.copy(id = id, value = 36.9)); assertEquals(36.9, d.manual(t0, t0 + 1).single().value, 1e-9)
        val zip = exportZip(d)
        val csv = java.util.zip.ZipInputStream(ByteArrayInputStream(zip)).use { z ->
            generateSequence { z.nextEntry }.first { it.name == "your-readings.csv" }; z.readBytes().toString(Charsets.UTF_8) }
        assertTrue(csv, csv.lines()[1].contains("temperature,36.9,,°C,ear,sitting,\"alcohol,unwell\",\"after dinner, \"\"tired\"\"\",37.4"))
        d.removeManual(id); assertEquals(1, d.manual(0, Long.MAX_VALUE).size)
        d.wipe(); assertEquals(0L, d.count("manual"))
        d.close()
        // the backup brings them back
        assertNull(Backup.restore(ctx, ByteArrayInputStream(zip)))
        assertTrue(Backup.swapIn(ctx))
        db().use { assertEquals(2, it.manual(0, Long.MAX_VALUE).size) }
    }

    private fun exportZip(d: Db): ByteArray = ByteArrayOutputStream().also { Backup.export(ctx, d, it) }.toByteArray()

    @Test fun exportThenRestoreBringsTheDataBack() {
        val d = db(); d.fill()
        val zip = exportZip(d)
        d.wipe(); d.close()
        assertNull(Backup.restore(ctx, ByteArrayInputStream(zip)))
        assertTrue(Backup.swapIn(ctx))
        val back = db()
        assertEquals(60, back.minutes(MinuteKind.STEPS, t0, t0 + 3600).size)
        assertEquals(97, back.latest(ReadingKind.SPO2)?.v1)
        back.close()
    }

    private fun zipWith(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> z.putNextEntry(ZipEntry(Db.NAME)); z.write(bytes); z.closeEntry() }
    }.toByteArray()

    @Test fun aDamagedOrForeignOrNewerBackupIsRefusedAndNothingIsTouched() {
        val d = db(); d.fill(); d.close()
        assertNotNull(Backup.restore(ctx, ByteArrayInputStream(zipWith("not a database at all".toByteArray()))))
        // a SQLite file that isn't Panko's
        val foreign = File(ctx.cacheDir, "foreign.db").also { it.delete() }
        SQLiteDatabase.openOrCreateDatabase(foreign, null).use { it.execSQL("CREATE TABLE notes (x TEXT)") }
        assertNotNull(Backup.restore(ctx, ByteArrayInputStream(zipWith(foreign.readBytes()))))
        // a Panko database from a newer version
        val newer = File(ctx.cacheDir, "newer.db").also { it.delete() }
        db().close()
        ctx.getDatabasePath(Db.NAME).copyTo(newer, overwrite = true)
        SQLiteDatabase.openDatabase(newer.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.version = Db.VERSION + 1 }
        assertEquals("That backup is from a newer Panko. Update Panko first, then restore.",
            Backup.restore(ctx, ByteArrayInputStream(zipWith(newer.readBytes()))))
        assertFalse(File(ctx.filesDir, Backup.STAGED).exists())
        assertFalse(Backup.swapIn(ctx))
        assertEquals(60, db().minutes(MinuteKind.STEPS, t0, t0 + 3600).size)
    }

    /**
     * A staged file that went bad after staging, on a phone whose last writes are still only in the WAL (the
     * process was killed, not closed): the swap must put the current database back with its WAL.
     */
    @Test fun aFailedSwapPutsTheCurrentDatabaseBackWithItsLatestWrites() {
        val d = db(); d.fill()
        d.putMinutes(MinuteKind.HEART_RATE, listOf(t0 + 600 to 70))
        val main = ctx.getDatabasePath(Db.NAME); val wal = File(main.path + "-wal")
        assertTrue("the latest write is in the WAL", wal.length() > 0)
        // what a killed process leaves behind: the main file and an un-checkpointed WAL
        val mainCopy = main.readBytes(); val walCopy = wal.readBytes()
        d.close()
        main.writeBytes(mainCopy); wal.writeBytes(walCopy); File(main.path + "-shm").delete()

        // a staged backup that is fine on its own but fails once moved into place (a full disk, say)
        val good = File(ctx.cacheDir, "good.db").also { it.delete() }
        Db(ctx, "good.db") { 0 }.use { it.fill() }
        ctx.getDatabasePath("good.db").copyTo(File(ctx.filesDir, Backup.STAGED), overwrite = true)
        var checks = 0
        assertFalse(Backup.swapIn(ctx, verify = { if (checks++ == 0) null else "failed after the move" }))
        assertFalse(File(ctx.filesDir, Backup.STAGED).exists())
        val after = db()
        assertEquals(70, after.minutes(MinuteKind.HEART_RATE, t0, t0 + 3600)[t0 + 600])
        after.close()
    }

    @Test fun aSimulatedRingExportCannotBeRestoredAsYourData() {
        val demo = Db(ctx, Db.DEMO_NAME) { 0 }; demo.fill()
        val zip = exportZip(demo); demo.close()
        assertNotNull(Backup.restore(ctx, ByteArrayInputStream(zip)))
    }
}
