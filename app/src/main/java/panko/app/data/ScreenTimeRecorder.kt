package panko.app.data

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import panko.core.ScreenTime
import java.time.Instant
import java.time.ZoneId

/**
 * Screen time around sleep ([ScreenTime]): reads the phone's screen on/off events through Usage Access, once per
 * scored night, and stores the minutes as a [ReadingKind.SCREEN_NIGHT] reading at the night's onset (v1 = minutes in
 * the hour before sleep, v2 = in the half hour after waking). A night with [ScreenTime.LATE_MIN] or more before
 * sleep also gets the [ScreenTime.LATE_TAG] tag on the evening before it, so discoveries compare those nights.
 * Off unless switched on in Settings, and nothing is read without Usage Access.
 */
object ScreenTimeRecorder {
    /** Android keeps usage events for a few days; nights older than this are left alone. */
    const val NIGHTS_BACK = 6L

    fun hasAccess(ctx: Context): Boolean = try {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
    } catch (_: Exception) { false }

    /** Android's Usage Access screen, where Panko can be allowed. */
    fun accessIntent(): Intent = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Screen on/off between [fromUtc] and [toUtc] (epoch seconds). */
    fun events(ctx: Context, fromUtc: Long, toUtc: Long): List<ScreenTime.Event> {
        val usm = ctx.getSystemService(UsageStatsManager::class.java) ?: return emptyList()
        val out = ArrayList<ScreenTime.Event>()
        val q = usm.queryEvents(fromUtc * 1000, toUtc * 1000) ?: return emptyList()
        val e = UsageEvents.Event()
        while (q.hasNextEvent()) {
            q.getNextEvent(e)
            when (e.eventType) {
                UsageEvents.Event.SCREEN_INTERACTIVE -> out += ScreenTime.Event(e.timeStamp / 1000, true)
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> out += ScreenTime.Event(e.timeStamp / 1000, false)
            }
        }
        return out
    }

    /** Records the recent nights that have none yet. Returns how many were recorded. */
    @Synchronized
    fun record(ctx: Context, db: Db, prefs: Prefs, nowUtc: Long = System.currentTimeMillis() / 1000): Int {
        if (!prefs.screenTime || prefs.demoRing || !hasAccess(ctx)) return 0
        val zone = ZoneId.systemDefault()
        val insights = Insights(db, zone, prefs.settings(), nowUtc)
        val today = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()
        var recorded = 0
        for (back in 0..NIGHTS_BACK) {
            val night = insights.summary(today.minusDays(back)) ?: continue
            // the half hour after waking has to be over, and the night settled
            if (nowUtc < night.wakeUtc + (ScreenTime.AFTER_MIN + 5) * 60L) continue
            if (db.readings(ReadingKind.SCREEN_NIGHT, night.onsetUtc - 3 * 3600, night.wakeUtc, 1).isNotEmpty()) continue
            val ev = events(ctx, night.onsetUtc - ScreenTime.BEFORE_MIN * 60L - ScreenTime.LEAD_S, night.wakeUtc + ScreenTime.AFTER_MIN * 60L)
            // no events at all: Android no longer has that night, which isn't the same as a screen left alone
            if (ev.isEmpty()) continue
            val n = ScreenTime.night(ev, night.onsetUtc, night.wakeUtc)
            db.putReading(ReadingKind.SCREEN_NIGHT, night.onsetUtc, n.beforeMin, n.afterMin, null, null)
            if (n.late) db.addTag(night.date.minusDays(1), ScreenTime.LATE_TAG, night.onsetUtc)
            recorded++
        }
        if (recorded > 0) db.log("Screen time: $recorded ${if (recorded == 1) "night" else "nights"} recorded")
        return recorded
    }
}
