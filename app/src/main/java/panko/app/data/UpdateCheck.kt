package panko.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import panko.app.R
import panko.core.AppUpdate
import java.net.HttpURLConnection
import java.net.URL

/**
 * The automatic update check (on by default, Settings › Updates): at most once a day Panko asks GitHub for the newest
 * Panko release. The request carries nothing about you or your ring, only what any web request does (the phone's
 * address, and "Panko/<version>" as the app's name). A newer version shows in Settings and as one notification;
 * tapping either opens the release page, where you download and install the APK yourself.
 */
object UpdateCheck {
    const val LATEST_API = "https://api.github.com/repos/drjozd/panko/releases/latest"
    const val RELEASES_PAGE = "https://github.com/drjozd/panko/releases/latest"
    private const val CHANNEL = "updates"
    private const val NOTIF_ID = 7301

    sealed interface Result {
        data class Newer(val version: String, val url: String) : Result
        data object UpToDate : Result
        data object Off : Result
        data object NotDue : Result
        data class Failed(val why: String) : Result
    }

    fun installedVersion(ctx: Context): String? =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()

    /** Checks if one is due (or now, with [force]); remembers what it found; notifies once per new version. */
    suspend fun run(ctx: Context, prefs: Prefs, force: Boolean = false): Result = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!prefs.updateCheck) return@withContext Result.Off
        if (!force && !AppUpdate.due(true, now, prefs.updateLastCheckMs)) return@withContext Result.NotDue
        prefs.updateLastCheckMs = now
        val installed = installedVersion(ctx)
        val result = try { fetch(installed) } catch (e: Exception) { Result.Failed(e.message ?: e.javaClass.simpleName) }
        when (result) {
            is Result.Newer -> {
                prefs.updateLatest = result.version; prefs.updateUrl = result.url
                if (prefs.updateNotified != result.version) { notify(ctx, result); prefs.updateNotified = result.version }
            }
            Result.UpToDate -> { prefs.updateLatest = null; prefs.updateUrl = null }
            else -> {}
        }
        result
    }

    private fun fetch(installed: String?): Result {
        val c = URL(LATEST_API).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "Panko/${installed ?: "?"}")
            val code = c.responseCode
            if (code != 200) return Result.Failed("GitHub answered $code")
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")
            val url = json.optString("html_url").takeIf { it.startsWith("https://github.com/") } ?: RELEASES_PAGE
            return if (AppUpdate.isNewer(tag, installed)) Result.Newer(tag.removePrefix("v"), url) else Result.UpToDate
        } finally { c.disconnect() }
    }

    fun openPage(ctx: Context, url: String?) {
        val safe = url?.takeIf { it.startsWith("https://github.com/") } ?: RELEASES_PAGE
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(safe)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
    }

    private fun notify(ctx: Context, newer: Result.Newer) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(Intent.ACTION_VIEW, Uri.parse(newer.url)), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_download)
            .setContentTitle("Panko ${newer.version} is out")
            .setContentText("Tap to open the download page. Installing it keeps your data.")
            .setContentIntent(open).setAutoCancel(true).build()
        try { nm.notify(NOTIF_ID, n) } catch (_: SecurityException) {}
    }
}
