package panko.app.alarm

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import panko.app.PankoApp
import panko.app.R
import panko.app.data.MinuteKind
import panko.app.data.ReadingKind
import panko.app.ring.GestureOverride
import panko.app.ring.RingService
import panko.core.SleepStager
import panko.core.WakeWindow
import java.time.ZonedDateTime

/**
 * Panko's own smart alarm. You set a latest wake time, a window before it (10–45 min) and the days. At the window's
 * start Panko makes sure the ring is connected and streams its accelerometer slowly for a movement score; every 30 s it
 * asks [WakeWindow] whether this is a good moment (a movement burst, heart rate up, or a light-sleep guess with a stir).
 * The alarm clock entry at the latest wake time rings in any case. The ring has no motor: the phone rings, with the
 * volume rising over a minute and a sunrise on the screen ([AlarmActivity]). On the ring, a knock snoozes (9 minutes,
 * at most [MAX_SNOOZES] times) and palm up + knock dismisses. Dismissing stores the time as the night's confirmed wake.
 *
 * Android's own alarm apps can't be dismissed reliably by another app, so Panko rings its own.
 */
object WakeAlarm {
    const val ACTION_WATCH = "panko.alarm.WATCH"
    const val ACTION_RING = "panko.alarm.RING"
    const val ACTION_SNOOZE = "panko.alarm.SNOOZE"
    const val ACTION_DISMISS = "panko.alarm.DISMISS"
    const val OVERRIDE_KEY = "wake-alarm"
    const val OVERRIDE_PRIORITY = 100
    const val SNOOZE_MIN = 9
    const val MAX_SNOOZES = 3
    private const val CHANNEL = "wake-alarm"
    private const val NOTIF_ID = 40
    private const val CHECK_EVERY_MS = 30_000L
    private const val SYNC_EVERY_MS = 10 * 60_000L
    /** Nobody answers: it stops after this long (a snooze while snoozes are left). */
    private const val RING_MAX_MS = 10 * 60_000L
    private const val RAMP_MS = 60_000L

    /** What the alarm screen shows while it rings. */
    data class Ringing(val reason: String, val snoozesLeft: Int, val sinceElapsedMs: Long)

    private val _ringing = MutableStateFlow<Ringing?>(null)
    val ringing: StateFlow<Ringing?> = _ringing

    private val main = Handler(Looper.getMainLooper())
    /** Database reads for the decision, off the main thread. */
    private val work by lazy { Handler(HandlerThread("panko-alarm").also { it.start() }.looper) }

    // ---- scheduling ------------------------------------------------------------------------------------

    fun canExact(ctx: Context): Boolean = Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun canFullScreen(ctx: Context): Boolean = Build.VERSION.SDK_INT < 34 || ctx.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    private fun pi(ctx: Context, action: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(ctx, code, Intent(ctx, WakeAlarmReceiver::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun screen(ctx: Context): PendingIntent = PendingIntent.getActivity(ctx, 41,
        Intent(ctx, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Sets (or clears) the next alarm from the settings. Called on any change, after boot, and after each alarm. */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext as PankoApp
        val prefs = app.prefs
        val am = ctx.getSystemService(AlarmManager::class.java)
        // ringing, or a snooze running: that alarm stands (after a reboot its ring is set again)
        if (_ringing.value != null) return
        if (prefs.alarmSnoozeUntilMs > System.currentTimeMillis()) { setClock(ctx, prefs.alarmSnoozeUntilMs, pi(ctx, ACTION_RING, 43)); return }
        am.cancel(pi(ctx, ACTION_WATCH, 42)); am.cancel(pi(ctx, ACTION_RING, 43))
        if (!prefs.smartAlarmOn) { prefs.alarmDeadlineUtc = 0; stopWatch(ctx); return }
        val deadline = WakeWindow.nextDeadline(ZonedDateTime.now(), prefs.smartAlarmMin, prefs.smartAlarmDays, prefs.alarmHandledUtc)
        if (deadline == null) { prefs.alarmDeadlineUtc = 0; return }
        val deadlineMs = deadline.toInstant().toEpochMilli()
        prefs.alarmDeadlineUtc = deadlineMs / 1000; prefs.alarmWindowMin = prefs.smartAlarmWindow; prefs.alarmSnoozes = 0
        setClock(ctx, deadlineMs, pi(ctx, ACTION_RING, 43))
        val startMs = deadlineMs - prefs.smartAlarmWindow * 60_000L
        if (startMs > System.currentTimeMillis()) setExact(ctx, startMs, pi(ctx, ACTION_WATCH, 42)) else startWatch(ctx)
    }

    /** The latest wake time as an alarm clock (the phone shows it, and it fires in Doze); inexact without the permission. */
    private fun setClock(ctx: Context, atMs: Long, op: PendingIntent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        try {
            if (canExact(ctx)) { am.setAlarmClock(AlarmManager.AlarmClockInfo(atMs, screen(ctx)), op); return }
        } catch (_: SecurityException) {}
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, op)
    }

    private fun setExact(ctx: Context, atMs: Long, op: PendingIntent) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        try {
            if (canExact(ctx)) { am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, op); return }
        } catch (_: SecurityException) {}
        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, op)
    }

