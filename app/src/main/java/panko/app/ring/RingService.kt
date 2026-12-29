package panko.app.ring

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import panko.app.MainActivity
import panko.app.PankoApp
import panko.app.R
import panko.app.data.Db
import panko.app.data.Prefs
import panko.app.widget.PankoWidget
import panko.core.Commands
import panko.core.PoseEngine
import panko.core.SessionScheduler
import panko.core.Vec3
import java.time.ZoneId

/**
 * Hosts the ring in the background: a foreground service with its own thread ("panko-ring") on which a [RingSession]
 * does all the ring work. This class only adds what needs Android: the notification, Bluetooth on/off, permissions,
 * the alarm for "find my phone", the widget, and the timer. The UI reads [live] and the shared flows.
 */
class RingService : Service() {

    companion object {
        @Volatile var instance: RingService? = null; private set
        private const val FIND_EVERY_MS = 500L
        private const val FIND_MAX_MS = 15 * 60_000L

        private val _live = MutableStateFlow(LiveRing())
        val live: StateFlow<LiveRing> = _live
        private val _samples = MutableSharedFlow<Vec3>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        /** Accelerometer samples while streaming (gesture screen, calibration). */
        val samples: SharedFlow<Vec3> = _samples
        private val _commands = MutableSharedFlow<PoseEngine.Command>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        val commands: SharedFlow<PoseEngine.Command> = _commands
        private val _packets = MutableSharedFlow<Db.Packet>(extraBufferCapacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        /** Every packet in and out, for the developer console. */
        val packets: SharedFlow<Db.Packet> = _packets
        private val _pulse = MutableStateFlow(IntArray(0))
        /** The raw pulse of the manual heart-rate reading in progress (empty when there is none). */
        val pulse: StateFlow<IntArray> = _pulse
        private val _firmware = MutableStateFlow(FirmwareUpdate())
        /** The firmware update in progress, or the last one's outcome. */
        val firmware: StateFlow<FirmwareUpdate> = _firmware
        /** How long to wait for the ring to come back on its new firmware before saying so. */
        private const val REJOIN_MAX_MS = 3 * 60_000L

        /** Starts the service if there is a ring to keep (or the simulated one); otherwise there's nothing to do. */
        fun start(ctx: Context, prefs: Prefs) {
            if (!prefs.demoRing && (prefs.ringAddress == null || !prefs.keepConnected)) return
            val i = Intent(ctx, RingService::class.java)
            ctx.startForegroundService(i)
        }

        /** Minimum importance: no status-bar icon, silent, folded at the bottom of the shade. Channel importance can't be
         *  lowered after creation, hence a new id; the old "ring" channel is deleted. */
        const val STATUS_CHANNEL = "status"
        private const val CHANNEL = STATUS_CHANNEL
        private const val ALERTS = "alerts"
        private const val NOTIF_ID = 1
        private const val NOTIF_ALERT = 2
        private const val NOTIF_NUDGE = 3
        private const val NOTIF_MORNING = 4
        private const val HEARTBEAT_MS = 15 * 60_000L
        private const val AWAKE_MAX_MS = 2 * 60_000L
    }

    private lateinit var db: Db
    lateinit var prefs: Prefs; private set
    private lateinit var thread: HandlerThread
    private lateinit var h: Handler
    private lateinit var session: RingSession
    private lateinit var sensors: SensorController
    private lateinit var updater: FirmwareUpdater
    private val main = Handler(Looper.getMainLooper())
    private var destroyed = false
    private var receiverOn = false
    /** For work off the ring thread (the home-screen widget, the morning brief, Health Connect); a failure there is logged, not fatal. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
        if (::db.isInitialized) db.log("Error in background work: ${e.javaClass.simpleName}: ${e.message}")
    })

    private val clock = object : SessionClock {
        override fun elapsedMs() = SystemClock.elapsedRealtime()
        override fun utc() = System.currentTimeMillis() / 1000
        override val zone: ZoneId get() = ZoneId.systemDefault()
    }

    private val host = object : SessionHost {
        override fun schedule(delayMs: Long, block: () -> Unit) { h.postDelayed(block, delayMs) }
        override fun statusChanged() = updateNotification()
        override fun alert(title: String, text: String) = this@RingService.alert(title, text)
        override fun historyUpdated() {
            scope.launch { try { PankoWidget.refresh(this@RingService) } catch (_: Exception) {} }
            scope.launch { try { morningNote() } catch (e: Exception) { db.log("Morning note failed: ${e.javaClass.simpleName}: ${e.message}") } }
            scope.launch { healthConnect(force = false) }
            scope.launch { try { panko.app.data.ScreenTimeRecorder.record(this@RingService, db, prefs) } catch (e: Exception) { db.log("Screen time failed: ${e.javaClass.simpleName}: ${e.message}") } }
        }
        override fun findPhone() = this@RingService.findPhone()
        override fun nudge() = this@RingService.nudge()
        override fun packet(p: Db.Packet) { _packets.tryEmit(p) }
        override fun pulse(samples: IntArray) { _pulse.value = samples }
        override fun wantFastTick() { awake.acquire(AWAKE_MAX_MS); h.removeCallbacks(tick); h.post(tick) }
    }

    /**
     * The ring thread's handler. Everything that runs there (Bluetooth callbacks, timers, requests from the screens)
     * passes through here, so this is the one place where a failure in any of it is caught and written to the event
     * log. Uncaught, it would end the whole app, and Android would restart the service without the screen you were on.
     */
    private inner class RingHandler(looper: Looper) : Handler(looper) {
        override fun dispatchMessage(msg: Message) {
            try { super.dispatchMessage(msg) } catch (e: Exception) { ringThreadFailed(e) }
        }
    }

    private var lastFailure = ""
    private var lastFailureMs = 0L

    private fun ringThreadFailed(e: Exception) {
        val where = e.stackTrace.firstOrNull { it.className.startsWith("panko") }?.let { " at ${it.fileName}:${it.lineNumber}" } ?: ""
        val line = "Error on the ring thread: ${e.javaClass.simpleName}: ${e.message}$where"
        val t = SystemClock.elapsedRealtime()
        // the same failure over and over is written once a minute
        if (line != lastFailure || t - lastFailureMs >= 60_000L) { lastFailure = line; lastFailureMs = t; db.log(line) }
        // an update can't be left waiting on a step that just failed: end it while the ring still has its old firmware
        if (::updater.isInitialized && updater.active) try { updater.abort("Panko hit an error during the update.") } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        val app = application as PankoApp
        db = app.db
        prefs = app.prefs
        reference = ReferenceHeart(this, db).also { if (Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) it.resume() }
        thread = HandlerThread("panko-ring").also { it.start() }
        h = RingHandler(thread.looper)
        session = RingSession({ l -> if (prefs.demoRing) SimTransport(h, l, clock.zone) else BleTransport(this, h, l) },
            prefs, db, clock, host, _live)
        sensors = SensorController(prefs, db, session::txWhenQuiet, { _live.value }, session::publish, session::inNight,
            onSample = { _samples.tryEmit(it) }, onCommand = { _commands.tryEmit(it) },
            runAction = { c, id -> main.post { if (!Actions.run(this, id, c, prefs.broadcastGestures)) db.log(Actions.whyNot(id)) } },
            feedback = { main.post { tap() } },
            now = SystemClock::elapsedRealtime, later = { ms, f -> h.postDelayed(f, ms) },
            onHandled = { session.ringHandled(it) }, onDockProbe = { session.dockProbe(it) })
        session.sensors = sensors
        // an override (alarm, call, camera) wants a look at the hand for palm up: the stream follows it
        GestureOverride.onChange = { refreshSensors() }
        updater = FirmwareUpdater(this, h, { f -> _firmware.update(f) }, { db.log(it) }, ::firmwareSent)
        // after a reboot or a restart by Android, the remote comes back with the service
        if (prefs.remoteOn) app.remote.start()
        createChannels()
        // startForegroundService() obliges us to call startForeground() first, even if we then give up
        goForeground(session.statusText())?.let { fail("Android refused the background service ($it)"); return }
        if (!canRun()) { fail("needs the Nearby devices permission"); return }
        try {
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
            receiverOn = true
        } catch (e: Exception) { db.log("Bluetooth on/off watcher unavailable: ${e.message}") }
        registerDebugCommands()
        db.log("Service started (Android ${Build.VERSION.RELEASE}${if (prefs.demoRing) ", simulated ring" else ""})")
        h.post(tick)
        h.postDelayed(screenNudge, ScreenNudge.CHECK_EVERY_MS)
        h.postDelayed(sleepWatch, SleepAutomations.CHECK_EVERY_MS)
        onRing("start") { session.start() }
        armHeartbeat()
    }

    // ---- heartbeat -------------------------------------------------------------------------
    // The ring thread's timers stop while the phone dozes. A while-idle alarm every 15 minutes wakes it anyway, so
    // the periodic sync, the switch to night readings and move reminders still happen overnight.

    private val heartbeatIntent by lazy {
        PendingIntent.getBroadcast(this, 1, Intent(this, HeartbeatReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun armHeartbeat() {
        try {
            getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + HEARTBEAT_MS, heartbeatIntent)
        } catch (e: Exception) { db.log("Heartbeat alarm unavailable: ${e.message}") }
    }

    /** From [HeartbeatReceiver]: run the periodic work now, holding the wake-up until it's done. */
    fun heartbeat(done: () -> Unit) {
        armHeartbeat()
        // if the thread is already quitting the post fails: let the alarm's wake-up go rather than hold it
        val posted = h.post {
            try { session.heartbeat(); if (session.busy) host.wantFastTick(); sleepCheck() }
            catch (e: Exception) { runCatching { db.log("Error in heartbeat: ${e.javaClass.simpleName}: ${e.message}") } }
            finally { done() }
        }
        if (!posted) done()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!canRun()) { stopSelf(); return START_NOT_STICKY }
        return START_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        instance = null
        reference?.close(); reference = null
        GestureOverride.onChange = null
        if (receiverOn) { try { unregisterReceiver(btReceiver) } catch (_: Exception) {}; receiverOn = false }
        if (debugOn) { try { unregisterReceiver(debugReceiver) } catch (_: Exception) {}; debugOn = false }
        h.removeCallbacksAndMessages(null)
        try { getSystemService(AlarmManager::class.java).cancel(heartbeatIntent) } catch (_: Exception) {}
        if (awake.isHeld) awake.release()
        if (updateLock.isHeld) updateLock.release()
        // on the ring thread, after the link is closed, so no late callback can publish over the reset
        h.post {
            if (::session.isInitialized) session.close()
            // forget the ring's state, but keep why we stopped (if we did) for the Ring screen
            _live.update { LiveRing(dataVersion = it.dataVersion, serviceError = it.serviceError) }
            thread.quitSafely()
        }
        scope.cancel()
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        super.onDestroy()
    }

    private fun fail(why: String) {
        _live.update { it.copy(serviceError = why) }
        db.log("Service stopped: $why")
        instance = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Bluetooth permission still granted (it can be revoked, or auto-reset for unused apps). */
    private fun canRun(): Boolean = prefs.demoRing ||
        Build.VERSION.SDK_INT < 31 || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_OFF -> onRing("bluetooth off") { session.bluetoothOff() }
                BluetoothAdapter.STATE_ON -> onRing("bluetooth on") { session.bluetoothOn() }
            }
        }
    }

