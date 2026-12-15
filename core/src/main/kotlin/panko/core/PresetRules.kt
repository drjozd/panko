package panko.core

/**
 * Automatic gesture presets: rules of the form "when this Bluetooth remote host is connected, or this app is in front,
 * use this preset". Pure logic; the app feeds it the connected host and the foreground app and applies what it says.
 *
 * Order: app rules come before host rules (the app you're looking at on the phone is the more specific signal; the
 * phone can't see which app is open on the TV or glasses, only which device is connected). Within each kind the first
 * matching rule in the list wins.
 */
object PresetRules {
    enum class Kind { APP, HOST }

    /** [match]: a package name for APP; for HOST a device name or address, or [ANY_HOST] for any connected host. */
    data class Rule(val kind: Kind, val match: String, val preset: String)

    const val ANY_HOST = "*"

    /** Reader and short-video apps that get the Reader preset out of the box (once automatic presets are on). */
    val READER_APPS = listOf(
        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",   // TikTok
        "com.google.android.youtube",                               // YouTube (Shorts)
        "com.instagram.android",                                    // Reels
        "com.reddit.frontpage",
        "com.amazon.kindle", "com.google.android.apps.books",
        "com.flyersoft.moonreader", "org.readera", "com.foobnix.pro.pdf.reader", "org.koreader.launcher",
        "com.medium.reader", "com.pocket.app",
    )

    fun defaults(reader: String = "READER"): List<Rule> = READER_APPS.map { Rule(Kind.APP, it, reader) }

    /** The rule that applies now, or null for none. [host] and [hostAddress] are null when no host is connected. */
    fun pick(rules: List<Rule>, app: String?, host: String?, hostAddress: String?): Rule? {
        if (app != null) rules.firstOrNull { it.kind == Kind.APP && it.match == app }?.let { return it }
        if (host == null && hostAddress == null) return null
        return rules.firstOrNull { r ->
            r.kind == Kind.HOST && (r.match == ANY_HOST || r.match.equals(host, ignoreCase = true) || r.match.equals(hostAddress, ignoreCase = true))
        }
    }

    /**
     * Windows that come and go over an app without meaning you left it: the notification shade, keyboards, the
     * system's own dialogs. They don't count as a change of foreground app.
     */
    fun transient(pkg: String): Boolean = pkg == "com.android.systemui" || pkg == "android" ||
        pkg.contains("inputmethod") || pkg.endsWith(".keyboard") || pkg.contains(".ime") || pkg == "com.google.android.permissioncontroller"

    fun encode(rules: List<Rule>): String = rules.joinToString(";") { "${it.kind.name}|${clean(it.match)}|${clean(it.preset)}" }

    fun decode(s: String?): List<Rule> {
        if (s.isNullOrBlank()) return emptyList()
        return s.split(";").mapNotNull { part ->
            val f = part.split("|")
            if (f.size != 3 || f[1].isBlank()) return@mapNotNull null
            val kind = Kind.values().firstOrNull { it.name == f[0] } ?: return@mapNotNull null
            Rule(kind, f[1], f[2])
        }
    }

    private fun clean(s: String) = s.replace(";", " ").replace("|", " ").trim()

    /**
     * When to switch: a matching rule applies its preset at once; when nothing matches any more, the layout from
     * before goes back after a grace period (a few seconds for an app, so the shade or a quick look elsewhere doesn't
     * flip it; 30 s for a host, so a brief Bluetooth drop doesn't). Remembers what it applied itself, so it never puts
     * back a layout you chose by hand.
     */
    class Switcher(private val appGraceMs: Long = 5_000, private val hostGraceMs: Long = 30_000) {
        sealed class Step {
            object None : Step()
            data class Apply(val preset: String) : Step()
            object Restore : Step()
            /** Ask again after this long (a restore is pending). */
            data class Wait(val ms: Long) : Step()
        }

        /** The preset this switcher put in place, or null. */
        var applied: String? = null; private set
        private var kind: Kind? = null
        private var leftAt = -1L

        fun update(want: Rule?, now: Long): Step {
            if (want != null) {
                leftAt = -1
                if (want.preset == applied) { kind = want.kind; return Step.None }
                applied = want.preset; kind = want.kind
                return Step.Apply(want.preset)
            }
            if (applied == null) return Step.None
            if (leftAt < 0) leftAt = now
            val grace = if (kind == Kind.HOST) hostGraceMs else appGraceMs
            val left = grace - (now - leftAt)
            if (left > 0) return Step.Wait(left)
            applied = null; kind = null; leftAt = -1
            return Step.Restore
        }

        /** The kind of rule behind [applied] (stored with it, so it survives a restart). */
        val appliedKind: Kind? get() = kind

        /**
         * After a restart: the preset this switcher had put in place (stored by the app), so it is still put back once
         * no rule matches.
         */
        fun resume(preset: String?, kind: Kind?) { applied = preset; this.kind = if (preset == null) null else kind ?: Kind.APP; leftAt = -1 }

        /** You picked a preset by hand: it's yours now, and nothing is put back for it. */
        fun forget() { applied = null; kind = null; leftAt = -1 }
    }
}
