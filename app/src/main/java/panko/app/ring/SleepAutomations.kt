package panko.app.ring

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.provider.Settings
import panko.app.PankoApp
import panko.app.data.Db
import panko.app.data.MinuteKind
import panko.app.data.Prefs
import panko.core.LiveSleep
import panko.core.PoseEngine
import panko.core.RingWear
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Sleep automations (Settings › Automations, every one off by default). When [LiveSleep] decides you fell asleep or
 * woke, Panko can pause what's playing on the phone, press pause on the TV it's connected to as a Bluetooth remote,
 * turn Do Not Disturb on for the night (and off again at the wake, only if Panko turned it on), and broadcast
 * [ACTION_FELL_ASLEEP] / [ACTION_WOKE_UP] / [ACTION_RING_OFF] / [ACTION_RING_ON] for Tasker or Home Assistant.
 *
 * The service calls [check] about once a minute (less while the phone dozes, so an event can come late); the smart
 * alarm's dismiss calls [alarmDismissed]. Nothing runs while every automation is off.
 */
object SleepAutomations {
    const val ACTION_FELL_ASLEEP = "panko.intent.action.FELL_ASLEEP"
    const val ACTION_WOKE_UP = "panko.intent.action.WOKE_UP"
    const val ACTION_RING_OFF = "panko.intent.action.RING_OFF"
    const val ACTION_RING_ON = "panko.intent.action.RING_ON"
    const val CHECK_EVERY_MS = 60_000L
    private const val LOOK_BACK_S = 90 * 60L
    /** A chip temperature reading this old no longer says whether the ring is on a finger. */
    private const val TEMP_FRESH_S = 20 * 60L

    /** When this process began watching: nothing about stillness is known before it. */
    private var watchSinceUtc = 0L
    private var lastTotal: Int? = null
    private var lastTotalDay: LocalDate? = null
    /** Live step deltas by minute (the ring pushes its running total; history only lands with a sync). */
    private val liveSteps = HashMap<Long, Int>()
    private var levelDay: LocalDate? = null
    private var level: Double? = null

    fun hasDndAccess(ctx: Context): Boolean = ctx.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

    fun dndAccessIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** [worn] for the wind-down nudge ([WindDownNudge]). */
    fun wornNow(live: LiveRing, nowUtc: Long): Boolean? = worn(live, nowUtc)

    /** "Start wind-down" on the wind-down nudge: Do Not Disturb on now, turned off at the wake like the night's own. */
    @Synchronized
    fun windDown(app: PankoApp) {
        if (!app.prefs.autoDnd) return
        app.db.log("Automations: wind-down started from the nudge")
        dnd(app, app.db, app.prefs, true)
        if (app.prefs.autoDndSet) app.prefs.windDownDndUtc = System.currentTimeMillis() / 1000
    }

    /** Do Not Disturb from "Start wind-down" goes off after this long if no sleep was seen (the night's WOKE never comes). */
    const val WIND_DOWN_DND_MAX_S = 3 * 3600L

    /** On a finger and off the charger; null while the ring isn't connected (unknown). */
    private fun worn(live: LiveRing, nowUtc: Long): Boolean? {
        if (!live.connected) return null
        if (live.onCharger) return false
        val t = live.chipTemp
        if (t != null && nowUtc - live.chipTempAtUtc <= TEMP_FRESH_S) return t * 100 >= panko.core.OffFinger.WORN_MIN_CENTI
        return true
    }

