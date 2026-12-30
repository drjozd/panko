package panko.app.data

import panko.core.ActivityAnalysis
import panko.core.BatteryModel
import panko.core.BodySignals
import panko.core.BodyTemperature
import panko.core.ManualReading
import panko.core.RingAgreement
import panko.core.CardioFitness
import panko.core.HrvTension
import panko.core.MorningNote
import panko.core.NightVitals
import panko.core.RestMode
import panko.core.RestWindow
import panko.core.SleepLatency
import panko.core.StepGoal
import panko.core.DayTension
import panko.core.HeartFilter
import panko.core.HeartZones
import panko.core.Discoveries
import panko.core.Naps
import panko.core.NightSummary
import panko.core.Readiness
import panko.core.SleepHabits
import panko.core.SleepScorer
import panko.core.UsualRange
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import panko.core.Stats

/**
 * Turns what's in a [HealthStore] into screen state. Pure Kotlin over the store, so the same code runs on the phone,
 * in demo mode and in the screenshot tests.
 *
 * Nights are expensive to score, so they're kept in [nightCache] across refreshes; the caller clears it when new
 * history arrives. Today's night is never cached (it can still change).
 */
class Insights(
    store: HealthStore,
    private val zone: ZoneId,
    private val settings: UserSettings,
    private val nowUtc: Long,
    private val nightCache: MutableMap<LocalDate, SleepScorer.Result> = HashMap(),
    /** Night heart-rate dips of settled nights, kept across refreshes like [nightCache]. */
    private val dipCache: MutableMap<LocalDate, panko.core.NightDip.Night?> = HashMap(),
    /** Times up in the night ([upSpans]) of settled nights, kept across refreshes like [nightCache]. */
    private val upCache: MutableMap<LocalDate, List<panko.core.NightWake.Span>> = HashMap(),
) {
    /** Everything below reads through this: nothing from when the ring lay off the finger. */
    private val store: HealthStore = if (store is WornStore) store else WornStore(store)

    val today: LocalDate = Instant.ofEpochSecond(nowUtc).atZone(zone).toLocalDate()

    private fun dayStart(d: LocalDate) = d.atStartOfDay(zone).toEpochSecond()

    // ---- nights ----------------------------------------------------------------------------

    fun night(date: LocalDate): SleepScorer.Result {
        nightCache[date]?.let { return it }
        val from = date.minusDays(1).atTime(17, 0).atZone(zone).toEpochSecond()
        val to = date.atTime(15, 0).atZone(zone).toEpochSecond()
        val input = SleepScorer.Input(
            steps = store.minutes(MinuteKind.STEPS, from, to),
            sleepCodes = store.minutes(MinuteKind.SLEEP_CODE, from, to),
            heartRate = store.minutes(MinuteKind.HEART_RATE, from, to),
            motion = store.minutes(MinuteKind.MOTION, from, to),
            stepsKnownUntilUtc = store.historyCompleteUtc,
            needMin = settings.sleepNeedMin,
        )
        val detected = SleepScorer.score(date, zone, input)
        // your corrections (Sleep › Fix this night) replace the detected times, for the score and everything built on it
        val edits = try { store.nightEdits(date) } catch (_: Exception) { emptyList() }
        val correction = panko.core.NightEdits.apply(detected.nightOrNull?.let { it.onsetUtc to it.wakeUtc }, edits)
        val r = confirmedWake(if (correction == null) detected else SleepScorer.score(date, zone, input.copy(correction = correction)))
        // a night is settled once its window has closed and been synced
        if (to < store.historyCompleteUtc) nightCache[date] = r
        return r
    }

    /**
     * The smart alarm's dismiss time, when it falls in this night (or up to 2 hours after the estimated wake): noted
     * with the night, so the details say when you actually got up. The score itself is left as it is.
     */
    private fun confirmedWake(r: SleepScorer.Result): SleepScorer.Result {
        if (r !is SleepScorer.Result.Scored) return r
        val n = r.night
        val w = try { store.readings(ReadingKind.WAKE_CONFIRMED, n.onsetUtc, n.wakeUtc + 2 * 3600, 5).maxByOrNull { it.utc } } catch (_: Exception) { null } ?: return r
        val at = java.time.Instant.ofEpochSecond(w.utc).atZone(zone).toLocalTime().withSecond(0).withNano(0)
        return SleepScorer.Result.Scored(n.copy(notes = n.notes + "Woken by the smart alarm, dismissed at $at."))
    }

    private val summaries = HashMap<LocalDate, NightSummary?>()

    /** [HashMap.getOrPut] computes a null again on every call; this remembers it. */
    private inline fun <K, V> HashMap<K, V?>.cached(key: K, compute: () -> V?): V? =
        if (containsKey(key)) this[key] else compute().also { this[key] = it }

    fun summary(date: LocalDate): NightSummary? = summaries.cached(date) {
        night(date).nightOrNull?.let { n ->
            val hr = store.minutes(MinuteKind.HEART_RATE, n.onsetUtc, n.wakeUtc)
            // with the times you were up: a median over an hour rides over them, and leaving them out would look like an unworn ring
            curves[date] = panko.core.DayShape.curve(n.onsetUtc, n.wakeUtc, hr)
            NightSummary.of(n, panko.core.NightWake.clean(hr, upSpans(date)), nightVitals(date))
        }
    }

    /** The heart through each night in [summaries], for the ring's shape: from the same readings, so they're read once. */
    private val curves = HashMap<LocalDate, List<Double?>>()

    /** What [today] has made of the ring so far ([panko.core.DayShape]). */
    private fun dayShape(activity: ActivityCard): panko.core.DayShape.Shape {
        summary(today)
        val n = night(today).nightOrNull
        val before = (1L..30L).mapNotNull { d -> today.minusDays(d).let { summary(it); curves[it] } }
        val (heart, delta) = curves[today]?.let { panko.core.DayShape.heart(it, before) } ?: (panko.core.DayShape.none to null)
        val now = Instant.ofEpochSecond(nowUtc).atZone(zone)
        return panko.core.DayShape.Shape(n?.let { panko.core.DayShape.sleep(it.asleepMin, settings.sleepNeedMin, it.stages) } ?: panko.core.DayShape.none, heart,
            panko.core.DayShape.steps(activity.steps, activity.goal.takeUnless { activity.resting }, activity.hourly, now.hour + now.minute / 60f), delta)
    }

    /**
     * When you were up in the night ending on [date] ([panko.core.NightWake]): readings in and just after these are
     * left out of the night's variability, resting heart rate and dip. Empty on a still night.
     */
    fun upSpans(date: LocalDate): List<panko.core.NightWake.Span> {
        upCache[date]?.let { return it }
        passUps[date]?.let { return it }
        val r = night(date).nightOrNull?.let { n ->
            panko.core.NightWake.spans(n.onsetUtc, n.wakeUtc, store.minutes(MinuteKind.STEPS, n.onsetUtc, n.wakeUtc), store.minutes(MinuteKind.MOTION, n.onsetUtc, n.wakeUtc))
        } ?: emptyList()
        // settled with its night (see [night]); an unsettled night is only kept for this pass
        if (nightCache.containsKey(date)) upCache[date] = r else passUps[date] = r
        return r
    }

    private val passUps = HashMap<LocalDate, List<panko.core.NightWake.Span>>()

    // ---- rest windows (Panko firmware 1.209+) ------------------------------------------------

    /** How far back the rest windows are read in one go: enough for every baseline a screen draws on. */
    private val restFrom = dayStart(today.minusDays(92))

    /** Every rest window of the last three months, read once (six queries) however many nights ask. */
    private val recentRest: List<RestWindow> by lazy { loadRestWindows(restFrom, nowUtc + 60) }

    /** The ring's rest windows that ended in [from, to), oldest first. */
    private fun restWindows(from: Long, to: Long): List<RestWindow> =
        if (from >= restFrom) recentRest.filter { it.endUtc >= from && it.endUtc < to } else loadRestWindows(from, to)

    private fun loadRestWindows(from: Long, to: Long): List<RestWindow> {
        val all = store.minutes(MinuteKind.REST_WINDOW, from, to)
        if (all.isEmpty()) return emptyList()
        val hrv = store.minutes(MinuteKind.REST_HRV, from, to); val bpm = store.minutes(MinuteKind.REST_HEART_RATE, from, to)
        val breaths = store.minutes(MinuteKind.BREATHS_X4, from, to); val odd = store.minutes(MinuteKind.IRREGULAR_PCT, from, to)
        val oxygen = store.minutes(MinuteKind.OXYGEN, from, to)
        return all.entries.sortedBy { it.key }.map { (t, flags) ->
            val perMin = breaths[t]?.let { it / 4.0 }
            val steady = flags and 1 != 0 && !panko.core.OffFinger.implausibleWindow(bpm[t], perMin)
            RestWindow(t, steady, hrv[t], bpm[t], perMin, odd[t], oxygen[t])
        }
    }

    private val vitals = HashMap<LocalDate, NightVitals.Night?>()

    fun nightVitals(date: LocalDate): NightVitals.Night? = vitals.cached(date) {
        night(date).nightOrNull?.let { n -> NightVitals.of(panko.core.NightWake.cleanWindows(restWindows(n.onsetUtc, n.wakeUtc + 60), upSpans(date)), n.onsetUtc, n.wakeUtc) }
    }

    /** Scored nights among the [days] mornings ending on [end] (inclusive). */
    fun summaries(end: LocalDate, days: Int): List<NightSummary> = (0 until days).mapNotNull { summary(end.minusDays(it.toLong())) }

    // ---- today -----------------------------------------------------------------------------

    fun todayState(liveSteps: Int?, liveMetres: Int?, liveKcal: Int?): TodayState {
        val nights = summaries(today, 31)
        val activity = activityCard(today, liveSteps, liveMetres, liveKcal)
        val ready = readyCard()
        val sleep = when (val r = night(today)) {
            is SleepScorer.Result.Scored -> SleepCard.Night(Score.sleep(r.night.score), r.night.asleepMin, r.night.onsetUtc, r.night.wakeUtc, r.night.stages, settings.sleepNeedMin)
            is SleepScorer.Result.Rejected -> SleepCard.None(r.reason.message)
        }
        val tags = store.tags(today, today)
        val recentTagNames = store.tags(today.minusDays(30), today).groupingBy { it.name }.eachCount()
            .entries.sortedByDescending { it.value }.map { it.key }
        val suggestions = (recentTagNames + DEFAULT_TAGS).distinct().filter { n -> tags.none { it.name == n } }
            // drinks have their own buttons
            .filter { panko.core.Caffeine.Drink.byLabel(it) == null && it != panko.core.ScreenTime.LATE_TAG }.take(8)
        val bedtime = bedtimeFor(nights, today)
        val steps = store.minutes(MinuteKind.STEPS, dayStart(today), nowUtc)
        val hr = store.minutes(MinuteKind.HEART_RATE, dayStart(today), nowUtc)
        // one thing to do today fills the insight line when there's no stronger sentence for it (it holds two lines)
        val advice = try { dailyAdvice(activity) } catch (_: Exception) { null }
        return TodayState(today, ready, sleep, activity, heartCard(nights), insight(ready, nights, bodySignals(today)) ?: advice?.line, bedtime, tags, suggestions,
            Naps.find(today, zone, steps, hr, store.minutes(MinuteKind.MOTION, dayStart(today), nowUtc), napFromH, napToH), restCard(), advice,
            panko.core.ReadinessTuning.Tuning.decode(settings.readinessTuning), dayShape(activity))
    }

    /** Ready tuned to how you feel ([panko.core.ReadinessTuning]); null = plain Ready. */
    val tuning: panko.core.ReadinessTuning.Tuning? = panko.core.ReadinessTuning.Tuning.decode(settings.readinessTuning)?.takeIf { it.changed }

    /** Ready for the morning of [date], tuned to how you feel once that's been learnt; null without a night ending on it. */
    fun readiness(date: LocalDate): Readiness.Result? = rawReadiness(date)?.let { r -> tuning?.apply(r) ?: r }

    private val rawReady = HashMap<LocalDate, Readiness.Result?>()

    /** Ready as [Readiness] works it out, before any tuning. */
    fun rawReadiness(date: LocalDate): Readiness.Result? = rawReady.cached(date) {
        val active = (1L..15L).associate { d ->
            val day = date.minusDays(d)
            day to store.minutes(MinuteKind.STEPS, dayStart(day), dayStart(day.plusDays(1))).count { it.value >= ActivityAnalysis.WALK_CADENCE }
        }.filterValues { it > 0 }
        Readiness.compute(date, zone, summaries(date, 31), active, settings.sleepNeedMin)
    }

    private fun readyCard(): ReadyCard {
        val r = readiness(today) ?: return ReadyCard.Unavailable("Needs last night's sleep")
        return if (r.calibrating) ReadyCard.Calibrating(Score.ready(r.score), Readiness.MIN_BASELINE_NIGHTS - r.baselineNights)
        else ReadyCard.Ready(Score.ready(r.score), r)
    }

    /** Rest mode for Today: running, or suggested by this morning's body signals. */
    private fun restCard(): RestCard? {
        val signals = bodySignals(today)
        val advice = RestMode.advice(settings.restMode, signals, bodySignals(today.minusDays(1)))
        if (!settings.restMode && advice != RestMode.Advice.SUGGEST_START) return null
        val reasons = signals?.raised.orEmpty().joinToString("; ") { "${it.kind.label.lowercase()} ${it.detail}" }.ifEmpty { null }
        return RestCard(settings.restMode, advice, reasons)
    }

    /** The morning's one notification, when last night's signals are strong either way. */
    fun morningNote(): MorningNote.Note? = MorningNote.of(bodySignals(today), readiness(today))

    /** The morning brief ([panko.core.MorningBrief]) for last night; null before it's in. */
    fun morningBrief(): panko.core.MorningBrief.Brief? {
        val n = summary(today) ?: return null
        val r = readiness(today)
        val hrv = try { hrvStatus(today) } catch (_: Exception) { null }
        val usualHrv = hrv?.band?.usual ?: Stats.mean((1L..14L).mapNotNull { summary(today.minusDays(it))?.hrvMs?.toDouble() }.takeIf { it.size >= 5 } ?: emptyList())
        val usualHr = r?.baselineHr ?: Stats.mean((1L..14L).mapNotNull { summary(today.minusDays(it))?.restingHr?.toDouble() }.takeIf { it.size >= 5 } ?: emptyList())
        val coffee = try { caffeine() } catch (_: Exception) { null }
        val cutoff = coffee?.plan?.cutoffUtc?.let { SleepHabits.minuteOfDay(it, zone) }
        return panko.core.MorningBrief.compose(panko.core.MorningBrief.Input(
            sleepScore = n.score, asleepMin = n.asleepMin, ready = r?.score, readyLearning = r?.calibrating == true,
            lowestHr = n.restingHr, usualLowestHr = usualHr, hrvMs = n.hrvMs, usualHrvMs = usualHrv,
            hrvStatus = hrv?.status, caffeineCutoffMin = cutoff, caffeineFull = coffee?.plan?.overAlready == true,
            note = morningNote(), advice = try { dailyAdvice()?.line } catch (_: Exception) { null }))
    }

    // ---- how do you feel? ([panko.core.ReadinessTuning]) ---------------------------------------------

    /** Your answers since the last reset, one per morning (the latest that day counts). */
    fun feelAnswers(): Map<LocalDate, Int> =
        store.readings(ReadingKind.FEEL, maxOf(settings.tuneResetUtc + 1, nowUtc - 200 * 86_400L), nowUtc + 60, 1000)
            .sortedBy { it.utc }.associate { Instant.ofEpochSecond(it.utc).atZone(zone).toLocalDate() to it.v1.coerceIn(1, 5) }

    /** The tuning from your answers and plain Ready on those mornings; null with too few answers. */
    fun fitReadiness(): panko.core.ReadinessTuning.Tuning? {
        val samples = feelAnswers().entries.sortedBy { it.key }.takeLast(panko.core.ReadinessTuning.MAX_ANSWERS).mapNotNull { (d, feel) ->
            rawReadiness(d)?.takeUnless { it.calibrating }?.let { r -> panko.core.ReadinessTuning.Sample(d, r.contributors.associate { it.part to it.value }, feel) }
        }
        return panko.core.ReadinessTuning.fit(samples)
    }

    /** The check-in row: today's answer, how many count, and the tuning in use. */
    fun feelState(): FeelState {
        val answers = feelAnswers()
        return FeelState(answers[today], answers.size, panko.core.ReadinessTuning.Tuning.decode(settings.readinessTuning))
    }

    // ---- why did this change? ([panko.core.ScoreExplain]) -----------------------------------------

    /** Ready on [date] part by part, against the morning before and the six before that; null without a score. */
    fun explainReady(date: LocalDate): panko.core.ScoreExplain.Explained? {
        fun day(d: LocalDate) = readiness(d)?.let { r ->
            panko.core.ScoreExplain.Day(r.score, r.contributors.map { panko.core.ScoreExplain.Part(it.part.label, it.value, tuning?.weight(it.part) ?: it.part.weight) })
        }
        val t = day(date) ?: return null
        return panko.core.ScoreExplain.explain(t, day(date.minusDays(1)), (2L..7L).mapNotNull { day(date.minusDays(it)) })
    }

    /** The sleep score of the night ending on [date] part by part, against the night before and the six before that. */
    fun explainSleep(date: LocalDate): panko.core.ScoreExplain.Explained? {
        fun day(d: LocalDate) = night(d).nightOrNull?.let { n ->
            panko.core.ScoreExplain.Day(n.score, n.contributors.map { (k, v) -> panko.core.ScoreExplain.Part(k, v, if (k == "Total sleep") 0.40 else 0.15) })
        }
        val t = day(date) ?: return null
        return panko.core.ScoreExplain.explain(t, day(date.minusDays(1)), (2L..7L).mapNotNull { day(date.minusDays(it)) })
    }

    // ---- the step goal -------------------------------------------------------------------------

    private fun daySteps(d: LocalDate): Int = maxOf(store.dailyTotals(d)?.steps ?: 0,
        store.minutes(MinuteKind.STEPS, dayStart(d), dayStart(d.plusDays(1))).values.sum())

    private val goals = HashMap<LocalDate, StepGoal.Goal>()

    /** The step goal for [date]: your own, or one that follows your usual days and that morning's Ready. */
    fun stepGoal(date: LocalDate): StepGoal.Goal = goals.getOrPut(date) {
        if (!settings.adaptiveGoal) StepGoal.Goal(settings.stepGoal, null, StepGoal.Why.FIXED)
        else StepGoal.adaptive((1L..14L).map { daySteps(date.minusDays(it)) }, readiness(date)?.takeUnless { it.calibrating }?.score, settings.stepGoal)
    }

    /** The single most useful sentence for this morning, or null if there's nothing worth saying. */
    private fun insight(ready: ReadyCard, nights: List<NightSummary>, signals: BodySignals.Result?): String? {
        val debt = SleepHabits.debtMin(nights, today, settings.sleepNeedMin)
        val r = (ready as? ReadyCard.Ready)?.result
        val rhr = r?.restingHr; val base = r?.baselineHr
        val raised = signals?.raised.orEmpty().joinToString("; ") { "${it.kind.label.lowercase()} ${it.detail}" }
        return when {
            ready is ReadyCard.Calibrating ->
                "Panko is learning what's normal for you. ${ready.nightsToGo} more ${if (ready.nightsToGo == 1) "night" else "nights"} with the ring on and Ready becomes personal."
            signals?.level == BodySignals.Level.MAJOR ->
                "Strong signs of strain overnight: $raised. A cold coming on, a hard day, alcohol or a hot night can all do this. An easier day won't hurt."
            signals?.level == BodySignals.Level.MINOR ->
                "Minor signs of strain overnight: $raised. Often a late night, alcohol or the start of a cold."
            rhr != null && base != null && rhr - base >= 4 ->
                "Resting heart rate is ${(rhr - base).toInt()} bpm above your usual. That often comes with a short night, alcohol or a cold: a lighter day may help."
            debt != null && debt >= 120 ->
                "You owe about ${SleepScorer.formatDuration(debt)} of sleep this week. An earlier night pays it back faster than a lie-in."
            rhr != null && base != null && rhr <= base && (r.contributors.firstOrNull { it.part == Readiness.Part.SLEEP }?.value ?: 0) >= 75 ->
                "Resting heart rate at or below your usual after a good night. A good day to push."
            else -> null
        }
    }

    private fun activityCard(date: LocalDate, liveSteps: Int?, liveMetres: Int?, liveKcal: Int?): ActivityCard {
        val minutes = store.minutes(MinuteKind.STEPS, dayStart(date), dayStart(date.plusDays(1)))
        val day = ActivityAnalysis.day(date, zone, minutes, nowUtc, dayStartH, dayEndH)
        val totals = store.dailyTotals(date)
        val steps = maxOf(day.steps, totals?.steps ?: 0, if (date == today) liveSteps ?: 0 else 0)
        val metres = maxOf(totals?.metres ?: 0, if (date == today) liveMetres ?: 0 else 0)
        val kcal = maxOf(totals?.kcal ?: 0, if (date == today) liveKcal ?: 0 else 0)
        val withSteps = day.copy(steps = steps)
        val goal = stepGoal(date)
        val score = ActivityAnalysis.score(withSteps, goal.steps, minuteHistory = minutes.isNotEmpty())
        val hour = if (date == today) Instant.ofEpochSecond(nowUtc).atZone(zone).hour else 23
        return ActivityCard(Score.activity(score.score), steps, goal.steps, metres / 1000.0, kcal, day.activeMin,
            if (minutes.isEmpty()) null else day.hourly, hour, goal.why, settings.restMode && date == today)
    }

    private fun heartCard(nights: List<NightSummary>): HeartCard {
        val day = heartDay(this.today)
        val today = store.minutes(MinuteKind.HEART_RATE, dayStart(this.today), nowUtc + 60).entries.map { it.key to it.value }
        val spots = store.readings(ReadingKind.HEART_RATE_SPOT, dayStart(this.today), nowUtc + 60).map { it.v1 }
        val spot = store.latest(ReadingKind.HEART_RATE_SPOT)
        val latest = listOfNotNull(today.maxByOrNull { it.first }, spot?.let { it.utc to it.v1 }).maxByOrNull { it.first }
        val spo2 = store.latest(ReadingKind.SPO2)
        val resting = nights.firstOrNull { it.date == this.today }?.restingHr
        val range = UsualRange.of(nights.filter { it.date < this.today }.mapNotNull { it.restingHr?.toDouble() })
        return HeartCard(latest?.second, latest?.first, resting, range,
            (day.shown.map { it.second } + spots).minOrNull(), (day.shown.map { it.second } + spots).maxOrNull(), spo2?.v1, spo2?.utc)
    }

    // ---- sleep -------------------------------------------------------------------------------

    fun sleepState(date: LocalDate): SleepState {
        val result = night(date)
        val detail = result.nightOrNull?.let { n ->
            val hr = store.minutes(MinuteKind.HEART_RATE, n.onsetUtc, n.wakeUtc).entries.sortedBy { it.key }
                .map { ((it.key - n.onsetUtc) / 60).toInt() to it.value }
            val before = (1L..28L).mapNotNull { summary(date.minusDays(it)) }
            val hrv = before.mapNotNull { it.hrvMs?.toDouble() }.takeIf { it.size >= BodySignals.MIN_VITALS_NIGHTS }
            val breaths = before.mapNotNull { it.breaths }.takeIf { it.size >= BodySignals.MIN_VITALS_NIGHTS }
            NightDetail(Score.sleep(n.score), n, hr, summary(date)?.restingHr, nightVitals(date),
                hrv?.let { Stats.median(it)!!.roundToInt() }, breaths?.let { Math.round(Stats.median(it)!! * 10) / 10.0 },
                SleepLatency.minutes(n.onsetUtc, n.wakeUtc, store.minutes(MinuteKind.STEPS, n.onsetUtc - SleepLatency.LOOK_BACK_S, n.onsetUtc),
                    store.minutes(MinuteKind.HEART_RATE, n.onsetUtc - SleepLatency.LOOK_BACK_S, n.wakeUtc)),
                upSpans(date).map { ((it.startUtc - n.onsetUtc) / 60).toInt() to ((it.endUtc - n.onsetUtc) / 60).toInt() })
        }
        val week = (6 downTo 0).map { d -> val day = date.minusDays(d.toLong()); val s = summary(day); NightBar(day, s?.asleepMin, s?.score) }
        val nights = summaries(date, 31)
        val tags = store.tags(date.minusDays(60), date).groupBy { it.day }.mapValues { e -> e.value.map { it.name }.toSet() }
        return SleepState(date, detail, (result as? SleepScorer.Result.Rejected)?.reason, week, settings.sleepNeedMin,
            SleepHabits.debt(nights, date, settings.sleepNeedMin), SleepHabits.regularity(nights, date, zone),
            bedtimeFor(nights, date),
            Discoveries.find(tags, summaries(date, 61).map { it.copy(dipPct = nightDip(it.date)?.dipPct) }).take(4),
            SleepHabits.bodyClock(summaries(date, 60), date, zone), caffeine = if (date == today) caffeine() else null,
            screen = screenWeek(date), fix = nightFix(date, result),
            bank = sleepBank(date), bankPlan = bankPlan(date), payback = paybackPlan(date))
    }

    // ---- one thing to do today ([panko.core.DailyAdvice]) ----------------------------------------

    private val advice = HashMap<LocalDate, panko.core.DailyAdvice.Advice?>()

    /**
     * Today's single suggestion, from everything below; [activity] saves reading today's steps twice. Worked out once
     * per pass (this object) and day: Today and the morning brief share it.
     */
    fun dailyAdvice(activity: ActivityCard? = null): panko.core.DailyAdvice.Advice? = advice.cached(today) { computeAdvice(activity) }

    private fun computeAdvice(activity: ActivityCard?): panko.core.DailyAdvice.Advice? {
        val n = summary(today)
        val nights = summaries(today, 31)
        val r = readiness(today)
        val signals = bodySignals(today)
        val strain = when (signals?.level) { BodySignals.Level.MAJOR -> 2; BodySignals.Level.MINOR -> 1; else -> 0 }
        val bank = sleepBank(today)
        val plan = bankPlan(today)
        val bed = bedtimeFor(nights, today)
        val coffee = try { caffeine() } catch (_: Exception) { null }
        val energy = try { energy() } catch (_: Exception) { null }
        val dips = (0L..6L).mapNotNull { nightDip(today.minusDays(it)) }
        val tagsToday = store.tags(today, today).map { it.name }.toSet()
        val worse = if (tagsToday.isEmpty()) emptyMap() else {
            val tags = store.tags(today.minusDays(60), today).groupBy { it.day }.mapValues { e -> e.value.map { it.name }.toSet() }
            Discoveries.find(tags, summaries(today, 61)).filter { it.tag in tagsToday && !it.better }
                .groupBy { it.tag }.mapValues { (_, fs) -> fs.maxBy { kotlin.math.abs(it.t) }.summary }
        }
        val steps = activity?.steps ?: daySteps(today)
        fun minute(utc: Long?) = utc?.let { SleepHabits.minuteOfDay(it, zone) }
        fun todays(utc: Long?) = utc?.takeIf { Instant.ofEpochSecond(it).atZone(zone).toLocalDate() == today }
        return panko.core.DailyAdvice.pick(panko.core.DailyAdvice.Input(
            nowMin = SleepHabits.minuteOfDay(nowUtc, zone), hasNight = n != null,
            ready = r?.score, readyLearning = r?.calibrating == true,
            sleepScore = n?.score, asleepMin = n?.asleepMin, needMin = settings.sleepNeedMin,
            strain = strain, restMode = settings.restMode,
            tempAboveUsualC = try { temperatureDay(today)?.deviation } catch (_: Exception) { null },
            restingHrAboveUsual = r?.restingHr?.let { hr -> r?.baselineHr?.let { hr - it } },
            hrvStatus = try { hrvStatus(today)?.status } catch (_: Exception) { null },
            debtMin = SleepHabits.debtMin(nights, today, settings.sleepNeedMin), bankMin = bank?.minutes,
            bankExtraMin = plan?.extraMin ?: 0,
            bankFor = plan?.until?.dayOfWeek?.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()),
            bedtimeMin = bed?.startMin, usualWakeMin = bed?.typicalWakeMin,
            regularity = SleepHabits.regularity(nights, today, zone)?.score,
            nightDipFlagged = panko.core.NightDip.trend(today, dips).flagged,
            caffeineCutoffMin = minute(coffee?.plan?.cutoffUtc?.let(::todays)), caffeineFull = coffee?.plan?.overAlready == true,
            lateScreenNights = screenWeek(today)?.nights?.count { it?.late == true } ?: 0,
            lateStreakNights = panko.core.SleepTiming.currentLateStreak(nights.map { panko.core.SleepTiming.night(it.date, it.onsetUtc, it.wakeUtc, zone) }, today),
            energyDipMin = minute(todays(energy?.prediction?.dipUtc)), windDownMin = minute(energy?.prediction?.windDownUtc),
            steps = steps, stepGoal = stepGoal(today).steps.takeUnless { settings.restMode },
            worseAfterTags = worse,
        ))
    }

    // ---- long-range trends -------------------------------------------------------------------------

    /**
     * One day for [panko.core.Trends]: the night ending that morning and the day's steps. Days with no step record at
     * all around them are skipped before any night is scored, so a year with months of nothing stays cheap.
     */
    fun trendDay(date: LocalDate): panko.core.Trends.Day? {
        val from = dayStart(date.minusDays(1)) + 18 * 3600L
        val totals = store.dailyTotals(date)
        val stepMinutes = store.minutes(MinuteKind.STEPS, from, dayStart(date.plusDays(1)))
        if (totals == null && stepMinutes.isEmpty()) return null
        val n = summary(date)
        val steps = maxOf(totals?.steps ?: 0, stepMinutes.filterKeys { it >= dayStart(date) }.values.sum())
        return panko.core.Trends.Day(date, n?.score, n?.asleepMin, n?.restingHr, n?.hrvMs, steps.takeIf { it > 0 },
            if (n != null) nightTemperature(date) else null, n?.onsetUtc, n?.wakeUtc)
    }

    /** The last full month in short, with tags that went with different nights in it ([Discoveries]). */
    fun monthSummary(byDate: Map<LocalDate, panko.core.Trends.Day>): panko.core.Trends.MonthSummary? {
        val month = java.time.YearMonth.from(today).minusMonths(1)
        val first = month.atDay(1); val last = month.atEndOfMonth()
        val tags = store.tags(first.minusDays(1), last).groupBy { it.day }.mapValues { e -> e.value.map { it.name }.toSet() }
        val nights = (0..last.dayOfMonth - 1).mapNotNull { summary(first.plusDays(it.toLong())) }
        return panko.core.Trends.monthSummary(byDate, month, Discoveries.find(tags, nights))
    }

    // ---- sleep bank ------------------------------------------------------------------------------

    /** The signed balance over the last two weeks ([panko.core.SleepBank]); four weeks read so the sparkline has history. */
    fun sleepBank(date: LocalDate): panko.core.SleepBank.Balance? = panko.core.SleepBank.balance(summaries(date, 28), date, settings.sleepNeedMin)

    /** Banking ahead of the day set in Sleep › Details, while it's still ahead. */
    fun bankPlan(date: LocalDate): panko.core.SleepBank.Plan? {
        if (settings.bankUntilDay <= 0) return null
        return panko.core.SleepBank.plan(sleepBank(date)?.minutes, date, LocalDate.ofEpochDay(settings.bankUntilDay))
    }

    /** The bedtime window for the evening after [date]'s night, moved earlier while you pay back debt or bank ahead. */
    private fun bedtimeFor(nights: List<NightSummary>, date: LocalDate): SleepHabits.BedtimeWindow? =
        SleepHabits.bedtimeWindow(nights, date, zone, settings.sleepNeedMin)
            ?.let { w -> panko.core.PaybackPlan.shift(w, paybackPlan(date, w)) }?.let { panko.core.SleepBank.shift(it, bankPlan(date)) }

    /** Tonight's bedtime window (the evening after [date]'s night), as Today shows it. For the wind-down nudge. */
    fun bedtimeWindow(date: LocalDate): SleepHabits.BedtimeWindow? = bedtimeFor(summaries(date, 31), date)

    private val paybacks = HashMap<LocalDate, panko.core.PaybackPlan.Plan?>()

    /** Paying back what the sleep bank owes ([panko.core.PaybackPlan]), from the usual wake time; null when little is owed. */
    fun paybackPlan(date: LocalDate, window: SleepHabits.BedtimeWindow? = SleepHabits.bedtimeWindow(summaries(date, 31), date, zone, settings.sleepNeedMin)):
        panko.core.PaybackPlan.Plan? = paybacks.cached(date) {
        panko.core.PaybackPlan.plan(summaries(date, 28), date, settings.sleepNeedMin, window?.typicalWakeMin, window?.settleMin ?: 15)
    }

    /** What Fix this night needs: the detected times, your changes, and sleeps next to the night that could join it. */
    private fun nightFix(date: LocalDate, result: SleepScorer.Result): NightFix? {
        if (result is SleepScorer.Result.Rejected && result.reason == SleepScorer.NoNight.NOT_SYNCED) return null
        val edits = try { store.nightEdits(date) } catch (_: Exception) { emptyList() }
        val n = result.nightOrNull
        val (from, to) = panko.core.NightEdits.window(date, zone)
        val near = if (n == null) emptyList() else panko.core.NightEdits.neighbours(store.minutes(MinuteKind.STEPS, from, to),
            store.minutes(MinuteKind.HEART_RATE, from, to), n.onsetUtc, n.wakeUtc, from, minOf(to, store.historyCompleteUtc))
        return NightFix(edits, near)
    }

    // ---- body signals, calm and tension, zones ---------------------------------------------------

    /** Last night (ending on [date]) against the four weeks before it. */
    fun bodySignals(date: LocalDate): BodySignals.Result? =
        BodySignals.assess(date, summaries(date, 29), nightTemperature(date), (1..14).mapNotNull { nightTemperature(date.minusDays(it.toLong())) })

    /** Waking hours of [date] as epoch seconds, ending now for today. */
    private fun wakingWindow(date: LocalDate): Pair<Long, Long> =
        dayStart(date) + dayStartH * 3600L to minOf(dayStart(date) + dayEndH * 3600L, nowUtc)

    private fun stillMinutes(date: LocalDate): Map<Long, Int> {
        val (from, end) = wakingWindow(date)
        // only where step history is in: the ring stores nothing for still quarter hours, so "no record" must mean still
        val to = minOf(end, store.historyCompleteUtc)
        if (to <= from) return emptyMap()
        // steps from a little earlier, so the first minutes know whether you'd just been moving
        val steps = store.minutes(MinuteKind.STEPS, from - 600, to)
        if (steps.isEmpty()) return emptyMap() // a day the ring never sent: unknown, not still
        val hr = store.minutes(MinuteKind.HEART_RATE, from, to)
        // sleep isn't calm: a lie-in, an early night and naps are left out
        val asleep = listOfNotNull(summary(date), summary(date.plusDays(1))).map { it.onsetUtc..it.wakeUtc } +
            Naps.find(date, zone, steps, hr, fromH = napFromH, toH = napToH).map { it.startUtc..it.endUtc }
        return DayTension.still(steps, hr, asleep)
    }

    /** Steady rest windows of the waking day, outside the night's sleep: end time → RMSSD. */
    private fun wakingHrv(date: LocalDate): Map<Long, Int> {
        val (from, to) = wakingWindow(date)
        if (to <= from) return emptyMap()
        val asleep = listOfNotNull(summary(date), summary(date.plusDays(1))).map { it.onsetUtc..it.wakeUtc }
        return restWindows(from, to).filter { w -> w.steady && w.rmssd != null && asleep.none { w.endUtc in it } }.associate { it.endUtc to it.rmssd!! }
    }

    /** Calm and tension for [date]: the day (null if none) and whether the baseline is still being learned. */
    fun tension(date: LocalDate): Pair<DayTension.Day?, Boolean> {
        // with rest windows, calm and tension come from heart-rate variability; the still heart rate is the fallback
        HrvTension.baseline((1..14).flatMap { wakingHrv(date.minusDays(it.toLong())).values })?.let { base ->
            val windows = wakingHrv(date)
            if (windows.size >= DayTension.MIN_PER_HOUR) return HrvTension.day(windows, base, zone) to false
        }
        val base = stillBaseline(date) ?: return null to true
        val still = stillMinutes(date)
        return (if (still.isEmpty()) null else DayTension.day(still, base, zone)) to false
    }

    // ---- heart -------------------------------------------------------------------------------

    /** The chart and the day's lowest, average and highest: without readings a moving hand made up ([HeartFilter]). */
    private fun heartDay(date: LocalDate): HeartFilter.Cleaned {
        val from = dayStart(date); val to = dayStart(date.plusDays(1))
        return HeartFilter.clean(store.minutes(MinuteKind.HEART_RATE, from, to), store.minutes(MinuteKind.STEPS, from - 600, to + 600),
            store.minutes(MinuteKind.HEART_QUALITY, from, to))
    }

    fun heartState(date: LocalDate, livePercent: Int?, charging: Boolean): HeartState {
        val from = dayStart(date); val to = dayStart(date.plusDays(1))
        val cleaned = heartDay(date)
        val mins = cleaned.shown
        val spots = store.readings(ReadingKind.HEART_RATE_SPOT, from, to).map { it.utc to it.v1 }.sortedBy { it.first }
        val all = mins.map { it.second } + spots.map { it.second }
        val trend = (29 downTo 0).map { d -> val day = date.minusDays(d.toLong()); day to summary(day)?.restingHr }
        val range = UsualRange.of(summaries(date.minusDays(1), 90).mapNotNull { it.restingHr?.toDouble() })
        val spo2 = store.readings(ReadingKind.SPO2, from, to).map { it.utc to it.v1 }.sortedBy { it.first }
        val calm = tension(date)
        // activities keep their own figures: their heart rate comes from another method, still being proven
        val activities = store.workouts(from, to).map { w ->
            val sum = w.summary
            HeartActivity(w.kind.label, w.startUtc, w.endUtc, panko.core.Workout.perMinute(w).filter { it.first in from until to }, sum.avg, sum.max,
                stream = w.kind.name == "DAY" || w.kind.name == "CONTINUOUS")
        }
        return HeartState(date, from, mins, spots, all.minOrNull(), if (all.isEmpty()) null else all.average().toInt(), all.maxOrNull(),
            summary(date)?.restingHr, trend, range, spo2, settings.heartRateProfile, batteryOutlook(livePercent, charging), temperatureDay(date),
            bodySignals(date), calm.first, calm.second, CardioFitness.assess(date, summaries(date, 57), settings.age),
            energy = if (date == today) energy() else null, hrvStatus = hrvStatus(date),
            nightDip = panko.core.NightDip.trend(date, (0L until 30L).mapNotNull { nightDip(date.minusDays(it)) }), yours = yourReadings(),
            feel = if (date == today) try { feelState() } catch (_: Exception) { null } else null,
            notWorn = try { store.notWorn(from, to) } catch (_: Exception) { emptyList() }, moving = cleaned.moving,
            activities = activities,
            phoneMoving = store.readings(ReadingKind.HEART_RATE_MOVING, from, to, limit = 2000).map { it.utc to it.v1 }.sortedBy { it.first }, spikes = cleaned.hidden.count { it.value == HeartFilter.Reason.SPIKE })
    }

    /**
     * Your readings from other devices and what they teach: the temperature model from the last [LEARN_DAYS] (the
     * newest [LEARN_MAX] pairs, so a change of ring or firmware fades out), and how the ring's heart rate and oxygen
     * compare with yours. A reading without its own chip value is paired with the stored chip minutes around it.
     */
    fun yourReadings(): YourReadings {
        val all = store.manual(nowUtc - LEARN_DAYS * 86_400L, nowUtc + 600)
        if (all.isEmpty()) return YourReadings()
        val temps = all.filter { it.kind == ManualReading.Kind.TEMPERATURE }.map { r ->
            if (r.ringChip != null) r
            else r.copy(ringChip = BodyTemperature.chipAt(store.minutes(MinuteKind.TEMPERATURE, r.utc - BodyTemperature.PAIR_WINDOW_S,
                r.utc + BodyTemperature.PAIR_WINDOW_S + 1), r.utc))
        }
        val paired = temps.filter { (it.ringChip ?: 0.0) >= BodyTemperature.WORN_MIN_C }.takeLast(LEARN_MAX)
        fun agreement(kind: ManualReading.Kind, ring: (ManualReading) -> Int?) =
            RingAgreement.of(all.filter { it.kind == kind }.mapNotNull { r -> ring(r)?.let { it.toDouble() to r.value } })
        val hr = agreement(ManualReading.Kind.HEART_RATE) { r ->
            val near = store.minutes(MinuteKind.HEART_RATE, r.utc - 180, r.utc + 181) +
                store.readings(ReadingKind.HEART_RATE_SPOT, r.utc - 300, r.utc + 301).associate { it.utc to it.v1 }
            RingAgreement.nearest(near, r.utc, 300)
        }
        val oxygen = agreement(ManualReading.Kind.SPO2) { r ->
            val near = store.minutes(MinuteKind.OXYGEN, r.utc - 900, r.utc + 901) +
                store.readings(ReadingKind.SPO2, r.utc - 900, r.utc + 901).associate { it.utc to it.v1 }
            RingAgreement.nearest(near, r.utc, 900)
        }
        return YourReadings(all.filter { it.utc >= nowUtc - ManualReading.MAX_BACK_S }.sortedByDescending { it.utc },
            BodyTemperature.fit(paired), temps.count { (it.ringChip ?: 0.0) < BodyTemperature.WORN_MIN_C }, hr, oxygen)
    }

    /** The chip temperature for [date] and its night against the nights before (see [TemperatureDay]). */
    fun temperatureDay(date: LocalDate): TemperatureDay? {
        val day = store.minutes(MinuteKind.TEMPERATURE, dayStart(date), dayStart(date.plusDays(1))).entries.sortedBy { it.key }.map { it.key to it.value }
        val tonight = nightTemperature(date)
        val before = (1..14).mapNotNull { nightTemperature(date.minusDays(it.toLong())) }
        if (day.isEmpty() && tonight == null && before.isEmpty()) return null
        val usual = before.takeIf { it.size >= 3 }?.sorted()?.let { it[it.size / 2] }
        return TemperatureDay(day, day.lastOrNull()?.second?.div(100.0), tonight, usual, before.size)
    }

    private val nightTemps = HashMap<LocalDate, Double?>()

    /** Median chip temperature (°C) over the night ending on the morning of [d], worn readings only; null if not worn. */
    private fun nightTemperature(d: LocalDate): Double? = nightTemps.getOrPut(d) {
        val from = dayStart(d.minusDays(1)) + settings.nightStartMin * 60L
        val to = dayStart(d) + settings.nightEndMin * 60L
        // worn only: a ring left on the nightstand reads the room. Off the finger the chip sits well below skin
        // warmth (about 33 °C on the finger), and the ring takes no heart rate, so a night needs both.
        val v = store.minutes(MinuteKind.TEMPERATURE, from, to).values.filter { it >= WORN_MIN_CENTI }.sorted()
        val hr = store.minutes(MinuteKind.HEART_RATE, from, to).size
        // at least an hour of worn readings (one every 5 minutes) before a night counts
        if (v.size < 12 || hr < 6) null else v[v.size / 2] / 100.0
    }

    fun batteryOutlook(livePercent: Int?, charging: Boolean): BatteryOutlook {
        val drain = BatteryModel.recentDrain(store.battery(nowUtc - 3 * 86_400, nowUtc + 1))
        val pct = livePercent ?: store.latest(ReadingKind.BATTERY)?.v1
        return BatteryOutlook(pct, charging, if (pct != null && !charging) drain?.hoursLeft(pct) else null, drain?.fullChargeHours)
    }

    // ---- activity ------------------------------------------------------------------------------

    // One waking day for everything: the hours outside the night set in Settings (08:00–22:00 by default). Moved
    // hours, the longest still stretch and move reminders use it; naps are looked for two hours inside it.
    private val dayStartH get() = ((settings.nightEndMin + 59) / 60).coerceIn(4, 12)
    private val dayEndH get() = (settings.nightStartMin / 60).let { if (it <= dayStartH + 6) 22 else it }
    private val napFromH get() = dayStartH + 2
    private val napToH get() = dayEndH - 2

    fun activityState(date: LocalDate, liveSteps: Int?, liveMetres: Int?, liveKcal: Int?): ActivityState {
        val card = activityCard(date, liveSteps, liveMetres, liveKcal)
        val minutes = store.minutes(MinuteKind.STEPS, dayStart(date), dayStart(date.plusDays(1)))
        val day = if (minutes.isEmpty()) null else ActivityAnalysis.day(date, zone, minutes, nowUtc, dayStartH, dayEndH)
        val score = ActivityAnalysis.score((day ?: ActivityAnalysis.day(date, zone, emptyMap(), nowUtc, dayStartH, dayEndH)).copy(steps = card.steps),
            card.goal, minuteHistory = day != null)
        val week = (6 downTo 0).map { d ->
            val day7 = date.minusDays(d.toLong())
            day7 to if (day7 == date) card.steps else maxOf(store.dailyTotals(day7)?.steps ?: 0,
                store.minutes(MinuteKind.STEPS, dayStart(day7), dayStart(day7.plusDays(1))).values.sum())
        }
        val hr = store.minutes(MinuteKind.HEART_RATE, dayStart(date), dayStart(date.plusDays(1)))
        return ActivityState(date, card, day, score, week, Naps.find(date, zone, minutes, hr, fromH = napFromH, toH = napToH),
            HeartZones.day(hr, HeartZones.maxHr(settings.age)))
    }

    // ---- screen time around sleep ([panko.core.ScreenTime]) ---------------------------------------

    /** The phone screen minutes recorded for the night ending on [date], or null. */
    fun screenNight(date: LocalDate): panko.core.ScreenTime.Night? {
        val n = summary(date) ?: return null
        val r = store.readings(ReadingKind.SCREEN_NIGHT, n.onsetUtc - 3 * 3600, n.wakeUtc, 1).firstOrNull() ?: return null
        return panko.core.ScreenTime.Night(r.v1, r.v2 ?: 0)
    }

    /** Screen minutes before sleep for the 7 nights ending on [date]; null when none of them has any. */
    private fun screenWeek(date: LocalDate): ScreenWeek? {
        val days = (6 downTo 0).map { date.minusDays(it.toLong()) }
        val nights = days.map { screenNight(it) }
        if (nights.all { it == null }) return null
        return ScreenWeek(days, nights)
    }

    // ---- caffeine ([panko.core.Caffeine]) ----------------------------------------------------------

    /** Drinks over the last two days, with the mg noted when each was logged (or today's preset for older tags). */
    private fun caffeineDoses(): List<panko.core.Caffeine.Dose> {
        val tags = store.tags(today.minusDays(2), today).filter { panko.core.Caffeine.Drink.byLabel(it.name) != null }
        if (tags.isEmpty()) return emptyList()
        val mg = store.readings(ReadingKind.CAFFEINE, tags.first().utc - 5, nowUtc + 60).associate { it.utc to it.v1 }
        return tags.map { t -> panko.core.Caffeine.Dose(t.utc, mg[t.utc] ?: settings.caffeineMg(panko.core.Caffeine.Drink.byLabel(t.name)!!)) }
    }

    /** Tonight's caffeine plan; null until a caffeinated drink has ever been logged. */
    fun caffeine(): CaffeineState? {
        val ever = store.readings(ReadingKind.CAFFEINE, 0, nowUtc + 60, 1).isNotEmpty() ||
            store.tags(today.minusDays(60), today).any { panko.core.Caffeine.Drink.byLabel(it.name) != null }
        if (!ever) return null
        val doses = caffeineDoses()
        val window = bedtimeFor(summaries(today, 14), today)
        val bedMin = window?.startMin ?: settings.nightStartMin
        // a bedtime after midnight belongs to tonight, not to the night just gone
        val bedDay = if (bedMin < 12 * 60) today.plusDays(1) else today
        val bedUtc = bedDay.atStartOfDay(zone).toEpochSecond() + bedMin * 60L
        val drinkMg = doses.maxByOrNull { it.utc }?.mg ?: settings.coffeeMg
        val plan = panko.core.Caffeine.plan(doses, nowUtc, bedUtc, drinkMg, settings.caffeineHalfLifeH)
        return CaffeineState(plan, doses.count { it.utc >= dayStart(today) }, settings.caffeineHalfLifeH, window != null)
    }

    // ---- night heart-rate dip ([panko.core.NightDip]) -------------------------------------------

    /** The dip for the night ending on [date], against the still daytime heart rate of the day before it. */
    fun nightDip(date: LocalDate): panko.core.NightDip.Night? {
        if (dipCache.containsKey(date)) return dipCache[date]
        val n = summary(date)
        val r = if (n == null) null else panko.core.NightDip.night(date, stillMinutes(date.minusDays(1)).values,
            panko.core.NightWake.clean(store.minutes(MinuteKind.HEART_RATE, n.onsetUtc, n.wakeUtc), upSpans(date)))
        // settled once the night is synced and over
        if (n != null && n.wakeUtc + 3600 < store.historyCompleteUtc && date < today) dipCache[date] = r
        return r
    }

    // ---- variability status ([panko.core.HrvStatus]) --------------------------------------------

    /** The 7-night variability average against your band, with 28 days for the chart; null with no variability at all. */
    fun hrvStatus(date: LocalDate): panko.core.HrvStatus.Result? {
        val nights = summaries(date, 28 + panko.core.HrvStatus.BASE_FROM_DAYS.toInt())
        if (nights.none { it.hrvMs != null }) return null
        return panko.core.HrvStatus.assess(date, nights)
    }

    // ---- energy through the day ([EnergyCurve]) ------------------------------------------------

    private val stillBases = HashMap<LocalDate, DayTension.Baseline?>()

    /** Your still heart rate over the 14 days before [date]: the calm and tension baseline. */
    private fun stillBaseline(date: LocalDate): DayTension.Baseline? = stillBases.cached(date) {
        DayTension.baseline((1..14).flatMap { stillMinutes(date.minusDays(it.toLong())).values })
    }

    /** The usual middle of your sleep: the body clock once it's known, the last week's nights until then. */
    private fun usualMidpoint(nights: List<NightSummary>): Int? {
        SleepHabits.bodyClock(nights, today, zone)?.let { return it.midpointMin }
        val week = nights.filter { it.date > today.minusDays(7) }
        val mid = Stats.median(week.map { Stats.minuteFromNoon(SleepHabits.minuteOfDay((it.onsetUtc + it.wakeUtc) / 2, zone)).toDouble() }) ?: return null
        return Stats.minuteOfDayFromNoon(mid.roundToInt())
    }

    /** Today's predicted energy curve and the live level on it; null before last night is in. */
    fun energy(): EnergyState? {
        val night = summary(today) ?: return null
        if (nowUtc < night.wakeUtc) return null
        val nights = summaries(today, 60)
        val mid = usualMidpoint(nights) ?: return null
        val debt = SleepHabits.debtMin(nights, today, settings.sleepNeedMin) ?: 0
        val prediction = panko.core.EnergyCurve.predict(night.wakeUtc, mid, zone, debt)
        val ready = readiness(today)
        val hr = store.minutes(MinuteKind.HEART_RATE, night.wakeUtc, nowUtc)
        val steps = store.minutes(MinuteKind.STEPS, night.wakeUtc - 600, nowUtc)
        val naps = Naps.find(today, zone, steps, hr, store.minutes(MinuteKind.MOTION, dayStart(today), nowUtc), napFromH, napToH)
            .map { it.startUtc..it.endUtc }
        val gauge = panko.core.EnergyCurve.gauge(night.wakeUtc, nowUtc, ready?.score ?: DEFAULT_ENERGY_START, night.restingHr, hr, steps,
            stillBaseline(today), store.historyCompleteUtc, naps)
        return EnergyState(prediction, gauge, ready == null)
    }

    companion object {
        const val LEARN_DAYS = 365L
        const val LEARN_MAX = 60
        /** Where the live level starts without a Ready score. */
        const val DEFAULT_ENERGY_START = 60
        val DEFAULT_TAGS = listOf("Late coffee", "Alcohol", "Workout", "Late meal", "Screens in bed", "Stressful day", "Travel", "Meditation")
    }
}

/** Chip temperature (hundredths of a degree) below which the ring isn't on a finger. */
private const val WORN_MIN_CENTI = 30_00
