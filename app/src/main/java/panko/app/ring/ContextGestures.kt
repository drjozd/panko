package panko.app.ring

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.telecom.TelecomManager
import panko.app.PankoApp
import panko.core.PresetRules

/** The app in front, as Panko's accessibility service last saw it (null until it's on and has seen a window). */
object ForegroundApp {
    @Volatile var pkg: String? = null; private set
    @Volatile var listener: ((String?) -> Unit)? = null

    /** From [PankoAccessibility]: a window came to the front. Shades, keyboards and system dialogs don't count. */
    fun seen(p: String) {
        if (PresetRules.transient(p) || p == pkg) return
        pkg = p
        listener?.invoke(p)
    }

    /** The screen went off, or the accessibility service stopped: nothing is known to be in front any more. */
    fun clear() {
        if (pkg == null) return
        pkg = null
        listener?.invoke(null)
    }
}

/**
 * Gestures that follow what the phone is doing:
 *  - a ringing call takes knocks (priority 90): a knock silences the ringer (Android doesn't let an app that isn't the
 *    phone app decline a call);
 *  - a camera app in front takes knocks (priority 50): a knock presses the shutter;
 *  - automatic presets: rules "this app in front, or this Bluetooth remote host connected → this preset", which
 *    generalise the old "switch to TV remote when the TV connects".
 * Everything runs on the main thread. Calls and camera are behind "Knocks for calls and camera" (off by default);
 * rules behind "Automatic presets" (off by default); the TV rule behind its own switch (on by default, as before).
 */
class ContextGestures(private val app: PankoApp) {
    companion object {
        const val CALL = "call"
        const val CAMERA = "camera"
        const val CALL_PRIORITY = 90
        const val CAMERA_PRIORITY = 50
        private val KNOWN_CAMERAS = setOf(
            "com.google.android.GoogleCamera", "com.android.camera", "com.android.camera2", "com.sec.android.app.camera",
            "com.oneplus.camera", "com.oplus.camera", "com.motorola.camera3", "com.motorola.camera2", "org.codeaurora.snapcam",
            "com.huawei.camera", "com.xiaomi.camera", "com.android.camera.gallery3d", "net.sourceforge.opencamera",
        )
    }

    private val prefs get() = app.prefs
    private val main = Handler(Looper.getMainLooper())
    private val switcher = PresetRules.Switcher()
    @Volatile private var hostConnected = false
    private val audio by lazy { app.getSystemService(AudioManager::class.java) }
    private val power by lazy { app.getSystemService(PowerManager::class.java) }
    private fun interactive() = try { power.isInteractive } catch (_: Exception) { true }

    /**
     * Screen off: the app that was in front no longer counts (a camera left open under the lock screen would otherwise
     * keep the camera knock, and the ring's accelerometer, on all night; the lock screen itself is a passing window).
     * Screen on: below Android 12 the call watch polls the audio mode only while the screen is on.
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_OFF -> main.post {
                    GestureOverride.pop(CAMERA)
                    ForegroundApp.clear()
                    if (Build.VERSION.SDK_INT < 31) main.removeCallbacks(pollMode)
                }
                Intent.ACTION_SCREEN_ON -> main.post {
                    if (Build.VERSION.SDK_INT < 31 && watchingCalls) { main.removeCallbacks(pollMode); main.post(pollMode) }
                }
            }
        }
    }

    fun start() {
        ForegroundApp.listener = { p -> main.post { onForeground(p) } }
        val f = IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }
        try {
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(screenReceiver, f)
        } catch (_: Exception) {}
        main.post {
            // a preset put in place before a restart is still put back when no rule matches any more
            prefs.autoPresetApplied?.split("|")?.let { f2 ->
                val kind = PresetRules.Kind.values().firstOrNull { it.name == f2.getOrNull(1) }
                if (presetOf(f2[0]) != null && GesturePresets.current(prefs)?.name == f2[0]) switcher.resume(f2[0], kind)
                else prefs.autoPresetApplied = null
            }
            watchCalls()
            evaluate()
        }
    }

    /** The Bluetooth remote connected to a host, or the host went away. */
    fun onHost(connected: Boolean) = main.post { hostConnected = connected; evaluate() }

    /** A switch changed in Gestures: re-check everything now. */
    fun settingsChanged() = main.post { watchCalls(); onForeground(ForegroundApp.pkg) }

    /** You picked a preset by hand: it stays, and nothing is put back for it later. */
    fun manual() = main.post { switcher.forget(); prefs.autoPresetApplied = null; main.removeCallbacks(again) }

    // ---- automatic presets ----------------------------------------------------------------------------

    private fun rules(): List<PresetRules.Rule> =
        (if (prefs.presetRulesOn) prefs.presetRules else emptyList()) +
            (if (prefs.autoTvPreset) listOf(PresetRules.Rule(PresetRules.Kind.HOST, PresetRules.ANY_HOST, GesturePresets.Preset.TV.name)) else emptyList())

    private fun presetOf(name: String) = GesturePresets.Preset.values().firstOrNull { it.name == name }

    private val again = Runnable { evaluate() }

