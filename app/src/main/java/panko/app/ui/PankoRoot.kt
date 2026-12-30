package panko.app.ui

import panko.app.ui.screens.FindRingSheet
import panko.core.Proximity
import panko.app.ring.RingFinder
import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalView
import android.media.ToneGenerator
import android.media.AudioManager
import android.content.Intent
import android.Manifest
import android.os.Build
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import panko.app.ui.components.LoopPart
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import panko.app.DayScreen
import panko.app.MainViewModel
import panko.app.R
import panko.app.data.Db
import panko.app.ring.RingScanner
import panko.app.ui.components.DialPicker
import panko.app.ui.components.TimeDialPicker
import panko.app.ui.components.ChoiceDialog
import panko.app.ui.components.ConfirmDialog
import panko.app.ui.components.InfoDialog
import panko.app.ui.components.ProfileDialog
import panko.app.ui.components.TextDialog
import panko.app.ui.screens.ActivityActions
import panko.app.ui.screens.ActivityScreen
import panko.app.ui.screens.CalibrationScreen
import panko.app.ui.screens.DeveloperActions
import panko.app.ui.screens.DeveloperScreen
import panko.app.ui.screens.Field
import panko.app.ui.screens.GestureActions
import panko.app.ui.screens.GesturesScreen
import panko.app.ui.screens.HeartActions
import panko.app.ui.screens.HeartScreen
import panko.app.ui.screens.RingActions
import panko.app.ui.screens.RingScreen
import panko.app.ui.screens.FirmwareScreen
import panko.app.ui.screens.FirmwareActions
import panko.app.ui.screens.ScanSheet
import panko.app.ui.screens.SettingsScreen
import panko.app.ui.screens.SleepScreen
import panko.app.ui.screens.TodayActions
import panko.app.ui.screens.TodayScreen
import panko.app.ui.theme.Panko
import java.time.LocalDate
import java.time.ZoneId

enum class Tab(val label: String, val icon: Int, val iconSelected: Int, /** Where on the ring this tab lives; null when it isn't on it. */ val part: LoopPart? = null) {
    TODAY("Today", R.drawable.ic_sunny, R.drawable.ic_sunny_fill),
    SLEEP("Sleep", R.drawable.ic_bedtime, R.drawable.ic_bedtime_fill, LoopPart.SLEEP),
    ACTIVITY("Activity", R.drawable.ic_directions_walk, R.drawable.ic_directions_walk_fill, LoopPart.STEPS),
    BODY("Body", R.drawable.ic_favorite, R.drawable.ic_favorite_fill, LoopPart.HEART),
    GESTURES("Gestures", R.drawable.ic_back_hand, R.drawable.ic_back_hand_fill),
}

/** Full-screen pages that open over the tabs: the ring (from Today's status pill) and Settings (Today's gear). */
enum class Page { RING, CALIBRATION, SETTINGS, DEVELOPER, FIRMWARE, TRAINER }

/** The dialogs the root can show; one at a time. */
private sealed class Dialog {
    data class Edit(val field: Field) : Dialog()
    object Profile : Dialog()
    object CustomTag : Dialog()
    object EnterAddress : Dialog()
    object NameRing : Dialog()
    object ColourRing : Dialog()
    object ConfirmDelete : Dialog()
    object ConfirmClearLogs : Dialog()
    class RemoteHosts(val devices: List<Pair<String, String>>) : Dialog()
    data class ConfirmRestore(val uri: Uri) : Dialog()
    data class ConfirmDemo(val on: Boolean) : Dialog()
    class ConfirmRisky(val packet: ByteArray) : Dialog()
    object HistoryHelp : Dialog()
    class ConfirmFirmware(val image: panko.core.FirmwareImage) : Dialog()
    /** The warning before Panko's firmware goes on a ring model it hasn't been tested on ([panko.core.RingModel]). */
    class UntestedRing(val code: Int) : Dialog()
    class FirmwareRefused(val why: String) : Dialog()
}

/** Root of the UI; the score-ring style from Settings applies everywhere below it. */
@Composable
fun PankoRoot(vm: MainViewModel) {
    val st by vm.settings.collectAsStateWithLifecycle()
    androidx.compose.runtime.CompositionLocalProvider(
    ) { PankoContent(vm) }
}

/**
 * The app frame: five tabs, a few full-screen pages and the dialogs they open. Screens only receive state and
 * callbacks; every callback goes through [MainViewModel].
 */
