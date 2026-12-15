package panko.core

/**
 * The automatic update check's decisions, kept apart from the network so they can be tested: is a GitHub release newer
 * than the installed app, and is a check due. Panko is published only as GitHub releases (drjozd/panko); the check
 * reads "releases/latest", which skips the test builds marked as pre-releases.
 */
object AppUpdate {
    /** Checks run at most this often (a failed check counts too, so a missing network isn't retried all day). */
    const val INTERVAL_MS = 24 * 3600_000L

    /** "v1.0.12", "1.0.12" or "1.2" → [1, 0, 12] / [1, 2]; anything after a "-" or "+" is ignored. Null if not a version. */
    fun parse(version: String?): List<Int>? {
        val core = version?.trim()?.removePrefix("v")?.removePrefix("V")?.substringBefore('-')?.substringBefore('+') ?: return null
        if (core.isEmpty()) return null
        val parts = core.split('.')
        if (parts.any { it.isEmpty() || it.any { c -> !c.isDigit() } || it.length > 9 }) return null
        return parts.map { it.toInt() }
    }

    /** True when [latest] is a higher version than [installed] ("1.0.9" < "1.0.10" < "1.1"). Unreadable → false. */
    fun isNewer(latest: String?, installed: String?): Boolean {
        val a = parse(latest) ?: return false
        val b = parse(installed) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** A check is due when it's on and the last one is a day old (or the clock went backwards). */
    fun due(on: Boolean, nowMs: Long, lastCheckMs: Long): Boolean =
        on && (lastCheckMs <= 0 || nowMs - lastCheckMs >= INTERVAL_MS || nowMs < lastCheckMs)
}
