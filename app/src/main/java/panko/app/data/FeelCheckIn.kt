package panko.app.data

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import panko.app.PankoApp

/**
 * "How do you feel?" ([panko.core.ReadinessTuning]): an answer is stored as a [ReadingKind.FEEL] reading, and Ready's
 * tuning is fitted again from all the answers since the last reset. Until there are enough, Ready stays as it is.
 */
object FeelCheckIn {
    const val EXTRA_FEEL = "feel"
    const val ACTION = "panko.intent.action.FEEL"

    /** Stores [feel] (1–5) and refits; call off the main thread. */
    fun record(app: PankoApp, feel: Int, nowUtc: Long = System.currentTimeMillis() / 1000) {
        app.db.putReading(ReadingKind.FEEL, nowUtc, feel.coerceIn(1, 5), null, null, null)
        refit(app, nowUtc)
    }

    /** Through the shared screen engine, so the nights it has already scored aren't scored again. */
    fun refit(app: PankoApp, nowUtc: Long = System.currentTimeMillis() / 1000) {
        val db = app.db; val prefs = app.prefs
        val t = app.screenEngine().fitReadiness(prefs.settings(), nowUtc)
        prefs.readinessTuning = t?.encode()
        if (t != null) db.log("Ready tuning: ${t.answers} answers, agreement ${(t.agreementBefore * 100).toInt()}% → ${(t.agreementAfter * 100).toInt()}%")
    }

    /** Back to plain Ready; only answers from now on count. */
    fun reset(prefs: Prefs, nowUtc: Long = System.currentTimeMillis() / 1000) {
        prefs.tuneResetUtc = nowUtc
        prefs.readinessTuning = null
    }
}

/** The morning brief's "How do you feel?" buttons (not exported: only Panko's own notification sends it). */
class FeelReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != FeelCheckIn.ACTION) return
        val feel = intent.getIntExtra(FeelCheckIn.EXTRA_FEEL, 0).takeIf { it in 1..5 } ?: return
        val app = ctx.applicationContext as PankoApp
        val pending = goAsync()
        Thread {
            try { FeelCheckIn.record(app, feel) } catch (e: Exception) { runCatching { app.db.log("Feel answer failed: ${e.message}") } }
            finally {
                try { app.getSystemService(NotificationManager::class.java).cancel(NOTIF_MORNING) } catch (_: Exception) {}
                pending.finish()
            }
        }.start()
    }

    companion object {
        /** The morning brief's notification id (see RingService). */
        const val NOTIF_MORNING = 4
    }
}
