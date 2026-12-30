package panko.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import panko.app.MainViewModel
import panko.app.data.HealthConnectSync
import panko.app.ring.RingScanner
import panko.app.ui.screens.Grant
import panko.app.ui.screens.IntroAnimation
import panko.app.ui.screens.RingLink
import panko.app.ui.screens.SetupActions
import panko.app.ui.screens.SetupState
import panko.app.ui.screens.SetupStep
import panko.app.ui.screens.SetupWizard

/**
 * A new install's first minutes: the intro (once), then the setup wizard. [onFinished] runs when setup is done or
 * skipped; Panko's tabs take over from there. Settings › Show the welcome again brings both back.
 */
@Composable
fun FirstRun(vm: MainViewModel, onFinished: () -> Unit) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val sfx = rememberSfx()
    // the intro is nothing but an animation: with animations off, setup starts straight away
    val moving = panko.app.ui.components.animationsOn()
    var showIntro by rememberSaveable { mutableStateOf(!settings.introSeen && moving) }
    Crossfade(showIntro, animationSpec = panko.app.ui.components.motion(tween(600)), label = "first-run") { intro ->
        if (intro) IntroAnimation(sfx, onDone = { vm.prefs.introSeen = true; showIntro = false })
        else Setup(vm, sfx, onFinished)
    }
}

@Composable
private fun Setup(vm: MainViewModel, sfx: Sfx, onFinished: () -> Unit) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val scope = rememberCoroutineScope()
    val prefs = vm.prefs
    val settings by vm.settings.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()

    var step by rememberSaveable { mutableStateOf(SetupStep.WELCOME) }
    var chosen by remember { mutableStateOf<RingScanner.Found?>(null) }
    var simulated by rememberSaveable { mutableStateOf(false) }
    // permissions and the battery setting can change in Android's own screens: read them again on every resume
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { resumes++; onPauseOrDispose {} }
    var asked by rememberSaveable { mutableStateOf(false) }

    val btPermissions = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    val notePermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null
    fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    // a permission is blocked once it was asked for, refused, and Android no longer shows its reason (it won't ask again)
    fun grant(ps: List<String>): Grant = when {
        ps.all(::granted) -> Grant.ALLOWED
        asked && activity != null && ps.none { activity.shouldShowRequestPermissionRationale(it) } -> Grant.BLOCKED
        else -> Grant.ASK
    }
    val bluetooth = remember(resumes, asked) { grant(btPermissions) }
    val notifications = remember(resumes, asked) { notePermission?.let { grant(listOf(it)) } }
    val backgroundAllowed = remember(resumes) {
        ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true
    }
    val hcAvailable = remember(resumes) { runCatching { HealthConnectSync.availability(ctx) == HealthConnectSync.Availability.READY }.getOrDefault(false) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { _ ->
        asked = true; resumes++
    }
    val healthConnectLauncher = rememberLauncherForActivityResult(HealthConnectSync.permissionContract()) { _ ->
        scope.launch { Toast.makeText(ctx, vm.setHealthConnect(true), Toast.LENGTH_LONG).show() }
    }

    // the scan runs while the ring page is open and no ring has been picked
    val scanner = remember { RingScanner(ctx) }
    val scan by scanner.state.collectAsState()
    val scanNow = step == SetupStep.RING && bluetooth == Grant.ALLOWED && chosen == null && !simulated
    DisposableEffect(scanNow) { if (scanNow) scanner.start(); onDispose { scanner.stop() } }

    val link = when {
        chosen == null -> RingLink.NONE
        live.connected -> RingLink.CONNECTED
        else -> RingLink.CONNECTING
    }
    LaunchedEffect(link) { if (link == RingLink.CONNECTED) sfx.play(Sfx.Sound.FOUND) }
    LaunchedEffect(step) { if (step == SetupStep.DONE) sfx.play(Sfx.Sound.DONE) }

    fun finish() {
        scanner.stop()
        prefs.setupDone = true
        prefs.introSeen = true
        if (simulated && !prefs.demoRing) vm.setDemoRing(true) else onFinished()
    }

    val state = SetupState(
        step = step, bluetooth = bluetooth, bluetoothIsLocation = Build.VERSION.SDK_INT < 31, notifications = notifications,
        scan = scan, chosen = chosen, link = link, battery = live.battery, simulated = simulated, user = settings.user,
        healthConnect = settings.healthConnect, healthConnectAvailable = hcAvailable, backgroundAllowed = backgroundAllowed,
    )
    val actions = SetupActions(
        next = {
            sfx.play(Sfx.Sound.TAP)
            step = SetupStep.values()[(step.ordinal + 1).coerceAtMost(SetupStep.DONE.ordinal)]
        },
        back = { step = SetupStep.values()[(step.ordinal - 1).coerceAtLeast(0)] },
        skip = ::finish,
        allowPermissions = {
            if (bluetooth == Grant.BLOCKED) {
                try { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))) } catch (_: Exception) {}
            } else permissionLauncher.launch((btPermissions + listOfNotNull(notePermission)).filterNot(::granted).toTypedArray())
        },
        scan = { scanner.start() },
        choose = { f ->
            scanner.stop(); chosen = f
            vm.connectTo(f.address, f.name)
        },
        setSimulated = { on -> simulated = on; if (on) scanner.stop() },
        saveProfile = { name, age, male, h, w ->
            vm.updateRingSetting {
                prefs.userName = name
                if (age != null) prefs.age = age
                prefs.male = male
                if (h != null) prefs.heightCm = h
                if (w != null) prefs.weightKg = w
            }
        },
        setHealthConnect = { on ->
            if (!on) scope.launch { vm.setHealthConnect(false) }
            else if (hcAvailable) healthConnectLauncher.launch(HealthConnectSync.PERMISSIONS)
            else try {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata&url=healthconnect%3A%2F%2Fonboarding")))
            } catch (_: Exception) {}
        },
        allowBackground = {
            @Suppress("BatteryLife")
            try { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) } catch (_: Exception) {}
        },
        finish = ::finish,
    )
    SetupWizard(state, actions)
}
