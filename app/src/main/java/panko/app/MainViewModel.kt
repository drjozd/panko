package panko.app

import panko.app.data.NotWorn
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import panko.app.data.UpdateCheck
import kotlinx.coroutines.withContext
import panko.app.alarm.WakeAlarm
import panko.app.data.AppSettings
import panko.app.data.Backup
import panko.app.data.FeelCheckIn
import panko.app.data.FirmwareLibrary
import panko.app.data.HealthConnectSync
import panko.app.data.ReadingKind
import panko.app.data.ScreenInputs
import panko.app.data.ScreenTimeRecorder
import panko.app.data.Screens
import panko.app.data.StorageUse
import panko.app.ring.GesturePresets
import panko.app.ring.LiveRing
import panko.app.ring.ReferenceHeart
import panko.app.ring.PankoAccessibility
import panko.app.ring.RingService
import panko.app.ui.Format
import panko.core.BodyTemperature
import panko.core.Bytes
import panko.core.Caffeine
import panko.core.Commands
import panko.core.FirmwareImage
import panko.core.FirmwareOffer
import panko.core.HeartRateProfile
import panko.core.ManualReading
import panko.core.PoseEngine
import panko.core.RingCatalog
import panko.core.RingNames
import panko.core.Vec3

/** Which day-by-day screen a date belongs to. */
enum class DayScreen { SLEEP, HEART, ACTIVITY }

/**
 * The bridge between screens and the rest of Panko: publishes screen state (computed off the main thread whenever
 * data, settings or the selected day change) and is the only place the UI reaches the ring service or the database.
 */