    private fun evaluate() {
        main.removeCallbacks(again)
        // TV remote presses the Bluetooth remote's keys: only while that's on
        val usable = rules().filter { r -> presetOf(r.preset) != null && (r.preset != GesturePresets.Preset.TV.name || prefs.remoteOn) }
        val host = if (hostConnected) app.remote.status.value.host else null
        val address = if (hostConnected) prefs.remoteHost else null
        val want = PresetRules.pick(usable, ForegroundApp.pkg, host, address)
        when (val step = switcher.update(want, SystemClock.elapsedRealtime())) {
            is PresetRules.Switcher.Step.Apply -> {
                val p = presetOf(step.preset) ?: return
                prefs.autoPresetApplied = "${p.name}|${want?.kind?.name ?: PresetRules.Kind.APP.name}"
                if (GesturePresets.apply(app.prefs, p)) {
                    app.db.log("Gestures switched to the ${p.label} preset (${if (want?.kind == PresetRules.Kind.APP) "app in front" else "Bluetooth remote connected"})")
                    RingService.instance?.refreshSensors()
                }
            }
            PresetRules.Switcher.Step.Restore -> {
                prefs.autoPresetApplied = null
                if (GesturePresets.restore(app.prefs)) { app.db.log("Gestures put back as they were"); RingService.instance?.refreshSensors() }
            }
            is PresetRules.Switcher.Step.Wait -> main.postDelayed(again, step.ms)
            PresetRules.Switcher.Step.None -> {}
        }
    }

    // ---- camera ----------------------------------------------------------------------------------------

    private fun onForeground(pkg: String?) {
        evaluate()
        val camera = prefs.contextKnocks && pkg != null && pkg in cameras && interactive()
        if (camera) GestureOverride.push(CAMERA, CAMERA_PRIORITY, cameraHandler) else GestureOverride.pop(CAMERA)
    }

    /** The phone's camera apps: whatever answers the camera intents, plus the usual makers' own. */
    private val cameras: Set<String> by lazy {
        val pm = app.packageManager
        val found = listOf(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), Intent(MediaStore.ACTION_IMAGE_CAPTURE)).flatMap { i ->
            try { pm.queryIntentActivities(i, 0).map { it.activityInfo.packageName } } catch (_: Exception) { emptyList() }
        }
        KNOWN_CAMERAS + found
    }

    /** A knock presses the shutter; palm up + knock is left to the usual palm switch. */
    private val cameraHandler = GestureOverride.Handler { kind ->
        if (kind == GestureOverride.Kind.PALM_KNOCK) return@Handler false
        // the phone locked with the camera open: the knock isn't the camera's any more
        if (!interactive()) { main.post { GestureOverride.pop(CAMERA) }; return@Handler false }
        main.post { shutter() }
        true
    }

    /**
     * Android doesn't let an app press another app's volume key, so: Panko's accessibility service taps where camera
     * apps keep the shutter; without it, with the Bluetooth remote connected, a volume-up key goes to its host
     * (a tablet or glasses running the camera takes that as the shutter).
     */
    private fun shutter() {
        val done = PankoAccessibility.instance?.pressShutter() == true ||
            (app.remote.status.value.state == RemoteStatus.State.CONNECTED && app.remote.send("hid_vol_up"))
        app.db.log(if (done) "Knock: camera shutter" else "Knock: couldn't press the camera shutter (switch on Control other apps)")
    }

    // ---- calls -----------------------------------------------------------------------------------------

    private var watchingCalls = false
    private var modeListener: Any? = null
    private var mutedRinger = false
    private val pollMode = object : Runnable {
        override fun run() { onMode(audio.mode); if (watchingCalls && interactive()) main.postDelayed(this, 1_500) }
    }

    /** A ringing phone shows as the audio mode "ringtone": no phone permission needed to see it. */
    private fun watchCalls() {
        val want = prefs.contextKnocks
        if (want == watchingCalls) return
        watchingCalls = want
        if (Build.VERSION.SDK_INT >= 31) {
            if (want) {
                val l = AudioManager.OnModeChangedListener { m -> main.post { onMode(m) } }
                try { audio.addOnModeChangedListener(app.mainExecutor, l); modeListener = l } catch (_: Exception) {}
                // a call may be ringing already
                try { onMode(audio.mode) } catch (_: Exception) {}
            } else (modeListener as? AudioManager.OnModeChangedListener)?.let { try { audio.removeOnModeChangedListener(it) } catch (_: Exception) {} }
        } else if (want) { main.removeCallbacks(pollMode); main.post(pollMode) } else main.removeCallbacks(pollMode)
        if (!want) { GestureOverride.pop(CALL); GestureOverride.pop(CAMERA) }
    }

    private fun onMode(mode: Int) {
        if (mode == AudioManager.MODE_RINGTONE) { if (!GestureOverride.has(CALL)) GestureOverride.push(CALL, CALL_PRIORITY, callHandler) }
        else {
            GestureOverride.pop(CALL)
            if (mutedRinger) { mutedRinger = false; try { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_UNMUTE, 0) } catch (_: Exception) {} }
        }
    }

    /** Any knock silences the ringer. */
    private val callHandler = GestureOverride.Handler { _ ->
        main.post { silence(); app.db.log("Knock: ringer silenced") }
        true
    }

    @android.annotation.SuppressLint("MissingPermission") // caught: only the phone app may silence the ringer
    private fun silence() {
        val telecom = app.getSystemService(TelecomManager::class.java)
        try { telecom?.silenceRinger(); return } catch (_: SecurityException) {} catch (_: Exception) {}
        // not the phone app: mute the ring stream for this call instead, and put it back when the ringing stops
        try { audio.adjustStreamVolume(AudioManager.STREAM_RING, AudioManager.ADJUST_MUTE, 0); mutedRinger = true } catch (_: Exception) {}
    }
}