    @Synchronized
    fun check(ctx: Context, db: Db, prefs: Prefs, live: LiveRing, nowUtc: Long = System.currentTimeMillis() / 1000) {
        if (!prefs.anyAutomation || prefs.demoRing) { watchSinceUtc = 0; lastTotal = null; liveSteps.clear(); return }
        if (watchSinceUtc == 0L) watchSinceUtc = nowUtc
        val zone = ZoneId.systemDefault()
        val local = Instant.ofEpochSecond(nowUtc).atZone(zone)
        val minute = nowUtc / 60 * 60

        // live steps: the growth of today's running total since the last look, credited to this minute
        live.todaySteps?.let { total ->
            val prev = lastTotal
            if (prev != null && lastTotalDay == local.toLocalDate() && total > prev) liveSteps[minute] = (liveSteps[minute] ?: 0) + (total - prev)
            lastTotal = total; lastTotalDay = local.toLocalDate()
        }
        liveSteps.keys.removeAll { it < nowUtc - LOOK_BACK_S }

        // ring off and on
        val (wear, wearEvent) = RingWear.step(RingWear.State.decode(prefs.ringWearState), worn(live, nowUtc), nowUtc)
        prefs.ringWearState = wear.encode()
        wearEvent?.let { e ->
            db.log("Automations: ring ${if (e == RingWear.Event.RING_OFF) "off" else "on"}")
            if (prefs.autoBroadcast) broadcast(ctx, if (e == RingWear.Event.RING_OFF) ACTION_RING_OFF else ACTION_RING_ON, wear.changedUtc)
        }

        // the evening's still heart rate, once an evening (the 4 hours before the night window)
        val evening = if (local.hour < 12) local.toLocalDate().minusDays(1) else local.toLocalDate()
        if (levelDay != evening) {
            val start = evening.atStartOfDay(zone).toEpochSecond() + prefs.nightStartMin * 60L + (if (prefs.nightStartMin < 12 * 60) 86_400L else 0L)
            val from = start - 4 * 3600L
            level = LiveSleep.stillLevel(db.minutes(MinuteKind.HEART_RATE, from, start), db.minutes(MinuteKind.STEPS, from - 600, start), from, start)
            // before the window opens the evening isn't over: look again later
            if (nowUtc >= start) levelDay = evening
        }

        val from = maxOf(watchSinceUtc, nowUtc - LOOK_BACK_S)
        val synced = prefs.lastHistoryUtc / 60 * 60
        val steps = db.minutes(MinuteKind.STEPS, nowUtc - LOOK_BACK_S, nowUtc + 60).filterKeys { it < synced } +
            liveSteps.filterKeys { it >= synced }
        val hr = db.minutes(MinuteKind.HEART_RATE, nowUtc - LOOK_BACK_S, nowUtc + 60) + db.minutes(MinuteKind.REST_HEART_RATE, nowUtc - LOOK_BACK_S, nowUtc + 60)
        val input = LiveSleep.Input(nowUtc, local.hour * 60 + local.minute, prefs.nightStartMin, prefs.nightEndMin,
            wear.worn == true, wear.changedUtc, from, steps, db.minutes(MinuteKind.MOTION, nowUtc - LOOK_BACK_S, nowUtc + 60), hr, level)
        val step = LiveSleep.step(LiveSleep.State.decode(prefs.liveSleepState), input)
        prefs.liveSleepState = step.state.encode()
        step.event?.let { run(ctx, db, prefs, it, step.detail, nowUtc) }
        // "Start wind-down" turned Do Not Disturb on: once asleep the night's own wake turns it off; if sleep never
        // comes (ring off, a late night out) it goes off on its own rather than staying on into the next day
        val wd = prefs.windDownDndUtc
        if (wd > 0) {
            if (step.state.asleep || !prefs.autoDndSet) prefs.windDownDndUtc = 0
            else if (nowUtc - wd > WIND_DOWN_DND_MAX_S) {
                prefs.windDownDndUtc = 0
                db.log("Automations: no sleep since wind-down, Do Not Disturb off")
                dnd(ctx, db, prefs, false)
            }
        }
    }

    /** The smart alarm was dismissed ([panko.app.alarm.WakeAlarm]): that's a wake. */
    @Synchronized
    fun alarmDismissed(ctx: Context) {
        val app = ctx.applicationContext as PankoApp
        val prefs = app.prefs
        if (!prefs.anyAutomation || prefs.demoRing) return
        val now = System.currentTimeMillis() / 1000
        val step = LiveSleep.alarmDismissed(LiveSleep.State.decode(prefs.liveSleepState), now)
        prefs.liveSleepState = step.state.encode()
        step.event?.let { run(app, app.db, prefs, it, step.detail, now) }
    }

    private fun run(ctx: Context, db: Db, prefs: Prefs, e: LiveSleep.Event, detail: String, nowUtc: Long) {
        db.log("Automations: ${e.name.lowercase().replace('_', ' ')} ($detail)")
        when (e) {
            LiveSleep.Event.FELL_ASLEEP -> {
                if (prefs.autoPauseMedia) {
                    // play/pause only pauses when something is playing; with nothing playing it would start it
                    val am = ctx.getSystemService(AudioManager::class.java)
                    if (am.isMusicActive) Actions.run(ctx, "media_play_pause", PoseEngine.Command.CLICK)
                }
                if (prefs.autoRemotePause) {
                    val remote = (ctx.applicationContext as PankoApp).remote
                    if (remote.status.value.state == RemoteStatus.State.CONNECTED && !remote.send("hid_pause")) db.log("Automations: the remote's pause wasn't sent")
                }
                if (prefs.autoDnd) dnd(ctx, db, prefs, true)
                if (prefs.autoBroadcast) broadcast(ctx, ACTION_FELL_ASLEEP, nowUtc)
            }
            LiveSleep.Event.WOKE -> {
                dnd(ctx, db, prefs, false)
                if (prefs.autoBroadcast) broadcast(ctx, ACTION_WOKE_UP, nowUtc)
            }
            // the night ended unseen: undo what Panko changed, announce nothing
            LiveSleep.Event.EXPIRED -> dnd(ctx, db, prefs, false)
        }
    }

    /** Do Not Disturb on for the night (priority only), and off at the wake only when Panko was the one to turn it on. */
    private fun dnd(ctx: Context, db: Db, prefs: Prefs, on: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (!nm.isNotificationPolicyAccessGranted) { if (on) db.log("Automations: no Do Not Disturb access"); return }
        try {
            if (on) {
                if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL) {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    prefs.autoDndSet = true
                }
            } else if (prefs.autoDndSet) {
                prefs.autoDndSet = false
                if (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
            }
        } catch (e: SecurityException) { db.log("Automations: Do Not Disturb refused (${e.message})") }
    }

    /** For automation apps; any app can receive it, which is why it's off by default. */
    private fun broadcast(ctx: Context, action: String, atUtc: Long) {
        try { ctx.sendBroadcast(Intent(action).putExtra("utc", atUtc)) } catch (_: Exception) {}
    }
}