@OptIn(FlowPreview::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val panko = app as PankoApp
    private val db = panko.db
    val prefs = panko.prefs
    val live: StateFlow<LiveRing> = RingService.live
    val pulse: StateFlow<IntArray> = RingService.pulse
    val firmware: StateFlow<panko.app.ring.FirmwareUpdate> = RingService.firmware

    private val _settings = MutableStateFlow(prefs.snapshot())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()
    private val prefsListener = prefs.onChange { _settings.value = prefs.snapshot() }

    private val _accessibilityOn = MutableStateFlow(PankoAccessibility.instance != null)
    val accessibilityOn: StateFlow<Boolean> = _accessibilityOn.asStateFlow()

    /** Selected day per screen; null follows today, so a phone left overnight shows the new morning. */
    private val dates = DayScreen.values().associateWith { MutableStateFlow<LocalDate?>(null) }

    private val _screens = MutableStateFlow(Screens())
    val screens: StateFlow<Screens> = _screens.asStateFlow()
    private val _stored = MutableStateFlow("")
    /** "Stored: 132,408 minute values, 1,920 readings." */
    val stored: StateFlow<String> = _stored.asStateFlow()
    private val _storage = MutableStateFlow<StorageUse?>(null)
    /** How much space Panko's data takes on this phone, and what it is. */
    val storage: StateFlow<StorageUse?> = _storage.asStateFlow()

    private val poke = MutableStateFlow(0L)
    /** Bumped when the database changes from the app side (wipe, restore). */
    private val localVersion = panko.storeVersion

    /** True while a screen is collecting [screens] (the app is visible): no recomputing for nobody. */
    private val watching = MutableStateFlow(false)

    private val _workouts = MutableStateFlow<List<panko.core.Workout.Record>>(emptyList())
    /** Saved workouts, newest first. */
    val workouts: StateFlow<List<panko.core.Workout.Record>> = _workouts.asStateFlow()

    @Volatile private var countedVersion = -1L

    /**
     * Work off the main thread for something you tapped (a tag, a correction, a wipe). A failure (a full disk, the
     * database closing for a restart) is written to the event log; uncaught it would close the app under your finger.
     */
    private fun background(what: String, block: suspend () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        try { block() }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { db.log("$what failed: ${e.javaClass.simpleName}: ${e.message}") }
    }

    private suspend fun compute(base: ScreenInputs) = withContext(Dispatchers.IO) {
        val l = live.value
        val inputs = base.copy(dataVersion = l.dataVersion, storeVersion = localVersion.value,
            liveSteps = l.todaySteps, liveMetres = l.todayMetres, liveKcal = l.todayKcal, battery = l.battery, charging = l.onCharger)
        try {
            // a new time zone (travel, or the phone's setting) means new day boundaries: start a fresh engine
            _screens.value = panko.screenEngine().compute(inputs, System.currentTimeMillis() / 1000)
            // counting rows scans the tables; only when the data actually changed
            if (inputs.dataVersion * 1_000_000 + inputs.storeVersion != countedVersion) {
                countedVersion = inputs.dataVersion * 1_000_000 + inputs.storeVersion
                _stored.value = "Stored: %,d minute values, %,d readings.".format(db.count("minute"), db.count("reading"))
                _storage.value = db.storageUse()
            }
        } catch (e: Exception) {
            db.log("Screen refresh failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** The Trends sheet's days (read on first open, then kept by the screen engine). Null if reading failed. */
    suspend fun trends(): panko.app.data.TrendsState? = withContext(Dispatchers.IO) {
        val l = live.value
        try {
            panko.screenEngine().trends(ScreenInputs(settings.value.user, dataVersion = l.dataVersion, storeVersion = localVersion.value),
                System.currentTimeMillis() / 1000)
        } catch (e: Exception) { db.log("Trends failed: ${e.javaClass.simpleName}: ${e.message}"); null }
    }

    /** "Why did this change?" for Ready or the sleep score of [date]. Null if there's no score or reading failed. */
    suspend fun why(date: java.time.LocalDate, sleep: Boolean): panko.core.ScoreExplain.Explained? = withContext(Dispatchers.IO) {
        val l = live.value
        try {
            panko.screenEngine().why(ScreenInputs(settings.value.user, dataVersion = l.dataVersion, storeVersion = localVersion.value),
                System.currentTimeMillis() / 1000, date, sleep)
        } catch (e: Exception) { db.log("Why failed: ${e.javaClass.simpleName}: ${e.message}"); null }
    }

    /** Asks for fresh screens; ignored while nothing is on screen (the next subscriber triggers one anyway). */
    fun refresh() { if (watching.value) poke.value = System.nanoTime() }

    fun onResume() { _accessibilityOn.value = PankoAccessibility.instance != null; refresh(); recordScreenTime(); service?.appOpened(); checkForUpdate() }

    /** The daily update check (does nothing while it's off or when one ran in the last day); [force] for "Check now". */
    fun checkForUpdate(force: Boolean = false, done: (UpdateCheck.Result) -> Unit = {}) {
        viewModelScope.launch {
            val r = try { UpdateCheck.run(getApplication(), prefs, force) } catch (e: Exception) { UpdateCheck.Result.Failed(e.message ?: "") }
            if (r is UpdateCheck.Result.Failed) runCatching { db.log("Update check failed: ${r.why}") }
            done(r)
        }
    }

    /** Screen time for recent nights (does nothing while it's off or without Usage Access). */
    fun recordScreenTime() {
        background("Screen time") { if (ScreenTimeRecorder.record(getApplication(), db, prefs) > 0) refresh() }
    }

    override fun onCleared() { prefs.removeListener(prefsListener); super.onCleared() }

    // ---- days ------------------------------------------------------------------------------------

    /** Moves [screen] one day back or forward from [shown]; reaching today goes back to following today. */
    fun stepDay(screen: DayScreen, shown: LocalDate, delta: Long) {
        val today = LocalDate.now()
        val next = shown.plusDays(delta)
        if (next > today) return
        dates.getValue(screen).value = if (next == today) null else next
    }

    fun showToday(screen: DayScreen) { dates.getValue(screen).value = null }

    // ---- ring --------------------------------------------------------------------------------------

    private val service: RingService? get() = RingService.instance

    fun sync() = service?.syncNow(1)

    /** Reads a firmware file the user picked: the image, or why it can't go on the ring, in plain words. */
    suspend fun readFirmware(uri: Uri): Result<FirmwareImage> = withContext(Dispatchers.IO) {
        runCatching {
            val r = getApplication<Application>().contentResolver
            // at most one byte past a slot (enough to tell it's too big); readNBytes needs Android 13
            val bytes = r.openInputStream(uri)?.use { input ->
                val buf = ByteArray(FirmwareImage.SLOT + 1)
                var n = 0
                while (n < buf.size) { val got = input.read(buf, n, buf.size - n); if (got < 0) break; n += got }
                buf.copyOf(n)
            }
                ?: throw IllegalArgumentException("Couldn't open that file.")
            FirmwareImage.parse(bytes)
        }
    }

    /** [untestedOk]: the owner of a ring of an untested model accepted the warning ([panko.core.RingModel]). */
    fun updateFirmware(image: FirmwareImage, untestedOk: Boolean = false) = service?.updateFirmware(image, untestedOk)

    /** The newest Panko firmware this app carries (or the phone's firmware folder holds), or null if none. */
    suspend fun newestFirmware(): FirmwareImage? = withContext(Dispatchers.IO) {
        runCatching { firmwareLibrary.scan().first.map { it.image }.filter { it.isPanko }.maxByOrNull { it.number } }.getOrNull()
    }

    // ---- "ring update found" -----------------------------------------------------------------

    data class FirmwareOfferUi(val image: FirmwareImage, val notes: String?, val from: String?)
    private val firmwareLibrary = FirmwareLibrary(app)
    private val _firmwareOffer = MutableStateFlow<FirmwareOfferUi?>(null)
    /** Newer firmware than the ring runs, not put off: the update sheet shows while this is set. */
    val firmwareOffer: StateFlow<FirmwareOfferUi?> = _firmwareOffer.asStateFlow()
    private var skippedFiles = emptySet<String>()
    /**
     * The newest firmware this app carries that is newer than the ring's, whatever "Install later" said: the Ring page
     * keeps an Update button for it, so putting the prompt off never leaves an update out of reach.
     */
    private val _firmwareAvailable = MutableStateFlow<FirmwareImage?>(null)
    val firmwareAvailable: StateFlow<FirmwareImage?> = _firmwareAvailable.asStateFlow()

    /** Looks in the app and the phone's firmware folder for something newer than the connected ring runs. */
    fun checkFirmwareOffer() = background("Looking for ring updates") {
        val l = live.value
        if (!l.connected || prefs.demoRing) { _firmwareOffer.value = null; _firmwareAvailable.value = null; return@background }
        if (firmware.value.running) { _firmwareOffer.value = null; return@background }
        val (entries, bad) = try { firmwareLibrary.scan() } catch (e: Exception) { db.log("Firmware folder unreadable: ${e.message}"); return@background }
        bad.filter { it.first !in skippedFiles }.forEach { db.log("Firmware file ${it.first} left out: ${it.second}") }
        skippedFiles = bad.map { it.first }.toSet()
        val pick = FirmwareOffer.pick(entries.map { it.image }, l.firmware, firmwareLibrary.snoozed(System.currentTimeMillis()))
        val from = FirmwareImage.ringLabel(l.firmware)
        _firmwareAvailable.value = FirmwareOffer.pick(entries.map { it.image }, l.firmware, emptySet())
        _firmwareOffer.value = pick?.let { p -> FirmwareOfferUi(p, entries.firstOrNull { it.image === p }?.notes, from) }
    }

    fun installOfferedFirmware(image: FirmwareImage) { _firmwareOffer.value = null; updateFirmware(image) }

    fun installFirmwareLater(image: FirmwareImage) {
        firmwareLibrary.snooze(image.label, System.currentTimeMillis())
        _firmwareOffer.value = null
        db.log("Firmware ${image.label}: install later (asks again in a day)")
    }
    fun cancelFirmwareUpdate() = service?.cancelFirmwareUpdate()
    fun dismissFirmwareUpdate() = service?.dismissFirmwareUpdate()
    fun measureHeartRate() = service?.measureHeartRate()
    fun measureSpo2() = service?.measureSpo2()
    fun measureTemperature() = service?.readTemperature()
    /** Developer: a heart-rate reading with the raw pulse stream on (firmware V124+). The outcome goes to the event log. */
    fun recordPulse() = service?.recordPulse()
    fun markPulse() = service?.markPulse()
    /** Developer: a watch or chest strap's heart rate, recorded beside the ring's ([ReferenceHeart]). */
    val referenceHeart: StateFlow<ReferenceHeart.State> = ReferenceHeart.state
    fun toggleReferenceHeart() { if (referenceHeart.value.on) service?.stopReferenceHeart() else service?.startReferenceHeart() }

    fun startWorkout(kind: panko.core.Workout.Kind) = service?.startWorkout(kind)
    fun stopWorkout() = service?.stopWorkout()
    fun markActivity(label: String) = service?.markActivity(label)
    private fun loadWorkouts() = background("Reading workouts") { _workouts.value = db.workouts(120) }

    /**
     * Saves a reading you took with another device. A temperature taken in the last 5 minutes is paired with a fresh
     * chip reading: Panko asks the ring now and waits up to 10 s, or takes one from the last 5 minutes. Older entries
     * (and a ring that didn't answer) are paired later with the chip minutes stored around them. Written to Health
     * Connect straight away when that's on. [done] gets what to tell you.
     */
    fun saveReading(r: ManualReading, done: (String) -> Unit) = viewModelScope.launch {
        val now = System.currentTimeMillis() / 1000
        r.problem(now)?.let { done(it); return@launch }
        var chip: Double? = null
        val l0 = live.value
        if (r.kind == ManualReading.Kind.TEMPERATURE && now - r.utc <= 300 && l0.connected && !l0.onCharger) {
            service?.readTemperature()
            val fresh = kotlinx.coroutines.withTimeoutOrNull(10_000) { live.first { it.chipTemp != null && it.chipTempAtUtc >= now } }
            chip = (fresh ?: live.value.takeIf { it.chipTemp != null && now - it.chipTempAtUtc <= 300 })?.chipTemp
        }
        val saved = r.copy(ringChip = chip, enteredUtc = now)
        val id = try { withContext(Dispatchers.IO) { db.putManual(saved) } }
            catch (e: Exception) { db.log("Saving a reading failed: ${e.javaClass.simpleName}: ${e.message}"); done("Couldn't save: ${e.message}"); return@launch }
        refresh()
        val hc = if (!prefs.healthConnect) null else withContext(Dispatchers.IO) {
            runCatching { HealthConnectSync.writeManual(getApplication(), listOf(saved.copy(id = id))) }
                .getOrElse { db.log("Health Connect: ${it.javaClass.simpleName}: ${it.message}"); null }
        }
        done(hc ?: when {
            r.kind != ManualReading.Kind.TEMPERATURE -> "Saved"
            chip != null && chip < BodyTemperature.WORN_MIN_C ->
                "Saved. The ring read %.1f °C, so it wasn't on your finger: this one can't teach it".format(chip)
            chip != null -> "Saved, with the ring's %.1f °C. Panko's estimate now learns from it".format(chip)
            else -> "Saved. Panko pairs it with what the ring read around that time"
        })
    }

    /** Deletes a reading you typed in, here and in Health Connect. */
    fun removeReading(r: ManualReading) = background("Deleting the reading") {
        db.removeManual(r.id)
        refresh()
        if (prefs.healthConnect) runCatching { HealthConnectSync.deleteManual(getApplication(), r) }
            .onFailure { db.log("Health Connect: ${it.javaClass.simpleName}: ${it.message}") }
    }
    fun disconnect() = service?.disconnect()
    fun setFinding(on: Boolean) = service?.setFinding(on)
    /** The saved ring, for the finder's scan. */
    val ringAddress: String? get() = prefs.ringAddress
    fun forget() {
        val s = service
        if (s != null) s.forget() else { prefs.ringAddress = null; prefs.ringName = null }
    }

    /** Connects to the chosen ring, starting the service if needed. */
    fun connectTo(address: String, name: String?) {
        prefs.ringAddress = address; prefs.ringName = name; prefs.keepConnected = true
        // a factory ring says its colour in its name; keep it, because after Panko's firmware it no longer does
        RingCatalog.fromName(name)?.let { if (RingNames.of(prefs.ringColours, address) == null) prefs.colourRing(address, it.colour) }
        val s = service
        if (s != null) s.connectTo(address, name) else startService()
    }

    /** Validates a typed MAC address and connects. Returns an error message, or null when it's fine. */
    fun connectToTyped(raw: String): String? {
        val a = raw.trim().uppercase().replace('-', ':')
        if (!android.bluetooth.BluetoothAdapter.checkBluetoothAddress(a)) return "That isn't an address like 02:00:00:AB:CD:EF"
        connectTo(a, prefs.ringName ?: "Ring")
        return null
    }

    fun reconnect() { prefs.keepConnected = true; startService(); service?.reconnect() }

    fun startService() = (getApplication<Application>() as PankoApp).startRingService()

    /** Changes a setting only Panko uses (screens, gestures, reminders). */
    fun changeSetting(change: panko.app.data.Prefs.() -> Unit) = prefs.change()

    /**
     * Health Connect on or off. On only sticks once Android has granted at least one write permission; then the
     * history is written straight away. Returns what to tell you.
     */
    suspend fun setHealthConnect(on: Boolean): String {
        if (!on) { prefs.healthConnect = false; return "Panko stopped writing to Health Connect. What's there stays until you delete it in Health Connect." }
        val granted = withContext(Dispatchers.IO) { HealthConnectSync.granted(getApplication()) }
        if (granted.isEmpty()) return "Health Connect didn't allow Panko to write anything"
        prefs.healthConnect = true
        withContext(Dispatchers.IO) {
            RingService.instance?.healthConnect(force = true) ?: run {
                val line = try { HealthConnectSync.run(getApplication(), db, prefs) }
                    catch (e: Exception) { "Health Connect: failed (${e.javaClass.simpleName}: ${e.message})" }
                db.log(line); prefs.healthConnectStatus = line.removePrefix("Health Connect: ").replaceFirstChar { it.uppercase() }
            }
        }
        return prefs.healthConnectStatus ?: "Health Connect on"
    }

    /** The Bluetooth remote: on/off, what it's connected to, and the devices it could connect to. */
    val remote get() = panko.remote.status
    fun setRemote(on: Boolean) {
        prefs.remoteOn = on
        if (on) panko.remote.start() else {
            panko.remote.stop()
            // no TV any more: the remote's keys can't go anywhere, so the gestures go back as they were
            if (GesturePresets.current(prefs) == GesturePresets.Preset.TV) restoreGestures()
        }
    }

    /** Switching auto-TV on while a TV is already connected applies it now, not at the next connect. */
    fun setAutoTv(on: Boolean) {
        prefs.autoTvPreset = on
        panko.contextGestures.settingsChanged()
    }

    /** Smart alarm settings: every change sets the next alarm again. */
    fun setSmartAlarm(change: panko.app.data.Prefs.() -> Unit) { prefs.change(); WakeAlarm.schedule(getApplication()) }

    /** Knocks for calls and camera, automatic presets and their rules (Gestures › Automatic presets). */
    fun setContextGestures(change: panko.app.data.Prefs.() -> Unit) { prefs.change(); panko.contextGestures.settingsChanged() }

    /** Apps with a launcher icon, as (package, name), for a new automatic-preset rule. */
    suspend fun launchableApps(): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val pm = getApplication<Application>().packageManager
        try {
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .filter { it.first != getApplication<Application>().packageName }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
        } catch (_: Exception) { emptyList() }
    }
    fun remoteCandidates() = panko.remote.pairedDevices()
    fun connectRemote(address: String) = panko.remote.connect(address)
    /**
     * Music while a layout is saved (you're on TV) puts that layout back rather than throwing it away; TV saves yours
     * first. Returns what's now in use.
     */
    fun usePreset(p: GesturePresets.Preset) {
        panko.contextGestures.manual()
        if (p == GesturePresets.Preset.MUSIC && prefs.savedActions != null) restoreGestures()
        else { GesturePresets.apply(prefs, p); service?.refreshSensors() }
    }

    /** Puts back the gestures as they were before the TV-remote preset. */
    fun restoreGestures() { if (GesturePresets.restore(prefs)) service?.refreshSensors() }

    /** Knock switches: the ring only reports knocks while something listens, so the service re-sends its switch. */
    fun setKnocks(change: panko.app.data.Prefs.() -> Unit) { prefs.change(); service?.refreshSensors() }

    /** Changes a setting the ring itself needs to know about, then re-sends the ring's settings. */
    fun updateRingSetting(change: () -> Unit) { change(); service?.applySettings() }

    fun setHeartRateProfile(p: HeartRateProfile) = updateRingSetting { prefs.heartRateProfile = p }

    /** What a raw console line would do. */
    sealed class RawResult {
        object Sent : RawResult()
        class NeedsConfirmation(val packet: ByteArray) : RawResult()
        data class Error(val message: String) : RawResult()
    }

    private var dangerUnlocked = false

    fun sendRaw(text: String): RawResult {
        val bytes = try { Bytes.parseHex(text) } catch (e: IllegalArgumentException) { null }
        return when {
            bytes == null || bytes.isEmpty() || bytes.size > 20 -> RawResult.Error("Enter 1 to 20 hex bytes, e.g. 0c")
            service == null || !live.value.connected -> RawResult.Error("The ring isn't connected")
            Commands.isDangerous(bytes) && !dangerUnlocked -> RawResult.NeedsConfirmation(bytes)
            else -> { service?.send(Commands.normalise(bytes)); RawResult.Sent }
        }
    }

    /** Sends a risky packet the user confirmed; risky commands stay unlocked until Panko restarts. */
    fun sendConfirmed(packet: ByteArray) { dangerUnlocked = true; service?.send(Commands.normalise(packet)) }

    fun requestDeviceInfo() = service?.send(Commands.deviceInfo())
    fun requestFeatures() = service?.send(Commands.features())

    /** Recent packets and events for the developer page (read off the main thread). */
    suspend fun developerLog() = withContext(Dispatchers.IO) {
        try { db.recentRaw(60) to db.recentLog(60) } catch (e: Exception) { emptyList<panko.app.data.Db.Packet>() to listOf(System.currentTimeMillis() to "The logs couldn't be read: ${e.message}") }
    }

    // ---- gestures -------------------------------------------------------------------------------------

    fun setGestures(on: Boolean) {
        val s = service
        if (s != null) s.setGestures(on) else prefs.gesturesOn = on
    }

    fun updateGestureTuning(change: () -> Unit) { change(); service?.reloadGestureSettings() }

    fun setStreamRate(rate: Int) { prefs.streamRate = rate; service?.reloadGestureSettings(); service?.setGestures(prefs.gesturesOn) }

    fun setCalibrating(on: Boolean) { service?.calibrating = on }

    val samples get() = RingService.samples

    /** Live packets for the developer console. */
    val packets get() = RingService.packets

    fun saveCalibration(poses: Map<PoseEngine.Pose, Vec3>) { prefs.calibration = PoseEngine.encode(poses); service?.reloadGestureSettings() }

    // ---- tags and data -------------------------------------------------------------------------------

    fun addTag(name: String) {
        val clean = name.trim().take(40)
        if (clean.isEmpty()) return
        background("Adding the tag") { db.addTag(LocalDate.now(), clean, System.currentTimeMillis() / 1000); refresh() }
    }

    /** A caffeinated drink: a tag like any other, plus its mg as a reading at the same moment. */
    fun addCaffeine(drink: Caffeine.Drink) {
        val mg = prefs.caffeineMg(drink)
        background("Adding the drink") {
            val t = System.currentTimeMillis() / 1000
            db.addTag(LocalDate.now(), drink.label, t)
            db.putReading(ReadingKind.CAFFEINE, t, mg, null, null, drink.label)
            refresh()
        }
    }

    /** "How do you feel?" this morning (1–5): stored, and Ready's tuning fitted again. */
    fun setFeel(feel: Int) {
        background("Feel answer") { try { FeelCheckIn.record(panko, feel) } finally { refresh() } }
    }

    /** Back to plain Ready; answers from now on start a new tuning. */
    fun resetTuning() { FeelCheckIn.reset(prefs); refresh() }

    fun removeTag(id: Long) { background("Removing the tag") { db.removeTag(id); refresh() } }

    // ---- fix this night (Sleep) ---------------------------------------------------------------------

    /** Saves a correction to a night and re-scores that night (only its days leave the screen engine's caches). */
    /** Body › Not worn: leaves the readings of [fromUtc, toUtc) out of everything, until [removeNotWorn]. */
    fun markNotWorn(fromUtc: Long, toUtc: Long) {
        if (toUtc <= fromUtc) return
        viewModelScope.launch(Dispatchers.IO) {
            db.addNotWorn(NotWorn(fromUtc, toUtc), System.currentTimeMillis() / 1000)
            panko.screenEngine().touch(*daysOf(fromUtc, toUtc)); refresh()
        }
    }

    fun removeNotWorn(n: NotWorn) {
        viewModelScope.launch(Dispatchers.IO) { db.removeNotWorn(n.id); panko.screenEngine().touch(*daysOf(n.fromUtc, n.toUtc)); refresh() }
    }

    private fun daysOf(fromUtc: Long, toUtc: Long): Array<LocalDate> {
        val zone = java.time.ZoneId.systemDefault()
        val a = java.time.Instant.ofEpochSecond(fromUtc).atZone(zone).toLocalDate(); val b = java.time.Instant.ofEpochSecond(toUtc - 1).atZone(zone).toLocalDate()
        return generateSequence(a) { it.plusDays(1) }.takeWhile { it <= b }.toList().toTypedArray()
    }

    fun addNightEdit(e: panko.core.NightEdits.Edit) {
        background("Saving the night's correction") { db.addNightEdit(e.copy(madeUtc = System.currentTimeMillis() / 1000)); panko.screenEngine().touch(e.date); refresh() }
    }

    fun undoNightEdit(day: LocalDate) { background("Undoing the night's correction") { db.undoNightEdit(day); panko.screenEngine().touch(day); refresh() } }

    fun resetNight(day: LocalDate) { background("Resetting the night") { db.resetNight(day); panko.screenEngine().touch(day); refresh() } }

    fun wipeAll() {
        val s = service
        // with the ring connected, the wipe runs on its thread so a sync in flight can't undo it
        if (s != null) s.wipe { localVersion.value++; refresh(); loadWorkouts() }
        else background("Wiping the data") { db.wipe(); prefs.historyCompleteUtc = 0; prefs.syncLedger = null; prefs.restNextSeq = 0; localVersion.value++; refresh(); loadWorkouts() }
    }

    suspend fun export(uri: Uri): String = withContext(Dispatchers.IO) {
        try { Backup.export(getApplication(), db, uri); "Export saved" } catch (e: Exception) { "Export failed: ${e.message}" }
    }

    /** Saves the packet and event logs wherever you pick (Drive, Downloads, …), then clears them from the phone. */
    suspend fun saveLogsAndClear(uri: Uri): String = withContext(Dispatchers.IO) {
        try {
            // only what the zip holds is cleared: rows logged while it was written stay
            val cutoff = System.currentTimeMillis()
            Backup.exportLogs(getApplication(), db, uri)
            val before = db.storageUse().fileBytes
            db.clearLogs(beforeMs = cutoff); countedVersion = -1L; refresh()   // logs aren't on any screen: just recount
            "Logs saved. Freed " + Format.bytes((before - db.storageUse().fileBytes).coerceAtLeast(0))
        } catch (e: Exception) { "Couldn't save the logs, so nothing was cleared: ${e.message}" }
    }

    /** Clears the logs up to the end of [through] (a day in the phone's time zone), or all of them. */
    fun clearLogs(through: java.time.LocalDate? = null) = background("Clearing the logs") {
        db.clearLogs(through?.plusDays(1)?.atStartOfDay(java.time.ZoneId.systemDefault())?.toInstant()?.toEpochMilli())
        countedVersion = -1L; refresh()   // logs aren't on any screen: just recount
    }

    /** Stages a backup and restarts Panko on it. Returns an error message, or null (the process is about to end). */
    suspend fun restore(uri: Uri): String? {
        if (prefs.demoRing) return "Switch off the simulated ring first: a backup restores your own data."
        val err = withContext(Dispatchers.IO) { try { Backup.restore(getApplication(), uri) } catch (e: Exception) { e.message ?: "Restore failed" } }
        // the history marker is reset when the restore is swapped in at the next start, not now, while the
        // ring service may still finish a sync and write it back
        if (err == null) restart()
        return err
    }

    /**
     * Switches between your ring and the simulated one. Each has its own database, so Panko restarts to open the
     * other one; your own data is never touched.
     */
    fun setDemoRing(on: Boolean) {
        prefs.demoRing = on
        prefs.keepConnected = true
        prefs.historyCompleteUtc = 0
        prefs.syncLedger = null
        restart()
    }

    private fun restart() {
        val app = getApplication<Application>()
        app.stopService(Intent(app, RingService::class.java))
        viewModelScope.launch {
            delay(300)
            // fold the WAL into the main file and close it, so nothing recent is lost when the process ends
            withContext(Dispatchers.IO) { runCatching { db.close() } }
            app.packageManager.getLaunchIntentForPackage(app.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)?.let(app::startActivity)
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    // ---- start ---------------------------------------------------------------------------------------
    // Last in the class on purpose. These launches run at once (Main.immediate), and Kotlin fills in properties from
    // top to bottom: anything declared below an init block is still null while it runs. Build 155 crashed on every
    // start that way. At the bottom there is nothing below. MainViewModelTest starts the app to prove it.

    init {
        viewModelScope.launch {
            _screens.subscriptionCount.map { it > 0 }.distinctUntilChanged().collect { watching.value = it; if (it) refresh() }
        }
        viewModelScope.launch { live.map { it.dataVersion }.distinctUntilChanged().collect { refresh() } }
        // live step pushes arrive with every step; a screen refresh every few seconds is plenty
        viewModelScope.launch { live.map { Triple(it.todaySteps, it.battery, it.onCharger) }.distinctUntilChanged().sample(4_000).collect { refresh() } }
        // a finished spot check adds a reading worth showing straight away
        viewModelScope.launch { live.map { it.spot?.running }.distinctUntilChanged().collect { if (it == false) refresh() } }
        // a workout that just ended is in the list (also read once at start: running is null then)
        viewModelScope.launch { live.map { it.workout?.running }.distinctUntilChanged().collect { if (it != true) loadWorkouts() } }
        // the clock moves even when nothing else does ("5 min ago", a new day at midnight)
        viewModelScope.launch { while (true) { delay(60_000); refresh() } }
        viewModelScope.launch {
            combine(poke, settings, dates.getValue(DayScreen.SLEEP), dates.getValue(DayScreen.HEART), dates.getValue(DayScreen.ACTIVITY)) { _, s, sd, hd, ad ->
                ScreenInputs(s.user, sd, hd, ad)
            }.conflate().collect { compute(it) }
        }
    }
}