@Composable
private fun PankoContent(vm: MainViewModel) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    // read on every pass: the phone may have changed time zone while Panko was open
    val zone = ZoneId.systemDefault()
    val screens by vm.screens.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val workouts by vm.workouts.collectAsStateWithLifecycle()
    var continuous by remember { mutableStateOf(vm.prefs.continuousHeart) }
    val referenceHeart by vm.referenceHeart.collectAsStateWithLifecycle()
    val firmware by vm.firmware.collectAsStateWithLifecycle()
    val pulse = vm.pulse.collectAsStateWithLifecycle()   // read only where it is drawn
    val settings by vm.settings.collectAsStateWithLifecycle()
    val accessibilityOn by vm.accessibilityOn.collectAsStateWithLifecycle()
    val stored by vm.stored.collectAsStateWithLifecycle()
    val storage by vm.storage.collectAsStateWithLifecycle()
    val remoteStatus by vm.remote.collectAsStateWithLifecycle()
    val today = LocalDate.now(zone)
    val nowUtc = System.currentTimeMillis() / 1000
    val prefs = vm.prefs

    var tab by rememberSaveable { mutableStateOf(Tab.TODAY) }
    var page by rememberSaveable { mutableStateOf<Page?>(null) }
    var dialog by remember { mutableStateOf<Dialog?>(null) }
    val ringStage = remember { panko.app.ui.components.RingStage() }
    var showTags by remember { mutableStateOf(false) }
    /** The reading sheet is open, on this kind. */
    var addReading by remember { mutableStateOf<panko.core.ManualReading.Kind?>(null) }
    var showAlarm by remember { mutableStateOf(false) }
    var showTrends by remember { mutableStateOf(false) }
    /** "Why did this change?": Ready (false) or the sleep score (true) of that morning. */
    var why by remember { mutableStateOf<Pair<Boolean, LocalDate>?>(null) }
    var showCaffeine by remember { mutableStateOf(false) }
    var showAutomations by remember { mutableStateOf(false) }
    // the Ring page opens from Today's pill or from Settings; back returns to where it came from
    var ringFromSettings by rememberSaveable { mutableStateOf(false) }
    val scanner = remember { RingScanner(ctx) }
    var scanning by remember { mutableStateOf(false) }
    val scanState by scanner.state.collectAsState()
    DisposableEffect(scanner) { onDispose { scanner.stop() } }
    // find my ring: the scan for its broadcast here, the link's signal from the service, beeps while the sheet is open
    val finder = remember(settings.ringAddress) { RingFinder(ctx, settings.ringAddress) }
    var finding by remember { mutableStateOf(false) }
    var findBeep by rememberSaveable { mutableStateOf(true) }
    val findState by finder.state.collectAsState()
    fun stopFinding() { finder.stop(); vm.setFinding(false); finding = false }
    DisposableEffect(finder) { onDispose { finder.stop(); vm.setFinding(false) } }
    LaunchedEffect(finding, live.rssiAtMs) { if (finding) finder.onLink(live.rssi, live.rssiAtMs) }
    val view = LocalView.current
    DisposableEffect(finding) { view.keepScreenOn = finding; onDispose { view.keepScreenOn = false } }
    LaunchedEffect(finding, findBeep) {
        if (!finding || !findBeep) return@LaunchedEffect
        val tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (_: RuntimeException) { return@LaunchedEffect }
        try {
            while (true) {
                val r = finder.state.value.reading
                if (r.dbm == null) { delay(400); continue }
                tone.startTone(ToneGenerator.TONE_PROP_BEEP, 50)
                delay(Proximity.beepEveryMs(r.strength))
            }
        } finally { tone.release() }
    }
    // one scroll position per screen, kept while you switch tabs
    val lists = Tab.values().associateWith { rememberLazyListState() }
    val gesturesList = rememberLazyListState()
    val settingsList = rememberLazyListState()

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

    // firmware update: pick a .bin, check it, confirm, then watch it go on the Firmware page
    var lastFirmware by remember { mutableStateOf<panko.core.FirmwareImage?>(null) }
    // the untested ring model whose owner accepted the warning this time round (null: none)
    var untestedAccepted by remember { mutableStateOf<Int?>(null) }
    fun untestedOk() = (panko.core.RingModel.check(live.firmware) as? panko.core.RingModel.Check.Untested)?.code.let { it != null && it == untestedAccepted }
    val firmwareLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            vm.readFirmware(uri).fold({ dialog = Dialog.ConfirmFirmware(it) },
                { dialog = Dialog.FirmwareRefused(it.message ?: "That file can't go on the ring.") })
        }
    }
    fun pickFirmware() = firmwareLauncher.launch(arrayOf("application/octet-stream", "*/*"))
    // "ring update found": look whenever the ring (re)connects, reports its version, or Panko comes back to the front
    val firmwareOffer by vm.firmwareOffer.collectAsStateWithLifecycle()
    val firmwareAvailable by vm.firmwareAvailable.collectAsStateWithLifecycle()
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(live.connected, live.firmware, firmware.running) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) { vm.checkFirmwareOffer() }
    }
    // keep the screen on while the ring's firmware is being sent and installed
    DisposableEffect(firmware.running) { if (firmware.running) view.keepScreenOn = true; onDispose { if (!finding) view.keepScreenOn = false } }

    BackHandler(enabled = page != null || tab != Tab.TODAY) {
        page = when (page) { Page.DEVELOPER -> Page.SETTINGS; Page.RING -> if (ringFromSettings) Page.SETTINGS else null
            Page.FIRMWARE -> Page.RING
            null -> { tab = Tab.TODAY; null }; else -> null }
    }

    // the TV or computer finds the phone only while it's visible; Android asks before making it so
    val visibleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode != android.app.Activity.RESULT_CANCELED) toast("Visible for 3 minutes: pair from the TV or computer now")
    }
    val advertisePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) visibleLauncher.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180))
        else toast("Panko needs Nearby devices permission to be visible")
    }
    val logsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch { toast(vm.saveLogsAndClear(uri)) }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch { toast(vm.export(uri)) }
    }
    // Health Connect asks for its own permissions on its own screen; what comes back is what you allowed
    val healthConnectLauncher = rememberLauncherForActivityResult(panko.app.data.HealthConnectSync.permissionContract()) { _ ->
        scope.launch { toast(vm.setHealthConnect(true)) }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) dialog = Dialog.ConfirmRestore(uri)
    }

    val ringActions = RingActions(
        chooseRing = { scanning = true; scanner.start() },
        connect = vm::reconnect,
        disconnect = { vm.disconnect() },
        forget = vm::forget,
        nameRing = { dialog = Dialog.NameRing },
        colourRing = { dialog = Dialog.ColourRing },
        sync = { vm.sync() },
        findRing = { finding = true; finder.start(); vm.setFinding(true) },
        openGestures = { page = null; tab = Tab.GESTURES },
        edit = { dialog = Dialog.Edit(it) },
        setOvernightMotion = { on -> vm.updateRingSetting { prefs.overnightMotion = on } },
        allowBackground = {
            @Suppress("BatteryLife")
            ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
        },
        setDemo = { dialog = Dialog.ConfirmDemo(it) },
        export = { exportLauncher.launch("panko-export-${LocalDate.now()}.zip") },
        restore = { restoreLauncher.launch(arrayOf("*/*")) },
        deleteAll = { dialog = Dialog.ConfirmDelete },
        saveLogs = { logsLauncher.launch("panko-logs-${LocalDate.now()}.zip") },
        clearLogs = { dialog = Dialog.ConfirmClearLogs },
        openDeveloper = { page = Page.DEVELOPER },
        updateFirmware = {
            val model = panko.core.RingModel.check(live.firmware)
            when {
                firmware.running -> page = Page.FIRMWARE
                // a model Panko's firmware hasn't run on: the warning first, every time
                model is panko.core.RingModel.Check.Untested -> dialog = Dialog.UntestedRing(model.code)
                else -> pickFirmware()
            }
        },
        installRingUpdate = { if (firmware.running) page = Page.FIRMWARE else firmwareAvailable?.let { dialog = Dialog.ConfirmFirmware(it) } },
        openSettings = { page = Page.SETTINGS },
        replayWelcome = { page = null; prefs.introSeen = false; prefs.setupDone = false },
        openRing = { ringFromSettings = true; page = Page.RING },
        statusNotification = {
            ctx.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, panko.app.ring.RingService.STATUS_CHANNEL))
        },
        setProfile = vm::setHeartRateProfile,
        setBatteryGuard = { v -> vm.changeSetting { batteryGuard = v } },
        setNudges = { v -> vm.changeSetting { nudgesSet = v } },
        setAdaptiveGoal = { v -> vm.changeSetting { adaptiveGoal = v } },
        setRestMode = { v -> vm.changeSetting { restMode = v } },
        setMorningBrief = { v -> vm.changeSetting { morningBrief = v } },
        setAnimations = { v -> vm.changeSetting { animations = v } },
        setUpdateCheck = { v -> vm.changeSetting { updateCheck = v; if (!v) { updateLatest = null; updateUrl = null } } },
        checkUpdateNow = {
            vm.checkForUpdate(force = true) { r ->
                toast(when (r) {
                    is panko.app.data.UpdateCheck.Result.Newer -> "Panko ${r.version} is out"
                    panko.app.data.UpdateCheck.Result.UpToDate -> "You have the newest Panko"
                    else -> "Couldn't reach GitHub. Try again later."
                })
            }
        },
        openUpdate = { panko.app.data.UpdateCheck.openPage(ctx, vm.settings.value.updateUrl) },
        openSmartAlarm = { showAlarm = true },
        openCaffeine = { showCaffeine = true },
        openAutomations = { showAutomations = true },
        setScreenTime = { v ->
            vm.changeSetting { screenTime = v }
            if (v && !panko.app.data.ScreenTimeRecorder.hasAccess(ctx)) {
                toast("Find Panko in the list and allow usage access")
                try { ctx.startActivity(panko.app.data.ScreenTimeRecorder.accessIntent()) } catch (_: Exception) {}
            } else if (v) vm.recordScreenTime()
        },
        setScreenNudge = { v -> vm.changeSetting { screenNudge = v } },
        setWindDownNudge = { v -> vm.changeSetting { windDownNudge = v } },
        setHealthConnect = { on ->
            if (!on) scope.launch { toast(vm.setHealthConnect(false)) }
            else when (panko.app.data.HealthConnectSync.availability(ctx)) {
                panko.app.data.HealthConnectSync.Availability.READY -> healthConnectLauncher.launch(panko.app.data.HealthConnectSync.PERMISSIONS)
                else -> {
                    toast("Install or update Health Connect, then switch this on again")
                    try {
                        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding")))
                    } catch (_: Exception) {}
                }
            }
        },
    )

    FestiveOverlay()
    PankoScaffold(tab, showNav = page == null, onTab = { tab = it }) {
        val moving = panko.app.ui.components.animationsOn()
        AnimatedContent(page, label = "page", transitionSpec = {
            if (!moving) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
            else (slideInHorizontally { it / 6 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 6 } + fadeOut())
        }) { p ->
            when (p) {
                Page.RING -> {
                    val backgroundAllowed = ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
                    RingScreen(settings, live, nowUtc, backgroundAllowed, ringActions.copy(back = { page = if (ringFromSettings) Page.SETTINGS else null }),
                        battery = screens.heart?.battery, ringUpdate = firmwareAvailable?.label)
                }
                Page.CALIBRATION -> {
                    DisposableEffect(Unit) {
                        vm.setCalibrating(true)
                        onDispose { vm.setCalibrating(false) }
                    }
                    CalibrationScreen(vm.samples, slowStream = settings.streamRate == 0, actions = settings.gestureActions, onCapture = { vm.setCalibrating(true) },
                        onDone = { poses ->
                            vm.saveCalibration(poses)
                            page = null; tab = Tab.GESTURES
                            toast(if (settings.gesturesOn) "Calibrated" else "Calibrated. Switch on gestures to use the ring as a remote.")
                        },
                        onCancel = { page = null })
                }
                Page.TRAINER -> {
                    // the ring streams while you practise, as in calibration
                    DisposableEffect(Unit) {
                        vm.setCalibrating(true)
                        onDispose { vm.setCalibrating(false) }
                    }
                    panko.app.ui.screens.TrainerScreen(vm.samples, remember { panko.core.PoseEngine.decode(prefs.calibration) },
                        panko.core.GestureTuner.Settings(settings.enterPct, settings.settleMs, settings.doubleKnockMs),
                        onAccept = { t ->
                            vm.updateGestureTuning { prefs.enterPct = t.enterPct; prefs.settleMs = t.settleMs; prefs.doubleKnockMs = t.doubleKnockMs }
                            page = null; tab = Tab.GESTURES; toast("Practice settings saved")
                        },
                        onClose = { page = null })
                }
                Page.SETTINGS -> SettingsScreen(settings, stored, ringActions.copy(back = { page = null }), settingsList, storage = storage,
                    version = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() })
                Page.FIRMWARE -> FirmwareScreen(firmware, FirmwareActions(
                    cancel = vm::cancelFirmwareUpdate,
                    retry = (lastFirmware ?: firmwareAvailable)?.let { img -> { lastFirmware = img; vm.updateFirmware(img, untestedOk()) } },
                    pickAnother = ::pickFirmware,
                    done = { vm.dismissFirmwareUpdate(); page = Page.RING },
                    back = { page = Page.RING },
                ))
                Page.DEVELOPER -> DeveloperPage(vm, back = { page = Page.SETTINGS }, onRisky = { dialog = Dialog.ConfirmRisky(it) })
                null -> panko.app.ui.components.DropTabs(tab, Tab.entries, ringStage, isRing = { it == Tab.TODAY }, partOf = { it.part },
                    dock = { (it.ordinal + 0.5f) / Tab.entries.size }) { t, shown ->
                    // a page kept behind another one follows none of these until it is back
                    val live = panko.app.ui.components.whileShown(shown) { live }
                    val screens = panko.app.ui.components.whileShown(shown) { screens }
                    when (t) {
                Tab.GESTURES -> GesturesScreen(settings, live, accessibilityOn, GestureActions(
                    back = { tab = Tab.TODAY },
                    setOn = vm::setGestures,
                    calibrate = { if (live.connected) page = Page.CALIBRATION else toast("Connect the ring first") },
                    practice = { if (live.connected) page = Page.TRAINER else toast("Connect the ring first") },
                    setAction = { cmd, id -> vm.changeSetting { setAction(cmd, id) } },
                    setStreamRate = vm::setStreamRate,
                    setEnterPct = { v -> vm.updateGestureTuning { prefs.enterPct = v } },
                    setSettleMs = { v -> vm.updateGestureTuning { prefs.settleMs = v } },
                    setIdleOffMin = { v -> vm.changeSetting { gestureIdleOffMin = v } },
                    openAccessibility = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    setBroadcast = { v -> vm.changeSetting { broadcastGestures = v } },
                    setKnock = { v -> vm.setKnocks { knockOn = v } },
                    setDoubleKnock = { v -> vm.setKnocks { doubleKnockOn = v } },
                    setPalmKnock = { v -> vm.setKnocks { palmKnockToggle = v } },
                    setKnockToConfirm = { v -> vm.changeSetting { knockToConfirm = v } },
                    setRollDial = { v -> vm.setKnocks { rollDial = v } },
                    setRemote = { on -> vm.setRemote(on) },
                    makeVisible = {
                        if (Build.VERSION.SDK_INT >= 31 && ctx.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED)
                            advertisePermission.launch(Manifest.permission.BLUETOOTH_ADVERTISE)
                        else visibleLauncher.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 180))
                    },
                    chooseRemoteHost = {
                        val list = vm.remoteCandidates()
                        if (list.isEmpty()) toast("Nothing paired yet: tap Make visible and pair from the TV or computer") else dialog = Dialog.RemoteHosts(list)
                    },
                    usePreset = { p -> vm.usePreset(p); toast("Gestures: ${p.label} preset") },
                    setAutoTv = vm::setAutoTv,
                    restoreGestures = { vm.restoreGestures(); toast("Your gestures are back") },
                    context = panko.app.ui.screens.ContextGestureActions(
                        setKnocks = { v -> vm.setContextGestures { contextKnocks = v } },
                        setRulesOn = { v -> vm.setContextGestures { presetRulesOn = v } },
                        addRule = { r -> vm.setContextGestures { presetRules = listOf(r) + presetRules.filter { it.kind != r.kind || it.match != r.match } } },
                        removeRule = { r -> vm.setContextGestures { presetRules = presetRules - r } },
                        loadApps = { vm.launchableApps() },
                        hosts = { vm.remoteCandidates() },
                    ),
                ), gesturesList, remote = remoteStatus, asTab = true)
                        Tab.TODAY -> TodayScreen(screens.today, live, nowUtc, zone, TodayActions(
                            openSleep = { vm.showToday(DayScreen.SLEEP); tab = Tab.SLEEP },
                            openHeart = { vm.showToday(DayScreen.HEART); tab = Tab.BODY },
                            openActivity = { vm.showToday(DayScreen.ACTIVITY); tab = Tab.ACTIVITY },
                            openRing = { ringFromSettings = false; page = Page.RING },
                            openSettings = { page = Page.SETTINGS },
                            findRing = { scanning = true; scanner.start() },
                            setRestMode = { v -> vm.changeSetting { restMode = v } },
                            whyReady = { why = false to today }, resetTuning = vm::resetTuning, openTags = { showTags = true },
                            explainHistory = { dialog = Dialog.HistoryHelp },
                            sync = { if (live.connected) vm.sync() else toast("The ring isn't connected") },
                            addTag = vm::addTag, removeTag = vm::removeTag, customTag = { dialog = Dialog.CustomTag },
                            trySimulated = { dialog = Dialog.ConfirmDemo(true) },
                            setUpProfile = { dialog = Dialog.Profile },
                            setName = { dialog = Dialog.Edit(Field.NAME) },
                        ), hasRing = settings.hasRing, profileComplete = settings.user.profileComplete, userName = settings.user.name, stage = ringStage)
                        Tab.SLEEP -> SleepScreen(screens.sleep, today, zone,
                            onPrevious = { screens.sleep?.let { vm.stepDay(DayScreen.SLEEP, it.date, -1) } },
                            onNext = { screens.sleep?.let { vm.stepDay(DayScreen.SLEEP, it.date, 1) } },
                            alarmLine = panko.app.ui.screens.smartAlarmLine(settings), onSmartAlarm = { showAlarm = true },
                            fixNight = panko.app.ui.screens.NightFixActions(add = vm::addNightEdit, undo = vm::undoNightEdit, reset = vm::resetNight),
                            setBankUntil = { v -> vm.changeSetting { bankUntilDay = v } },
                            onTrends = { showTrends = true },
                            onWhy = { d -> why = true to d },
                        )
                        Tab.ACTIVITY -> ActivityScreen(screens.activity, today, zone, settings.user.nudgesOn,
                            settings.user.nightEndMin to settings.user.nightStartMin, ActivityActions(
                                previous = { screens.activity?.let { vm.stepDay(DayScreen.ACTIVITY, it.date, -1) } },
                                next = { screens.activity?.let { vm.stepDay(DayScreen.ACTIVITY, it.date, 1) } },
                                setNudges = { v -> vm.changeSetting { nudgesSet = v } },
                                trends = { showTrends = true },
                            ), workout = panko.app.ui.screens.WorkoutUi(live.workout, live.connected && !live.onCharger, workouts,
                                panko.core.Workout.maxHeartRate(settings.user.age ?: 30), { k -> vm.startWorkout(k) }, { vm.stopWorkout() },
                                referenceBpm = referenceHeart.bpm?.takeIf { System.currentTimeMillis() - referenceHeart.atMs < 10_000 },
                                continuous = continuous, setContinuous = { vm.prefs.continuousHeart = it; continuous = it }))
                        Tab.BODY -> HeartScreen(screens.heart, live, today, zone, settings.user.batteryGuard, HeartActions(
                            previous = { screens.heart?.let { vm.stepDay(DayScreen.HEART, it.date, -1) } },
                            next = { screens.heart?.let { vm.stepDay(DayScreen.HEART, it.date, 1) } },
                            measureHeartRate = { vm.measureHeartRate() }, measureSpo2 = { vm.measureSpo2() },
                            setProfile = vm::setHeartRateProfile, setBatteryGuard = { v -> vm.changeSetting { batteryGuard = v } },
                            measureTemperature = { vm.measureTemperature() }, addReading = { k -> addReading = k }, removeReading = { r -> vm.removeReading(r) },
                            pulseLine = { pulse.value },
                            trends = { showTrends = true },
                            setFeel = vm::setFeel, resetTuning = vm::resetTuning,
                            markNotWorn = vm::markNotWorn, removeNotWorn = vm::removeNotWorn,
                        ), nowUtc)
                    }
                }
            }
        }
    }

    // ---- sheets and dialogs ----------------------------------------------------------------

    firmwareOffer?.let { o ->
        if (page != Page.FIRMWARE && dialog == null && !scanning && !finding && !showTags && addReading == null)
            panko.app.ui.screens.FirmwareOfferSheet(o.image.label, o.from, o.image.bytes.size / 1024, o.notes,
                onInstall = { lastFirmware = o.image; vm.installOfferedFirmware(o.image); page = Page.FIRMWARE },
                onLater = { vm.installFirmwareLater(o.image) }, colour = settings.ringColour)
    }
    why?.let { (sleep, date) ->
        panko.app.ui.screens.ScoreWhySheet(if (sleep) "Sleep" else "Ready", load = { vm.why(date, sleep) }, onDismiss = { why = null })
    }
    // a reading from another device, with its context
    addReading?.let { k ->
        panko.app.ui.screens.ReadingSheet(k, zone, nowUtc, onSave = { r -> addReading = null; vm.saveReading(r) { toast(it) } },
            onDismiss = { addReading = null })
    }
    if (showTrends) panko.app.ui.screens.TrendsSheet(load = { vm.trends() }, onDismiss = { showTrends = false })
    if (showAlarm) {
        // checked each time the sheet opens: you may have just allowed them in Android's settings
        val canExact = panko.app.alarm.WakeAlarm.canExact(ctx)
        val canFull = panko.app.alarm.WakeAlarm.canFullScreen(ctx)
        panko.app.ui.screens.SmartAlarmSheet(settings, canExact, canFull, panko.app.ui.screens.SmartAlarmActions(
            setOn = { v -> vm.setSmartAlarm { smartAlarmOn = v } },
            setTime = { v -> vm.setSmartAlarm { smartAlarmMin = v } },
            setWindow = { v -> vm.setSmartAlarm { smartAlarmWindow = v } },
            setDays = { v -> vm.setSmartAlarm { smartAlarmDays = v } },
            allowExact = {
                if (Build.VERSION.SDK_INT >= 31) try {
                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}")))
                } catch (_: Exception) {}
            },
            allowFullScreen = {
                if (Build.VERSION.SDK_INT >= 34) try {
                    ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${ctx.packageName}")))
                } catch (_: Exception) {}
            },
        ), onDismiss = { showAlarm = false })
    }
    if (showAutomations) panko.app.ui.screens.AutomationsSheet(settings, panko.app.ring.SleepAutomations.hasDndAccess(ctx),
        panko.app.ui.screens.AutomationsActions(
            setPauseMedia = { v -> vm.changeSetting { autoPauseMedia = v } },
            setRemotePause = { v -> vm.changeSetting { autoRemotePause = v } },
            setDnd = { v ->
                vm.changeSetting { autoDnd = v }
                if (v && !panko.app.ring.SleepAutomations.hasDndAccess(ctx)) {
                    toast("Find Panko in the list and allow Do Not Disturb access")
                    try { ctx.startActivity(panko.app.ring.SleepAutomations.dndAccessIntent()) } catch (_: Exception) {}
                }
            },
            setBroadcast = { v -> vm.changeSetting { autoBroadcast = v } },
        ), onDismiss = { showAutomations = false })
    if (showCaffeine) panko.app.ui.screens.CaffeineSheet(settings.user,
        setHalfLife = { v -> vm.changeSetting { caffeineHalfLifeH = v } },
        setMg = { d, mg -> vm.changeSetting { setCaffeineMg(d, mg) } }, onDismiss = { showCaffeine = false })
    if (showTags) screens.today?.let { t ->
        panko.app.ui.screens.TagSheet(t.tagsToday, t.tagSuggestions, onAdd = vm::addTag, onRemove = vm::removeTag,
            onCustom = { showTags = false; dialog = Dialog.CustomTag }, onDismiss = { showTags = false },
            caffeineMg = settings.user::caffeineMg, onCaffeine = vm::addCaffeine,
            onReading = { showTags = false; addReading = panko.core.ManualReading.Kind.TEMPERATURE })
    }
    if (scanning) ScanSheet(scanState,
        onChoose = { f -> scanner.stop(); scanning = false; vm.connectTo(f.address, f.name); toast("Connecting to ${panko.core.RingNames.of(settings.ringNames, f.address) ?: f.model?.label ?: f.name}…") },
        onEnterAddress = { dialog = Dialog.EnterAddress }, onRetry = { scanner.start() },
        onDismiss = { scanner.stop(); scanning = false }, names = settings.ringNames)

    if (finding) FindRingSheet(findState,
        lastSeen = live.lastSyncUtc.takeIf { it > 0 }?.let { Format.ago(it, nowUtc) },
        sound = findBeep, onSound = { findBeep = it }, onDismiss = ::stopFinding)

    val close = { dialog = null }
    when (val d = dialog) {
        null -> {}
        is Dialog.Edit -> EditDialog(d.field, vm, close)
        Dialog.Profile -> {
            val u = settings.user
            ProfileDialog(u.age, u.male, u.heightCm, u.weightKg, onSave = { a, m, h, w ->
                vm.updateRingSetting { prefs.age = a; prefs.male = m; prefs.heightCm = h; prefs.weightKg = w }; close()
            }, onDismiss = close)
        }
        Dialog.CustomTag -> TextDialog("Add a note about today", "e.g. Sauna, Late dinner", onSave = { vm.addTag(it); close() }, onDismiss = close)
        Dialog.EnterAddress -> TextDialog("Ring address", "02:00:00:AB:CD:EF", onSave = { raw ->
            val err = vm.connectToTyped(raw)
            if (err != null) toast(err) else { close(); scanner.stop(); scanning = false }
        }, onDismiss = close)
        // saving it empty takes the name away again
        Dialog.NameRing -> settings.ringAddress?.let { address ->
            TextDialog("Name this ring", "e.g. Everyday, Spare", initial = settings.ringNickname ?: "", confirm = "Save",
                maxLength = panko.core.RingNames.MAX, onSave = { name ->
                    vm.changeSetting { nameRing(address, name) }; close()
                    toast(panko.core.RingNames.clean(name)?.let { "This ring is now \"$it\"" } ?: "Name removed")
                }, onDismiss = close)
        } ?: close()
        Dialog.ColourRing -> settings.ringAddress?.let { address ->
            val all = panko.core.RingCatalog.Colour.entries
            ChoiceDialog("Ring colour", all.map { it.label.replaceFirstChar { ch -> ch.uppercase() } }, all.indexOf(settings.ringColour),
                { i -> vm.changeSetting { colourRing(address, all[i]) }; close() }, close)
        } ?: close()
        is Dialog.RemoteHosts -> ChoiceDialog("Connect the remote to", d.devices.map { it.second }, -1,
            { i -> close(); if (!vm.connectRemote(d.devices[i].first)) toast("Couldn't start the connection") }, close)
        Dialog.ConfirmClearLogs -> ClearLogsDialog(storage?.oldestPacketMs, onClear = { day -> close(); vm.clearLogs(day); toast("Logs cleared through ${Format.longDate(day)}") }, onDismiss = close)
        Dialog.ConfirmDelete -> ConfirmDialog("Delete everything?", "Steps, sleep, heart rate, tags, packets and logs stored by Panko will be erased. " +
            "The ring keeps about a week of history, which comes back on the next sync.", "Delete", destructive = true,
            onConfirm = { close(); vm.wipeAll() }, onDismiss = close)
        is Dialog.ConfirmRestore -> ConfirmDialog("Replace all data?", "Everything Panko has stored on this phone will be replaced by the backup, then Panko restarts.",
            "Restore", destructive = true, onConfirm = { close(); scope.launch { vm.restore(d.uri)?.let(::toast) } }, onDismiss = close)
        is Dialog.ConfirmDemo -> ConfirmDialog(if (d.on) "Try the simulated ring?" else "Back to your ring?",
            if (d.on) "Panko restarts with a made-up person's data, stored separately. Your own data is untouched and comes back when you switch off."
            else "Panko restarts with your own ring and data.",
            if (d.on) "Restart" else "Switch back", onConfirm = { close(); vm.setDemoRing(d.on) }, onDismiss = close)
        is Dialog.ConfirmRisky -> ConfirmDialog("Risky command",
            "0x%02x can reset or re-mode the ring (0e = device mode or factory reset; 4b/53/54 = binding and Wi-Fi). ".format(d.packet[0]) +
                "Send it anyway? Risky commands stay unlocked until Panko restarts.", "Send", destructive = true,
            onConfirm = { vm.sendConfirmed(d.packet); close() }, onDismiss = close)
        is Dialog.ConfirmFirmware -> {
            val img = d.image
            val now = live.firmwareNumber
            val notes = buildList {
                if (now == img.number) add("The ring already runs this version.")
                else if (now != null && now > img.number && img.isPanko) add("This is older than what the ring runs now.")
                if (!img.isPanko) add("This is stock-based firmware, not Panko's own: rest windows, blood oxygen and wear detection stop working.")
                if (!live.connected) add("The ring isn't connected right now: connect it first.")
                (panko.core.RingModel.check(live.firmware) as? panko.core.RingModel.Check.Untested)?.let {
                    add("Your ring is model ${panko.core.RingModel.label(it.code)}, which Panko's firmware hasn't been tested on. " +
                        "Panko writes that model into the file so your ring accepts it.")
                }
            }
            ConfirmDialog("Put ${img.label} on the ring?",
                "Panko sends ${img.bytes.size / 1024} KB to the ring, which takes about a minute, then the ring installs it and restarts. " +
                    "Keep the phone next to the ring until Panko says it's done.\n\nIf anything goes wrong before the ring installs it, the ring keeps " +
                    "the firmware it has now." + notes.joinToString("") { "\n\n$it" },
                "Update ring", onConfirm = {
                    close(); lastFirmware = img; vm.updateFirmware(img, untestedOk()); page = Page.FIRMWARE
                }, onDismiss = close)
        }
        is Dialog.FirmwareRefused -> InfoDialog("Can't use this file", d.why, close)
        is Dialog.UntestedRing -> {
            val model = panko.core.RingModel.label(d.code)
            ConfirmDialog("Panko's firmware hasn't been tested on this ring",
                "Your ring reports model $model. Panko's firmware has only been tested on model " +
                    panko.core.RingModel.TESTED.sorted().joinToString(" and ") { panko.core.RingModel.label(it) } +
                    ". The model number follows the factory batch, and every Kmart Anko ring tried so far has the same parts " +
                    "inside, but Panko can't check yours until its firmware is running.\n\n" +
                    "Your ring's own firmware normally refuses files made for another model. To get past that, Panko " +
                    "writes your ring's model into the file, so that safety check no longer protects you.\n\n" +
                    "If the parts match, the ring works as it does for everyone else. If they don't:\n" +
                    "• the ring may start with heart rate, steps or other readings not working;\n" +
                    "• it may fail to start; Panko's firmware then gives up after a few tries and goes back to the " +
                    "ring's factory firmware, which can take about 20 minutes;\n" +
                    "• it may stop working for good. There is no way to fix that without opening the ring.\n\n" +
                    "Only go ahead with a ring you're happy to lose. If it doesn't work, or if it does, email " +
                    "hello@usucap.io with your ring's model ($model) and what happened, and we'll look at supporting it.",
                "Try it on this ring", destructive = true, onConfirm = {
                    close(); untestedAccepted = d.code
                    scope.launch { vm.newestFirmware()?.let { dialog = Dialog.ConfirmFirmware(it) } ?: pickFirmware() }
                }, onDismiss = close)
        }
        Dialog.HistoryHelp -> InfoDialog("Sleep tracking paused",
            "Panko works out sleep from the ring's minute-by-minute steps, and the last sync got none. Patched firmware V116 and V117 " +
                "broke that history; V118 and later (including V120) fixed it. Steps today, heart rate and spot checks are unaffected.\n\n" +
                "If the Ring tab shows V120, wear the ring for a while and sync: this message goes away by itself once the ring sends " +
                "step history. A day with no steps at all can also come back empty.", close)
    }
}