    // ---- the window ---------------------------------------------------------------------------------------

    private var watching = false
    private var watchLock: PowerManager.WakeLock? = null
    private var lastSyncMs = 0L

    fun startWatch(ctx: Context) = main.post {
        val app = ctx.applicationContext as PankoApp
        if (watching || _ringing.value != null || app.prefs.alarmDeadlineUtc == 0L) return@post
        watching = true
        app.db.log("Smart alarm: window open until ${java.time.Instant.ofEpochSecond(app.prefs.alarmDeadlineUtc).atZone(java.time.ZoneId.systemDefault()).toLocalTime()}; watching for a good moment")
        // the window is at most 45 minutes: keep the phone awake for it (released as soon as the alarm rings or stops)
        watchLock = ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "panko:wakewindow")
            .apply { setReferenceCounted(false); acquire((app.prefs.alarmWindowMin + 5) * 60_000L) }
        try { RingService.start(app, app.prefs) } catch (_: Exception) {}
        lastSyncMs = 0L
        main.post { tick(app) }
    }

    fun stopWatch(ctx: Context) = main.post {
        if (!watching) return@post
        watching = false
        main.removeCallbacksAndMessages(TICK)
        RingService.instance?.setWakeWatch(false)
        watchLock?.let { if (it.isHeld) it.release() }; watchLock = null
    }

    private val TICK = Any()

    private fun tick(app: PankoApp) {
        if (!watching) return
        val svc = RingService.instance
        svc?.setWakeWatch(true)
        // the night's heart rate (and any new reading) comes with a sync
        val now = SystemClock.elapsedRealtime()
        if (svc != null && now - lastSyncMs >= SYNC_EVERY_MS) { lastSyncMs = now; svc.syncNow(1) }
        val deadline = app.prefs.alarmDeadlineUtc
        val start = deadline - app.prefs.alarmWindowMin * 60L
        work.post {
            val d = try { decide(app, start, deadline, System.currentTimeMillis() / 1000) }
                catch (e: Exception) { app.db.log("Smart alarm: ${e.javaClass.simpleName}: ${e.message}"); null }
            main.post {
                if (!watching) return@post
                if (d != null && d.ring) ring(app, d.detail)
                else main.postAtTime({ tick(app) }, TICK, SystemClock.uptimeMillis() + CHECK_EVERY_MS)
            }
        }
    }

    private fun decide(app: PankoApp, start: Long, deadline: Long, now: Long): WakeWindow.Decision {
        val from = start - WakeWindow.SETTLED_S
        val motion = app.db.minutes(MinuteKind.MOTION, from, now + 60)
        val hr = app.db.minutes(MinuteKind.HEART_RATE, from, now + 60) + app.db.minutes(MinuteKind.REST_HEART_RATE, from, now + 60)
        // a rough light/REM guess for this minute, from the last six hours as one night
        val nightFrom = now / 60 * 60 - 6 * 3600
        val n = ((now - nightFrom) / 60).toInt() + 1
        val byIndex = app.db.minutes(MinuteKind.HEART_RATE, nightFrom, now + 60).mapKeys { ((it.key - nightFrom) / 60).toInt() }.filterKeys { it in 0 until n }
        val stage = if (byIndex.size >= SleepStager.MIN_READINGS) SleepStager.stage(BooleanArray(n) { true }, byIndex).last() else null
        return WakeWindow.decide(WakeWindow.Input(start, deadline, now, motion, hr, stage))
    }

    // ---- ringing ------------------------------------------------------------------------------------------

    private var player: MediaPlayer? = null
    private val ramp = object : Runnable {
        override fun run() {
            val r = _ringing.value ?: return
            val f = ((SystemClock.elapsedRealtime() - r.sinceElapsedMs).toFloat() / RAMP_MS).coerceIn(0.05f, 1f)
            try { player?.setVolume(f, f) } catch (_: Exception) {}
            if (f < 1f) main.postDelayed(this, 1_000)
        }
    }
    private val giveUp = Runnable { _ringing.value?.let { r -> appRef?.let { if (r.snoozesLeft > 0) snooze(it) else dismiss(it, confirmed = false) } } }
    private var appRef: PankoApp? = null

    /** Rings now: at the deadline, at a snooze's end, or at a good moment in the window. */
    fun ring(ctx: Context, reason: String) = main.post {
        val app = ctx.applicationContext as PankoApp
        appRef = app
        if (_ringing.value != null) return@post
        app.prefs.alarmSnoozeUntilMs = 0
        stopWatch(app)
        val left = (MAX_SNOOZES - app.prefs.alarmSnoozes).coerceAtLeast(0)
        _ringing.value = Ringing(reason, left, SystemClock.elapsedRealtime())
        app.db.log("Smart alarm: ringing ($reason)")
        GestureOverride.push(OVERRIDE_KEY, OVERRIDE_PRIORITY) { kind ->
            main.post {
                if (kind == GestureOverride.Kind.PALM_KNOCK) dismiss(app, confirmed = true, how = "palm up and a knock")
                else if (kind == GestureOverride.Kind.KNOCK && (_ringing.value?.snoozesLeft ?: 0) > 0) snooze(app, how = "a knock")
            }
            true   // while it rings, every knock belongs to the alarm
        }
        sound(app)
        notify(app, reason, left)
        main.postDelayed(giveUp, RING_MAX_MS)
    }

    fun snooze(ctx: Context, how: String = "the screen") = main.post {
        val app = ctx.applicationContext as PankoApp
        val r = _ringing.value ?: return@post
        if (r.snoozesLeft <= 0) return@post
        stopRinging(app)
        app.prefs.alarmSnoozes = app.prefs.alarmSnoozes + 1
        app.prefs.alarmSnoozeUntilMs = System.currentTimeMillis() + SNOOZE_MIN * 60_000L
        setClock(app, app.prefs.alarmSnoozeUntilMs, pi(app, ACTION_RING, 43))
        app.db.log("Smart alarm: snoozed $SNOOZE_MIN min by $how")
    }

    fun dismiss(ctx: Context, confirmed: Boolean = true, how: String = "the screen") = main.post {
        val app = ctx.applicationContext as PankoApp
        if (_ringing.value == null) return@post
        stopRinging(app)
        // this morning's alarm is done: the next schedule looks past its deadline
        if (app.prefs.alarmDeadlineUtc > 0) app.prefs.alarmHandledUtc = app.prefs.alarmDeadlineUtc
        app.prefs.alarmSnoozeUntilMs = 0
        val now = System.currentTimeMillis() / 1000
        if (confirmed) work.post { try { app.db.putReading(ReadingKind.WAKE_CONFIRMED, now, 1, note = "smart alarm") } catch (_: Exception) {} }
        // the sleep automations take the dismiss as a wake
        if (confirmed) work.post { try { panko.app.ring.SleepAutomations.alarmDismissed(app) } catch (_: Exception) {} }
        app.db.log(if (confirmed) "Smart alarm: dismissed by $how; wake confirmed" else "Smart alarm: stopped after ${RING_MAX_MS / 60_000} minutes unanswered")
        schedule(app)   // the next one
    }

    private fun stopRinging(app: PankoApp) {
        main.removeCallbacks(giveUp); main.removeCallbacks(ramp)
        GestureOverride.pop(OVERRIDE_KEY)
        try { player?.stop() } catch (_: Exception) {}
        try { player?.release() } catch (_: Exception) {}
        player = null
        try { app.getSystemService(Vibrator::class.java)?.cancel() } catch (_: Exception) {}
        app.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
        _ringing.value = null
    }

    private fun sound(app: PankoApp) {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        player = try {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(app, uri); isLooping = true; setVolume(0.05f, 0.05f); prepare(); start()
            }
        } catch (e: Exception) { app.db.log("Smart alarm: no alarm sound (${e.javaClass.simpleName})"); null }
        main.post(ramp)
        try {
            app.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 1500), 0),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        } catch (_: Exception) {}
    }

    private fun notify(app: PankoApp, reason: String, left: Int) {
        val nm = app.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Smart alarm", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "The smart alarm while it rings"; setSound(null, null); enableVibration(false)
        })
        val b = Notification.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_timer).setContentTitle("Good morning")
            .setContentText(reason).setCategory(Notification.CATEGORY_ALARM).setOngoing(true)
            .setFullScreenIntent(screen(app), true).setContentIntent(screen(app))
            .addAction(Notification.Action.Builder(null, "Dismiss", pi(app, ACTION_DISMISS, 45)).build())
        if (left > 0) b.addAction(Notification.Action.Builder(null, "Snooze $SNOOZE_MIN min", pi(app, ACTION_SNOOZE, 44)).build())
        try { nm.notify(NOTIF_ID, b.build()) } catch (_: SecurityException) {}
        // on older Android, or when allowed, open the alarm screen straight away
        try { app.startActivity(Intent(app, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }
}

/** The alarm's own broadcasts (not exported), plus clock changes and boot, which move the next alarm. */
class WakeAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        // the work is posted to the main looper: hold the broadcast (and the CPU) until it has run
        val pending = goAsync()
        val lock = ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "panko:alarmrx")
            .apply { setReferenceCounted(false); acquire(30_000L) }
        when (intent.action) {
            WakeAlarm.ACTION_WATCH -> WakeAlarm.startWatch(ctx)
            WakeAlarm.ACTION_RING -> WakeAlarm.ring(ctx, if ((ctx.applicationContext as PankoApp).prefs.alarmSnoozes > 0) "Snooze is over" else "Your latest wake time")
            WakeAlarm.ACTION_SNOOZE -> WakeAlarm.snooze(ctx)
            WakeAlarm.ACTION_DISMISS -> WakeAlarm.dismiss(ctx)
            else -> WakeAlarm.schedule(ctx)
        }
        // runs after the posted work (same looper, posted later)
        Handler(Looper.getMainLooper()).post {
            try { if (lock.isHeld) lock.release() } catch (_: Exception) {}
            pending.finish()
        }
    }
}
