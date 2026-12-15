package panko.app.data

import panko.core.SleepScorer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Everything the screens show, computed in one pass. */
data class Screens(
    val today: TodayState? = null,
    val sleep: SleepState? = null,
    val heart: HeartState? = null,
    val activity: ActivityState? = null,
)

/** Everything the Trends sheet draws on: one [panko.core.Trends.Day] per date that has anything, and last month in short. */
data class TrendsState(val today: LocalDate, val byDate: Map<LocalDate, panko.core.Trends.Day>, val month: panko.core.Trends.MonthSummary?,
                       /** Sleep and wake times night by night, for the sleep-timing map ([panko.core.SleepTiming]). */
                       val timing: List<panko.core.SleepTiming.Night> = emptyList())

/** What a pass depends on besides the database. A null date means "follow today". */
data class ScreenInputs(
    val settings: UserSettings,
    val sleepDate: LocalDate? = null,
    val heartDate: LocalDate? = null,
    val activityDate: LocalDate? = null,
    /** Changes when a sync lands: only the days the ring still remembers can have changed. */
    val dataVersion: Long = 0,
    /** Changes when the whole store changes from the app side (a wipe, a restore). */
    val storeVersion: Long = 0,
    val liveSteps: Int? = null,
    val liveMetres: Int? = null,
    val liveKcal: Int? = null,
    val battery: Int? = null,
    val charging: Boolean = false,
)

/**
 * Computes [Screens] from a [HealthStore], keeping scored nights between passes. A sync can only change the days
 * the ring still remembers, so it drops just those; a wipe, a restore or a new sleep need drops everything.
 * Shared by the screens and the widget; one pass at a time.
 */
class ScreenEngine(private val store: HealthStore, val zone: ZoneId) {
    companion object {
        /** The ring keeps a week; one more day covers a night that started the day before. */
        const val SYNCABLE_DAYS = 8L
        /** A year and the year before it, for "this period against the one before". */
        const val TREND_DAYS = 730
    }