/**
 * The frame every tab shares: the page runs edge to edge and the navigation floats over its bottom as a pill
 * (hidden on full-screen pages). Pages leave room for it themselves ([panko.app.ui.components.bottomNavClearance]),
 * so cards scroll under it instead of being cut off by a bar.
 */
@Composable
fun PankoScaffold(tab: Tab, showNav: Boolean, onTab: (Tab) -> Unit, content: @Composable () -> Unit) {
    val c = Panko.colors
    Scaffold(containerColor = c.background) { padding ->
        val dir = androidx.compose.ui.platform.LocalLayoutDirection.current
        Box(Modifier.fillMaxSize().background(c.background).padding(start = padding.calculateStartPadding(dir), end = padding.calculateEndPadding(dir),
            top = padding.calculateTopPadding(), bottom = if (showNav) 0.dp else padding.calculateBottomPadding())) {
            content()
            if (showNav) panko.app.ui.components.BottomNav(
                Tab.values().map { panko.app.ui.components.NavItem(it.label, it.icon, it.iconSelected, when (it.part) {
                    LoopPart.SLEEP -> c.sleep; LoopPart.HEART -> c.heart; LoopPart.STEPS -> c.accent; null -> c.text }) },
                tab.ordinal, { onTab(Tab.values()[it]) }, Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
        }
    }
}

@Composable
private fun DeveloperPage(vm: MainViewModel, back: () -> Unit, onRisky: (ByteArray) -> Unit) {
    val packets = remember { mutableStateListOf<Db.Packet>() }
    var log by remember { mutableStateOf(emptyList<Pair<Long, String>>()) }
    LaunchedEffect(Unit) {
        val (raw, events) = vm.developerLog()
        packets.addAll(raw); log = events
        vm.packets.collect { p -> packets.add(0, p); if (packets.size > 120) packets.removeAt(packets.lastIndex) }
    }
    LaunchedEffect(Unit) {
        while (true) { kotlinx.coroutines.delay(3000); log = vm.developerLog().second }
    }
    val liveNow = vm.live.collectAsState().value
    val spot = liveNow.spot
    val reference by vm.referenceHeart.collectAsStateWithLifecycle()
    val day = liveNow.workout?.takeIf { it.running && it.kind == panko.core.Workout.Kind.DAY }?.let { w ->
        w.message.ifEmpty { (if (w.held) "Last sure value " else "Heart rate ") + (w.bpm ?: "–") + (if (w.moving) " · hand moving" else " · hand still") +
            (if (w.sun) " · new method: light on the sensor" else w.newBpm?.let { " · new method $it" + if (w.newSure) "" else " (not sure)" } ?: "") }
    }
    var movingReadings by remember { mutableStateOf(vm.prefs.movingReadings) }
    DeveloperScreen(packets, log, movingReadings = movingReadings, recording = spot?.takeIf { it.running && it.message.startsWith("Recording pulse") }?.message, reference = reference, day = day,
        dayNote = liveNow.workout?.takeIf { !it.running && it.kind == panko.core.Workout.Kind.DAY }?.message?.takeIf { it.isNotEmpty() },
        actions = DeveloperActions(back = back, setMovingReadings = { vm.prefs.movingReadings = it; movingReadings = it }, markActivity = { vm.markActivity(it) }, recordPulse = { vm.recordPulse() }, markPulse = { vm.markPulse() },
            // The testing tools (ring position test, a reference watch or strap, all-day recording) stay off this page in
            // release builds: leave watchPosition, toggleReference and recordDay unset and their cards don't show.
        send = { text ->
            when (val r = vm.sendRaw(text)) {
                MainViewModel.RawResult.Sent -> null
                is MainViewModel.RawResult.Error -> r.message
                is MainViewModel.RawResult.NeedsConfirmation -> { onRisky(r.packet); null }
            }
        },
        deviceInfo = { vm.requestDeviceInfo() }, features = { vm.requestFeatures() }))
}

@Composable
private fun EditDialog(f: Field, vm: MainViewModel, close: () -> Unit) {
    val p = vm.prefs
    fun ring(change: () -> Unit) { vm.updateRingSetting(change); close() }
    when (f) {
        Field.THEME -> ChoiceDialog("Theme", listOf("Same as phone", "Light", "Dark"), listOf("SYSTEM", "LIGHT", "DARK").indexOf(p.theme).coerceAtLeast(0),
            { i -> p.theme = listOf("SYSTEM", "LIGHT", "DARK")[i]; close() }, close)
        Field.NAME -> TextDialog("Your name", "e.g. Sam", initial = p.userName ?: "", confirm = "Save",
            onSave = { v -> p.userName = v; close() }, onDismiss = close)
        Field.AGE -> DialPicker("Age", null, (5..110).map { "$it" }, p.ageOrDefault - 5, "years", { i -> ring { p.age = 5 + i } }, close)
        Field.HEIGHT -> DialPicker("Height", null, (100..230).map { "$it" }, p.heightOrDefault - 100, "cm", { i -> ring { p.heightCm = 100 + i } }, close)
        Field.WEIGHT -> DialPicker("Weight", null, (30..250).map { "$it" }, p.weightOrDefault - 30, "kg", { i -> ring { p.weightKg = 30 + i } }, close)
        Field.STEP_GOAL -> DialPicker("Daily steps", "Your step goal", (1..100).map { Format.steps(it * 500) }, (p.stepGoal / 500 - 1).coerceIn(0, 99), "steps",
            { i -> ring { p.stepGoal = (i + 1) * 500 } }, close)
        Field.SLEEP_NEED -> DialPicker("Sleep you need", "For sleep debt and your bedtime window", (12..20).map { Format.duration(it * 30) },
            ((p.sleepNeedMin - 360) / 30).coerceIn(0, 8), "", { i -> p.sleepNeedMin = 360 + i * 30; close() }, close)
        Field.SEX -> ChoiceDialog("Sex", listOf("Male", "Female"), if (p.male) 0 else 1, { i -> ring { p.male = i == 0 } }, close)
        Field.NIGHT_START -> TimeDialPicker("Night starts", "Night readings and overnight motion", p.nightStartMin, { m -> ring { p.nightStartMin = m } }, close)
        Field.NIGHT_END -> TimeDialPicker("Night ends", null, p.nightEndMin, { m -> ring { p.nightEndMin = m } }, close)
    }
}

/**
 * Picks the last day of logs to delete: everything up to and including it goes, newer logs stay. Today clears them
 * all. Health data is never touched.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ClearLogsDialog(oldestMs: Long?, onClear: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val first = oldestMs?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: today
    fun utcMs(d: LocalDate) = d.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
    val state = androidx.compose.material3.rememberDatePickerState(
        initialSelectedDateMillis = utcMs(today.minusDays(7).coerceAtLeast(first)),
        selectableDates = object : androidx.compose.material3.SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis in utcMs(first)..utcMs(today)
            override fun isSelectableYear(year: Int) = year in first.year..today.year
        },
    )
    val c = Panko.colors
    androidx.compose.material3.DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                state.selectedDateMillis?.let { onClear(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate()) }
            }, enabled = state.selectedDateMillis != null) { androidx.compose.material3.Text("Clear", color = c.bad) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { androidx.compose.material3.Text("Cancel", color = c.text) } },
        colors = androidx.compose.material3.DatePickerDefaults.colors(containerColor = c.surface),
    ) {
        androidx.compose.material3.DatePicker(state,
            title = { androidx.compose.material3.Text("Clear logs up to and including", style = Panko.type.title, color = c.text,
                modifier = Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) },
            colors = androidx.compose.material3.DatePickerDefaults.colors(containerColor = c.surface, selectedDayContainerColor = c.primary,
                selectedDayContentColor = c.onPrimary, todayDateBorderColor = c.primary, todayContentColor = c.text))
    }
}

private fun LocalDate.coerceAtLeast(min: LocalDate) = if (isBefore(min)) min else this
