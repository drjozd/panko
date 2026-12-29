package panko.core

/**
 * Notices a ring that keeps losing its link and getting it straight back.
 *
 * A ring left in another room drops once and stays away; that is range, and it says nothing about the ring. A ring
 * that drops and is back within [QUICK_S] seconds was in reach the whole time. Healthy rings do that about once every
 * two or three connected hours; a ring with a weak radio has been seen doing it 12 to 33 times an hour. [MANY] quick
 * returns inside [WINDOW_S] sits well clear of the first and is reached by the second in under an hour.
 *
 * Times are UTC seconds. Only drops the wearer didn't ask for belong here: not a disconnect from the app, a ring
 * update, or Bluetooth being switched off.
 */
class LinkDrops(quick: List<Long> = emptyList()) {
    private val quick = ArrayDeque(quick.sorted().takeLast(KEEP))
    private var lostAt: Long? = null

    /** The link to a connected ring was lost at [nowUtc] without anyone asking for it. */
    fun onLost(nowUtc: Long) { lostAt = nowUtc }

    /** The ring is connected again at [nowUtc]. Returns true if that counted as a quick return. */
    fun onBack(nowUtc: Long): Boolean {
        val lost = lostAt ?: return false
        lostAt = null
        if (nowUtc - lost !in 0..QUICK_S) return false
        quick.addLast(nowUtc)
        while (quick.size > KEEP) quick.removeFirst()
        return true
    }

    /** The loss in progress was asked for after all (the app closed the link, Bluetooth went off): don't count it. */
    fun forgetLoss() { lostAt = null }

    /** Quick returns in the [WINDOW_S] before [nowUtc]. */
    fun recent(nowUtc: Long): Int = quick.count { it in (nowUtc - WINDOW_S)..nowUtc }

    /** This ring drops far more often than a healthy one does. */
    fun often(nowUtc: Long): Boolean = recent(nowUtc) >= MANY

    fun clear() { quick.clear(); lostAt = null }

    fun encode(): String = quick.joinToString(",")

    companion object {
        /** A return within this many seconds means the ring never left reach. */
        const val QUICK_S = 120L
        const val WINDOW_S = 6 * 3600L
        /** A healthy ring manages 2 or 3 in the window; the worst healthy day on record would give 5. */
        const val MANY = 10
        private const val KEEP = 40

        fun decode(s: String?): LinkDrops =
            LinkDrops(s.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() })
    }
}