    private val nights = HashMap<LocalDate, SleepScorer.Result>()
    private val dips = HashMap<LocalDate, panko.core.NightDip.Night?>()
    private val ups = HashMap<LocalDate, List<panko.core.NightWake.Span>>()
    private var storeKey: Pair<Long, Int>? = null
    private var syncKey: Long? = null
    /** Dates changed from the app side (a night fixed, a tag) since the last pass: only these are dropped. */
    private val touched: MutableSet<LocalDate> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * The Trends sheet keeps its own caches under its own lock, so a cold two-year read never holds up Today or the
     * widget ([compute]). Nights it scores are kept apart from [nights] for the same reason.
     */
    private val trendLock = Any()
    private val trendNights = HashMap<LocalDate, SleepScorer.Result>()
    private val trendDips = HashMap<LocalDate, panko.core.NightDip.Night?>()
    /** Days for the Trends sheet; null = nothing recorded that day. */
    private val trendDays = HashMap<LocalDate, panko.core.Trends.Day?>()
    private var trendStoreKey: Pair<Long, Int>? = null
    private var trendSyncKey: Long? = null
    private val trendTouched: MutableSet<LocalDate> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * A change from the app side that only concerns [dates] (a night's corrections, a tag): the next passes read those
     * days again and keep the rest. Wipes and restores move [ScreenInputs.storeVersion] instead, which drops everything.
     * The night of a date runs from the evening before, and a split can leave a nap on either side, so the days
     * around each one go too.
     */
    fun touch(vararg dates: LocalDate) {
        val all = dates.flatMap { listOf(it.minusDays(1), it, it.plusDays(1)) }
        touched += all; trendTouched += all
    }

    @Synchronized
    fun compute(i: ScreenInputs, nowUtc: Long): Screens {
        val today = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()
        invalidate(i, today)
        val insights = Insights(store, zone, i.settings, nowUtc, nights, dips, ups)
        fun resolve(d: LocalDate?) = d?.takeIf { it < today } ?: today
        return Screens(
            today = insights.todayState(i.liveSteps, i.liveMetres, i.liveKcal),
            sleep = insights.sleepState(resolve(i.sleepDate)),
            heart = insights.heartState(resolve(i.heartDate), i.battery, i.charging),
            activity = insights.activityState(resolve(i.activityDate), i.liveSteps, i.liveMetres, i.liveKcal),
        )
    }

    private fun invalidate(i: ScreenInputs, today: LocalDate) {
        val key = i.storeVersion to i.settings.sleepNeedMin
        if (key != storeKey) { nights.clear(); dips.clear(); ups.clear(); touched.clear(); storeKey = key; syncKey = i.dataVersion }
        if (i.dataVersion != syncKey) {
            nights.keys.removeAll { it >= today.minusDays(SYNCABLE_DAYS) }; dips.keys.removeAll { it >= today.minusDays(SYNCABLE_DAYS) }; ups.keys.removeAll { it >= today.minusDays(SYNCABLE_DAYS) }
            syncKey = i.dataVersion
        }
        drain(touched) { d -> nights.remove(d); dips.remove(d); ups.remove(d) }
    }

    private fun invalidateTrends(i: ScreenInputs, today: LocalDate) {
        val key = i.storeVersion to i.settings.sleepNeedMin
        if (key != trendStoreKey) { trendNights.clear(); trendDips.clear(); trendDays.clear(); trendTouched.clear(); trendStoreKey = key; trendSyncKey = i.dataVersion }
        if (i.dataVersion != trendSyncKey) {
            val from = today.minusDays(SYNCABLE_DAYS)
            trendNights.keys.removeAll { it >= from }; trendDips.keys.removeAll { it >= from }; trendDays.keys.removeAll { it >= from }
            trendSyncKey = i.dataVersion
        }
        drain(trendTouched) { d -> trendNights.remove(d); trendDips.remove(d); trendDays.remove(d) }
    }

    private inline fun drain(set: MutableSet<LocalDate>, drop: (LocalDate) -> Unit) {
        val it = set.iterator()
        while (it.hasNext()) { drop(it.next()); it.remove() }
    }

    /**
     * The Trends sheet: two years of days (a year and the year before it), read once and kept; afterwards only the
     * days a sync can change are read again. Today is never kept. Holds only its own lock, not [compute]'s.
     */
    fun trends(i: ScreenInputs, nowUtc: Long): TrendsState = synchronized(trendLock) {
        val today = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()
        invalidateTrends(i, today)
        val insights = Insights(store, zone, i.settings, nowUtc, trendNights, trendDips)
        val byDate = HashMap<LocalDate, panko.core.Trends.Day>()
        for (d in 0 until TREND_DAYS) {
            val date = today.minusDays(d.toLong())
            val day = if (date != today && trendDays.containsKey(date)) trendDays[date] else insights.trendDay(date).also { if (date != today) trendDays[date] = it }
            if (day != null) byDate[date] = day
        }
        val timing = byDate.values.mapNotNull { d -> val on = d.onsetUtc; val off = d.wakeUtc; if (on != null && off != null) panko.core.SleepTiming.night(d.date, on, off, zone) else null }
        TrendsState(today, byDate, insights.monthSummary(byDate), timing.sortedBy { it.date })
    }

    /**
     * Ready's tuning from the "How do you feel?" answers ([Insights.fitReadiness]), over the scored nights kept here:
     * a fit looks at up to 90 mornings and would otherwise score every night of them again.
     */
    @Synchronized
    fun fitReadiness(settings: UserSettings, nowUtc: Long): panko.core.ReadinessTuning.Tuning? =
        Insights(store, zone, settings, nowUtc, nights, dips, ups).fitReadiness()

    /** "Why did this change?" for Ready ([sleep] false) or the sleep score of the morning [date]. */
    @Synchronized
    fun why(i: ScreenInputs, nowUtc: Long, date: LocalDate, sleep: Boolean): panko.core.ScoreExplain.Explained? {
        val today = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()
        invalidate(i, today)
        val insights = Insights(store, zone, i.settings, nowUtc, nights, dips, ups)
        return if (sleep) insights.explainSleep(date) else insights.explainReady(date)
    }

    /** Nights currently cached, for tests. */
    val cachedNights: Int get() = nights.size
}
