package panko.app.ring

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import panko.app.MainActivity
import panko.app.R
import panko.app.data.Db
import panko.app.data.Insights
import panko.app.data.Prefs
import panko.core.SleepHabits
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The bedtime screen nudge (off by default): one notification a night when the phone is still in use
 * [AFTER_START_MIN] minutes after your bedtime window opened. The service calls [check] every few minutes; while
 * the screen is on the phone is awake, so those checks run when they matter.
 */
object ScreenNudge {
    const val AFTER_START_MIN = 15
    /** No nudge later than this after the window opened: by then you've likely chosen to be up. */
    const val UNTIL_MIN = 90
    const val CHECK_EVERY_MS = 5 * 60_000L
    private const val NOTIF_ID = 41
    private const val CHANNEL = "alerts"

    private var windowDay: LocalDate? = null
    private var windowStartMin: Int? = null

    @Synchronized
    fun check(ctx: Context, db: Db, prefs: Prefs, nowUtc: Long = System.currentTimeMillis() / 1000) {
        if (!prefs.screenNudge || prefs.demoRing) return
        val zone = ZoneId.systemDefault()
        val now = Instant.ofEpochSecond(nowUtc).atZone(zone)
        // the evening a bedtime after midnight belongs to
        val evening = if (now.hour < 12) now.toLocalDate().minusDays(1) else now.toLocalDate()
        if (prefs.screenNudgeDay == evening.toEpochDay()) return
        if (ctx.getSystemService(PowerManager::class.java)?.isInteractive != true) return
        if (windowDay != evening) {
            val insights = Insights(db, zone, prefs.settings(), nowUtc)
            windowStartMin = SleepHabits.bedtimeWindow(insights.summaries(evening, 14), evening, zone, prefs.sleepNeedMin)?.startMin
            windowDay = evening
        }
        val start = windowStartMin ?: return
        val startUtc = evening.atStartOfDay(zone).toEpochSecond() + start * 60L + (if (start < 12 * 60) 86_400L else 0L)
        val since = (nowUtc - startUtc) / 60
        if (since < AFTER_START_MIN || since > UNTIL_MIN) return
        prefs.screenNudgeDay = evening.toEpochDay()
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_bedtime)
            .setContentTitle("Bedtime window started at ${"%02d:%02d".format(start / 60, start % 60)}")
            .setContentText("Putting the phone down now makes falling asleep easier.")
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(30 * 60_000L).build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n) } catch (_: SecurityException) {}
        db.log("Screen nudge sent")
    }
}