    /**
     * Keeps the CPU up while a sync or spot check runs: their sub-second timeouts would otherwise wait for the next
     * wake-up under Doze. Released as soon as the work is done, and never held longer than [AWAKE_MAX_MS].
     */
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "panko:ring").apply { setReferenceCounted(false) }
    }

    /** The bedtime screen nudge's check ([ScreenNudge]), every few minutes. */
    private val screenNudge = object : Runnable {
        override fun run() {
            if (destroyed) return
            // reads the database and scores past nights: off the ring thread
            scope.launch { try { ScreenNudge.check(this@RingService, db, prefs) } catch (_: Exception) {} }
            scope.launch { try { WindDownNudge.check(this@RingService, db, prefs, _live.value) } catch (e: Exception) { db.log("Wind-down nudge failed: ${e.javaClass.simpleName}: ${e.message}") } }
            h.postDelayed(this, ScreenNudge.CHECK_EVERY_MS)
        }
    }

    /** The sleep automations' look at the live ring ([SleepAutomations]), every minute and at each heartbeat. */
    private val sleepWatch = object : Runnable {
        override fun run() {
            if (destroyed) return
            sleepCheck()
            h.postDelayed(this, SleepAutomations.CHECK_EVERY_MS)
        }
    }

    private fun sleepCheck() {
        try { SleepAutomations.check(this, db, prefs, _live.value) } catch (e: Exception) { db.log("Automations failed: ${e.javaClass.simpleName}: ${e.message}") }
    }

    /** Fast while a sync or spot check runs (their timeouts are sub-second), otherwise every few seconds. */
    private val tick = object : Runnable {
        override fun run() {
            if (destroyed) return
            // whatever a tick runs into, the next one is always set: a ring thread that stops ticking stops syncing,
            // keeping the link alive and timing readings out, with nothing on screen to say so
            val next = try { session.tick() } catch (e: Exception) { ringThreadFailed(e); RingSession.IDLE_TICK_MS }
            h.postDelayed(this, next)
            // while busy, keep extending the hold (a week-long first sync outlasts one 2-minute hold); then let go
            if (session.busy) awake.acquire(AWAKE_MAX_MS) else if (awake.isHeld) awake.release()
        }
    }

    // ---- public API (any thread) ---------------------------------------------------------

    /** Runs [block] on the ring thread; a failure there (a full disk, a bug) is logged, not fatal. */
    private fun onRing(what: String, block: () -> Unit) = h.post {
        try { block() } catch (e: Exception) { runCatching { db.log("Error in $what: ${e.javaClass.simpleName}: ${e.message}") } }
    }

    /** Wipes the database on the ring thread, so a sync in flight can't write back into it. */
    fun wipe(done: () -> Unit) = onRing("wipe") { try { session.forgetHistory { db.wipe() } } finally { main.post(done) } }

    fun connectTo(address: String, name: String?) = onRing("connectTo") { session.connectTo(address, name) }

    /** Disconnects and, since nothing else needs the ring, ends the service and its notification. */
    fun disconnect() = onRing("disconnect") { session.disconnect(); main.post { stopSelf() } }

    fun reconnect() = onRing("reconnect") { session.reconnectNow() }

    // ---- firmware update ---------------------------------------------------------------------

    private val updateLock by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "panko:firmware").apply { setReferenceCounted(false) }
    }
    private var rejoinToken = 0

    /**
     * Sends [image] to the ring: Panko lets go of the ring, [FirmwareUpdater] connects to its update service on a link
     * of its own and sends the file, and once the ring has restarted Panko connects again and checks the version it
     * reports. Needs a connected ring (so its address and current version are known), and not the simulated one.
     */
    fun updateFirmware(image: panko.core.FirmwareImage, untestedOk: Boolean = false) = onRing("updateFirmware") {
        val addr = prefs.ringAddress
        val live = _live.value
        // every flash comes through here, so this is where a ring of an untested model is stopped ([RingModel])
        val model = panko.core.RingModel.check(live.firmware)
        val why = when {
            prefs.demoRing -> "The simulated ring can't take firmware."
            addr == null -> "Choose your ring first."
            updater.active || _firmware.value.running -> "An update is already running."
            !live.connected -> "Connect the ring first, so Panko knows it's nearby."
            model is panko.core.RingModel.Check.Unknown -> "Panko doesn't know which ring model this is yet. Wait a few seconds and try again."
            model is panko.core.RingModel.Check.Untested && !untestedOk ->
                "Panko's firmware hasn't been tested on ring model ${panko.core.RingModel.label(model.code)}, so Panko won't put it on this ring."
            live.battery != null && live.battery < 30 && !live.charging -> "The ring's battery is at ${live.battery}%. Charge it above 30% first."
            else -> null
        }
        if (why != null) { _firmware.value = FirmwareUpdate(FirmwareUpdate.Phase.FAILED, to = image.label, message = why); return@onRing }
        val address = addr ?: return@onRing
        val from = panko.core.FirmwareImage.ringLabel(live.firmware)
        _firmware.value = FirmwareUpdate(FirmwareUpdate.Phase.CONNECTING, from = from, to = image.label, message = "Getting the ring ready")
        updateLock.acquire(10 * 60_000L)
        rejoinToken++
        // stock firmware only takes files that name its own code, so a ring that doesn't report 0058 gets a copy with its code
        val code = panko.core.RingModel.code(live.firmware)!!
        val send = panko.core.RingModel.fileFor(image, code)
        if (model is panko.core.RingModel.Check.Untested) db.log("Firmware update: ring model ${panko.core.RingModel.label(code)} is untested; the owner accepted the warning")
        if (send !== image) db.log("Firmware update: the file carries ring code ${panko.core.RingModel.label(code)}")
        db.log("Firmware update: ${from ?: "?"} → ${image.label}; Panko lets go of the ring")
        session.hold(true)
        // give the ring a moment to see the old link go before the update link arrives
        h.postDelayed({ updater.start(address, send) }, 1500)
    }

    fun cancelFirmwareUpdate() = onRing("cancelFirmwareUpdate") { updater.cancel() }

    // ---- commands over adb (debuggable "usb" builds only) -----------------------------------------
    // For the testing loop on the PC: `adb shell am broadcast -a io.usucap.panko.DEBUG -p io.usucap.panko --es cmd <cmd>`
    //   flash   installs the newest Panko firmware this app carries that is newer than the ring's, without the sheet
    //   status  asks the ring for its battery (0b), version (0c) and build and voltage (b0); replies go to the raw log
    // A release build never listens.

    private var debugOn = false
    private val debugReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val cmd = i.getStringExtra("cmd") ?: return
            db.log("Debug command: $cmd")
            when (cmd) {
                "flash" -> flashNewestFirmware()
                "status" -> for (b in intArrayOf(0x0b, 0x0c, 0xb0)) send(panko.core.Commands.normalise(byteArrayOf(b.toByte())))
                else -> db.log("Debug command $cmd: unknown (flash, status)")
            }
        }
    }

    private fun registerDebugCommands() {
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        try {
            val f = IntentFilter(DEBUG_ACTION)
            // only the adb shell may send these: it holds DUMP, which no installed app can be granted
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(debugReceiver, f, android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED)
            else registerReceiver(debugReceiver, f, android.Manifest.permission.DUMP, null)
            debugOn = true
        } catch (e: Exception) { db.log("Debug commands unavailable: ${e.message}") }
    }

    private fun flashNewestFirmware() {
        val entries = try { panko.app.data.FirmwareLibrary(this).scan().first } catch (e: Exception) {
            db.log("Debug flash: firmware folder unreadable: ${e.message}"); return
        }
        val pick = panko.core.FirmwareOffer.pick(entries.map { it.image }, _live.value.firmware, emptySet())
        if (pick == null) { db.log("Debug flash: nothing newer than the ring's ${_live.value.firmware ?: "(unknown)"}"); return }
        db.log("Debug flash: ${pick.label}")
        updateFirmware(pick)
    }

    /** Clears a finished update's card. */
    fun dismissFirmwareUpdate() { if (!_firmware.value.running) _firmware.value = FirmwareUpdate() }

    private fun firmwareSent(installing: Boolean) {
        if (!installing) {
            if (updateLock.isHeld) updateLock.release()
            session.hold(false)
            return
        }
        // the ring copies the image into place and restarts (a few seconds); then Panko connects and asks its version
        _live.update { it.copy(firmware = null) }
        val target = _firmware.value.to
        val token = ++rejoinToken
        h.postDelayed({
            if (token != rejoinToken) return@postDelayed
            _firmware.update { it.copy(phase = FirmwareUpdate.Phase.REJOINING, message = "Waiting for the ring to come back") }
            session.hold(false)
            watchRejoin(token, target, SystemClock.elapsedRealtime())
        }, 6_000)
    }

    private fun watchRejoin(token: Int, target: String, since: Long) {
        if (token != rejoinToken) return
        val got = panko.core.FirmwareImage.ringLabel(_live.value.firmware)
        when {
            got == target -> {
                _firmware.update { it.copy(phase = FirmwareUpdate.Phase.DONE, message = "Your ring now runs $target") }
                db.log("Firmware update: the ring is back on $target")
                if (updateLock.isHeld) updateLock.release()
            }
            got != null -> {
                _firmware.update { it.copy(phase = FirmwareUpdate.Phase.FAILED,
                    message = "The ring came back on $got, not $target. It goes back to its previous firmware when a new one doesn't start properly, so it's safe; try again or try another file.") }
                db.log("Firmware update: the ring came back on $got, not $target")
                if (updateLock.isHeld) updateLock.release()
            }
            SystemClock.elapsedRealtime() - since > REJOIN_MAX_MS -> {
                _firmware.update { it.copy(phase = FirmwareUpdate.Phase.FAILED,
                    message = "The ring hasn't come back yet. Keep Panko open near the ring: Panko keeps trying, and if the new firmware doesn't start the ring goes back to its old one within about 20 minutes.") }
                db.log("Firmware update: no answer from the ring 3 minutes after the restart")
                if (updateLock.isHeld) updateLock.release()
            }
            else -> h.postDelayed({ watchRejoin(token, target, since) }, 1000)
        }
    }

    fun forget() = onRing("forget") { session.forget(); main.post { stopSelf() } }

    fun syncNow(days: Int = 1) = onRing("syncNow") { session.syncNow(days) }

    /** The app came to the front: a pass now, unless one ran in the last few minutes ([RingSession.syncOnOpen]). */
    fun appOpened() = onRing("appOpened") { session.syncOnOpen() }

    fun send(p: ByteArray) = onRing("send") { session.send(p) }

    fun measureHeartRate() = onRing("measureHeartRate") { session.measure(SessionScheduler.Spot.HEART_RATE) }

    fun measureSpo2() = onRing("measureSpo2") { session.measure(SessionScheduler.Spot.SPO2) }

    fun readTemperature() = onRing("readTemperature") { session.readTemperature() }

    fun recordPulse() = onRing("recordPulse") { session.recordPulse() }

    fun markPulse() = onRing("markPulse") { session.markPulse() }

    /** Developer: a watch or strap's heart rate recorded beside the ring's. */
    private var reference: ReferenceHeart? = null
    fun startReferenceHeart() { reference?.start() }
    fun stopReferenceHeart() { reference?.stop() }

    fun startWorkout(kind: panko.core.Workout.Kind) = onRing("startWorkout") { session.startWorkout(kind) }

    fun markActivity(label: String) = onRing("markActivity") { session.markActivity(label) }
    fun stopWorkout() = onRing("stopWorkout") { session.stopWorkout() }

    /** Re-sends profile, goal, heart-rate schedule and device settings from [prefs]. */
    fun applySettings() = onRing("applySettings") { session.applySettings() }

    fun setGestures(on: Boolean) = onRing("setGestures") { sensors.setGestures(on) }

    fun reloadGestureSettings() = onRing("reloadGestureSettings") { sensors.reload() }
    fun refreshSensors() = onRing("refreshSensors") { sensors.update() }

    /** The smart alarm's window: the ring connected, the accelerometer streaming slowly for the movement score. */
    fun setWakeWatch(on: Boolean) = onRing("wakeWatch") {
        if (sensors.wakeWatch == on) return@onRing
        sensors.wakeWatch = on; sensors.update()
        if (on && !_live.value.connected) session.reconnectNow()
    }

    private var findingUntil = 0L
    private val findTick = object : Runnable {
        override fun run() {
            if (SystemClock.elapsedRealtime() > findingUntil) return
            session.readRssi()
            h.postDelayed(this, FIND_EVERY_MS)
        }
    }

    /** Find-my-ring: while on, reads the link's signal strength twice a second (stops by itself after 15 minutes). */
    fun setFinding(on: Boolean) = onRing("finding") {
        h.removeCallbacks(findTick)
        findingUntil = if (on) SystemClock.elapsedRealtime() + FIND_MAX_MS else 0L
        if (on) h.post(findTick)
    }

    /** Stream the accelerometer for calibration even when gestures are off. Each capture keeps it alive. */
    var calibrating: Boolean
        get() = sensors.calibrating
        set(v) { onRing("calibration") { sensors.setCalibrating(v) } }

    // ---- Android-only pieces ----------------------------------------------------------------

    private fun findPhone() {
        main.post {
            try {
                RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))?.play()
                getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 200, 400, 200, 400), -1))
            } catch (_: Exception) {}
        }
    }

    /** A short tap on the phone: feedback for gestures (the ring has no vibration motor). */
    private fun tap() {
        try { getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
    }

    /** Move reminder: a notification with the phone's own buzz, since the ring can't. */
    private fun nudge() {
        val n = Notification.Builder(this, ALERTS).setSmallIcon(R.drawable.ic_directions_walk).setContentTitle("Time to move")
            .setContentText("You've been still for 50 minutes.").setContentIntent(openApp()).setAutoCancel(true)
            .setTimeoutAfter(15 * 60_000L).build()
        try { getSystemService(NotificationManager::class.java).notify(NOTIF_NUDGE, n) } catch (_: SecurityException) {}
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.deleteNotificationChannel("ring")
        nm.createNotificationChannel(NotificationChannel(STATUS_CHANNEL, "Ring connection (status)", NotificationManager.IMPORTANCE_MIN).apply {
            description = "Shown while Panko keeps the ring connected. Turn it off and Panko keeps running."
            setShowBadge(false)
        })
        nm.createNotificationChannel(NotificationChannel(ALERTS, "Ring alerts", NotificationManager.IMPORTANCE_DEFAULT))
    }

    @SuppressLint("InlinedApi")
    /** Returns null on success, otherwise the reason. */
    private fun goForeground(text: String): String? = try {
        startForeground(NOTIF_ID, ongoing(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        null
    } catch (e: Exception) { // missing permission, or a background start Android refused
        "${e.javaClass.simpleName}: ${e.message}"
    }

    private fun openApp(): PendingIntent =
        PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    private fun ongoing(text: String): Notification = Notification.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_trip_origin).setContentTitle("Panko").setContentText(text)
        .setContentIntent(openApp()).setOngoing(true).setShowWhen(false).setCategory(Notification.CATEGORY_SERVICE).build()

    private fun alert(title: String, text: String) {
        val n = Notification.Builder(this, ALERTS).setSmallIcon(R.drawable.ic_trip_origin).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(openApp()).setAutoCancel(true).build()
        try { getSystemService(NotificationManager::class.java).notify(NOTIF_ALERT, n) } catch (_: SecurityException) {}
    }

    /** Writes new history to Health Connect when that's switched on: at most every 15 minutes unless [force]d. */
    suspend fun healthConnect(force: Boolean) {
        if (!prefs.healthConnect || prefs.demoRing) return
        val now = System.currentTimeMillis() / 1000
        if (!force && now - prefs.healthConnectRunUtc < 15 * 60) return
        prefs.healthConnectRunUtc = now
        val line = try { panko.app.data.HealthConnectSync.run(this, db, prefs, now) }
            catch (e: Exception) { "Health Connect: failed (${e.javaClass.simpleName}: ${e.message})" }
        db.log(line)
        prefs.healthConnectStatus = line.removePrefix("Health Connect: ").replaceFirstChar { it.uppercase() } + " · " +
            java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm").format(java.time.LocalDateTime.now())
    }

    /**
     * The morning brief ([panko.core.MorningBrief], which carries the old morning note's strong-signals warning):
     * once a morning, after the night is in and before 14:00, one notification with last night's numbers. "In" = you
     * woke at least 20 minutes ago and the night set in Settings is over, or you have been up for an hour (a trip to the bathroom at four is not the morning). The day is marked as decided
     * whether or not anything was sent.
     */
    @Synchronized
    private fun morningNote() {
        if (!prefs.morningBrief || prefs.demoRing) return
        val zone = java.time.ZoneId.systemDefault()
        val now = System.currentTimeMillis() / 1000
        val time = java.time.Instant.ofEpochSecond(now).atZone(zone)
        val today = time.toLocalDate()
        if (prefs.morningNoteDay == today.toEpochDay() || time.hour !in 4..13) return
        val insights = panko.app.data.Insights(db, zone, prefs.settings(), now)
        val night = insights.summary(today) ?: return
        val up = now - night.wakeUtc
        val nightOver = time.hour * 60 + time.minute >= prefs.nightEndMin
        if (up < 20 * 60 || (!nightOver && up < 60 * 60)) return
        prefs.morningNoteDay = today.toEpochDay()
        val brief = insights.morningBrief() ?: return
        db.log("Morning brief: ${brief.title}${if (brief.strain) " (strain)" else ""}")
        val n = Notification.Builder(this, ALERTS).setSmallIcon(R.drawable.ic_trip_origin).setContentTitle(brief.title)
            .setContentText(brief.lines.firstOrNull() ?: brief.verdict)
            .setStyle(Notification.BigTextStyle().bigText(brief.text)).setContentIntent(openApp()).setAutoCancel(true)
            .also { b -> feelActions(b) }.build()
        try { getSystemService(NotificationManager::class.java).notify(NOTIF_MORNING, n) } catch (_: SecurityException) {}
    }

    /** "How do you feel?" on the morning brief: three answers (2, 3, 4 on the 1–5 scale) that tune Ready ([panko.app.data.FeelCheckIn]). */
    private fun feelActions(b: Notification.Builder) {
        for ((i, a) in listOf("Not great" to 2, "OK" to 3, "Good" to 4).withIndex()) {
            val pi = PendingIntent.getBroadcast(this, 20 + i, Intent(this, panko.app.data.FeelReceiver::class.java)
                .setAction(panko.app.data.FeelCheckIn.ACTION).putExtra(panko.app.data.FeelCheckIn.EXTRA_FEEL, a.second),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, a.first, pi).build())
        }
    }

    /** Called by the session only when the status line actually changed. */
    private fun updateNotification() {
        if (destroyed) return
        try { getSystemService(NotificationManager::class.java).notify(NOTIF_ID, ongoing(session.statusText())) } catch (_: SecurityException) {}
    }
}

/** The adb debug commands' broadcast action (debuggable builds only). */
private const val DEBUG_ACTION = "io.usucap.panko.DEBUG"

/** Delivers the service's while-idle heartbeat (not exported: only this app's alarm can send it). */
class HeartbeatReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val service = RingService.instance ?: return
        val pending = goAsync()
        service.heartbeat { pending.finish() }
    }
}
