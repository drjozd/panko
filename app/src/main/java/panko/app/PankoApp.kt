package panko.app

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import panko.app.data.Backup
import panko.app.data.Db
import panko.app.data.Prefs
import panko.app.data.ScreenEngine
import panko.app.ring.RingService
import java.io.File

class PankoApp : Application() {
    lateinit var db: Db; private set
    lateinit var prefs: Prefs; private set
    private var engine: ScreenEngine? = null
    /** The phone as a Bluetooth remote for a TV or computer (Gestures > Bluetooth remote). */
    val remote: panko.app.ring.HidRemote by lazy {
        panko.app.ring.HidRemote(this, { db.log(it) }, { prefs.remoteHost }, { prefs.remoteHost = it }, ::onRemoteHost)
    }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    /** Calls, camera and automatic presets ([panko.app.ring.ContextGestures]). */
    val contextGestures: panko.app.ring.ContextGestures by lazy { panko.app.ring.ContextGestures(this) }

    /** Gestures follow the Bluetooth remote's host through [contextGestures]'s rules (the TV rule included). */
    private fun onRemoteHost(connected: Boolean) { contextGestures.onHost(connected) }

    /** Bumped when the whole database changes from the app side (wipe, restore): every cached night is stale. */
    val storeVersion = kotlinx.coroutines.flow.MutableStateFlow(0L)

    /**
     * The one screen engine (and its night cache), shared by the screens and the widget. A new time zone means new
     * day boundaries, so it starts afresh.
     */
    @Synchronized
    fun screenEngine(): ScreenEngine {
        val zone = java.time.ZoneId.systemDefault()
        return engine?.takeIf { it.zone == zone } ?: ScreenEngine(db, zone).also { engine = it }
    }

    /**
     * Stored data put right, each repair made once. (Repair 1 fixed one test ring's data and has nothing to do here.)
     */
    private fun repairs() {
        if (prefs.repairsDone < 1) prefs.repairsDone = 1
        if (prefs.repairsDone < 2) try {
            val n = moveThermometerPairs()
            if (n > 0) db.log("Moved $n thermometer readings from the old temperature calibration to Your readings")
            prefs.repairsDone = 2
        } catch (e: Exception) { runCatching { db.log("Moving thermometer readings failed: ${e.javaClass.simpleName}: ${e.message}") } }
    }

    /**
     * 2 (11 Dec 2026): the thermometer pairs that the first temperature calibration kept in settings become readings
     * in the database, with their chip value, so the new model learns from them and backups carry them. A pair that is
     * already there (a restore makes this run again) isn't added twice.
     */
    private fun moveThermometerPairs(): Int {
        val pairs = prefs.tempCalibration.pairs
        if (pairs.isEmpty()) return 0
        val have = db.manual(0, Long.MAX_VALUE).filter { it.kind == panko.core.ManualReading.Kind.TEMPERATURE }.map { it.utc }.toSet()
        var n = 0
        for (p in pairs) if (p.atUtc !in have) {
            db.putManual(panko.core.ManualReading(utc = p.atUtc, kind = panko.core.ManualReading.Kind.TEMPERATURE, value = p.body,
                ringChip = p.chip, note = "From the first temperature calibration", enteredUtc = p.atUtc)); n++
        }
        return n
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        // a restore is staged as a file and swapped in here, before anything opens the database
        // the restored history may end anywhere: fetch everything the ring still has on the next connect
        // (and the backup may be from before a repair: make them again)
        if (!prefs.demoRing && Backup.swapIn(this)) { prefs.historyCompleteUtc = 0; prefs.syncLedger = null; prefs.restNextSeq = 0; prefs.repairsDone = 0 }
        db = Db(this, if (prefs.demoRing) Db.DEMO_NAME else Db.NAME) { prefs.historyCompleteUtc }
        if (!prefs.demoRing) repairs()
        contextGestures.start()
        // any crash is written to the event log first, so it shows up in the developer log next time
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val where = e.stackTrace.firstOrNull { it.className.startsWith("panko") }?.let { " at ${it.fileName}:${it.lineNumber}" } ?: ""
                db.log("CRASH in ${t.name}: ${e.javaClass.simpleName}: ${e.message}$where")
            } catch (_: Throwable) {}
            previous?.uncaughtException(t, e)
        }
    }
}

/** Starts the ring service if it may run: Bluetooth permission granted, or the simulated ring. */
fun PankoApp.startRingService() {
    val btOk = android.os.Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
    if (!btOk && !prefs.demoRing) { db.log("Service not started: Nearby devices permission missing"); return }
    if (prefs.remoteOn && btOk) remote.start()
    if (RingService.instance == null) try { RingService.start(this, prefs) } catch (e: Exception) {
        db.log("Service start failed: ${e.javaClass.simpleName}: ${e.message}")
    }
}

/** Restarts the ring service after a reboot or an app update, if a ring has been chosen. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val prefs = Prefs(ctx)
        val permitted = prefs.demoRing || android.os.Build.VERSION.SDK_INT < 31 ||
            ctx.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (permitted) try { RingService.start(ctx, prefs) } catch (_: Exception) {}
        // alarms don't survive a reboot or an update: set the smart alarm again
        try { panko.app.alarm.WakeAlarm.schedule(ctx) } catch (_: Exception) {}
    }
}
