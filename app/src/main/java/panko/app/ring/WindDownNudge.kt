package panko.app.ring

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import panko.app.MainActivity
import panko.app.PankoApp
import panko.app.R
import panko.app.data.Db
import panko.app.data.Insights
import panko.app.data.Prefs
import panko.core.LiveSleep
import panko.core.WindDown
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The wind-down nudge ([WindDown], off by default): one notification 30–45 minutes before tonight's bedtime window
 * opens. Skipped once you're asleep or with the ring off the finger. With the Do Not Disturb automation on, it
 * carries a "Start wind-down" button that turns Do Not Disturb on now; the automation turns it off at the wake.
 * The service calls [check] with the screen nudge's checks, every few minutes.
 */
object WindDownNudge {
    private const val NOTIF_ID = 42
    private const val CHANNEL = "alerts"
    const val ACTION_START = "panko.intent.action.START_WIND_DOWN"

    private var planDay: LocalDate? = null
    private var planAtUtc = 0L
    private var plan: Triple<Long, WindDown.Lead, Pair<Int, Int?>>? = null
    /** The plan is worked out again after this long: a sync, a changed setting or a night just scored can move it. */
    private const val PLAN_FRESH_S = 3600L

    @Synchronized
    fun check(ctx: Context, db: Db, prefs: Prefs, live: LiveRing, nowUtc: Long = System.currentTimeMillis() / 1000) {
        if (!prefs.windDownNudge || prefs.demoRing) return
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochSecond(nowUtc).atZone(zone)
        // the evening a bedtime after midnight belongs to
        val evening = if (now.hour < 12) now.toLocalDate().minusDays(1) else now.toLocalDate()
        if (prefs.windDownDay == evening.toEpochDay()) return
        if (planDay != evening || nowUtc - planAtUtc >= PLAN_FRESH_S || nowUtc < planAtUtc) {
            val insights = Insights(db, zone, prefs.settings(), nowUtc)
            val w = insights.bedtimeWindow(evening)
            plan = w?.let {
                val owed = insights.sleepBank(evening)?.minutes?.let { b -> -b }?.takeIf { o -> o > 0 }
                val tomorrow = evening.plusDays(1)
                val alarm = if (prefs.smartAlarmOn && prefs.smartAlarmDays and (1 shl (tomorrow.dayOfWeek.value - 1)) != 0) prefs.smartAlarmMin else null
                val start = WindDown.windowStartUtc(evening, it.startMin, zone)
                Triple(start, WindDown.lead(owed, alarm, it.typicalWakeMin), it.startMin to owed)
            }
            planDay = evening; planAtUtc = nowUtc
        }
        val (startUtc, lead, info) = plan ?: return
        val sleep = LiveSleep.State.decode(prefs.liveSleepState)
        val asleep = prefs.anyAutomation && sleep.asleep && nowUtc - sleep.onsetUtc < 16 * 3600L
        if (!WindDown.due(nowUtc, startUtc, lead, asleep, SleepAutomations.wornNow(live, nowUtc))) return
        prefs.windDownDay = evening.toEpochDay()
        val (title, text) = WindDown.message(info.first, lead, info.second)
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_bedtime).setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true)
            .setTimeoutAfter((lead.minutes + 30) * 60_000L)
        if (prefs.autoDnd && SleepAutomations.hasDndAccess(ctx)) {
            val start = PendingIntent.getBroadcast(ctx, 3, Intent(ctx, WindDownReceiver::class.java).setAction(ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            b.addAction(Notification.Action.Builder(null, "Start wind-down", start).build())
        }
        try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, b.build()) } catch (_: SecurityException) {}
        db.log("Wind-down nudge sent (${lead.minutes} min ahead, ${lead.why.name.lowercase()})")
    }

    fun dismiss(ctx: Context) { try { ctx.getSystemService(NotificationManager::class.java).cancel(NOTIF_ID) } catch (_: Exception) {} }
}

/** "Start wind-down" on the nudge: Do Not Disturb on now, through the sleep automations (not exported). */
class WindDownReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != WindDownNudge.ACTION_START) return
        val app = ctx.applicationContext as PankoApp
        // Do Not Disturb and the log write: off the main thread
        val pending = goAsync()
        Thread {
            try { SleepAutomations.windDown(app) } catch (e: Exception) { runCatching { app.db.log("Wind-down start failed: ${e.message}") } }
            finally { WindDownNudge.dismiss(app); pending.finish() }
        }.start()
    }
}
