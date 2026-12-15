package panko.core

/**
 * One thing to do today: a short list of plain rules over what Panko already knows (Ready, sleep, the sleep bank,
 * variability, the night dip, caffeine, screens, the energy curve, tags), checked in order of how much they matter.
 * The first that applies wins; it comes with a one-line reason. Suggestions about habits only, never a diagnosis.
 *
 * Deterministic: the same morning gives the same line, so it can be tested and doesn't flicker between refreshes.
 * Times are minutes of the day.
 */
object DailyAdvice {
    data class Input(
        /** Minute of the day now. */
        val nowMin: Int,
        val hasNight: Boolean,
        val ready: Int? = null,
        val readyLearning: Boolean = false,
        val sleepScore: Int? = null,
        val asleepMin: Int? = null,
        val needMin: Int = SleepHabits.DEFAULT_NEED_MIN,
        /** 0 none, 1 minor, 2 strong ([BodySignals]). */
        val strain: Int = 0,
        val restMode: Boolean = false,
        /** Last night's temperature against your usual night, °C. */
        val tempAboveUsualC: Double? = null,
        /** Resting heart rate against your usual, bpm. */
        val restingHrAboveUsual: Double? = null,
        val hrvStatus: HrvStatus.Status? = null,
        val debtMin: Int? = null,
        /** The sleep bank's signed balance ([SleepBank]); positive = banked. */
        val bankMin: Int? = null,
        /** A bank-ahead plan in progress: minutes earlier tonight, and the weekday it's for. */
        val bankExtraMin: Int = 0,
        val bankFor: String? = null,
        /** Tonight's bedtime window start and your usual wake. */
        val bedtimeMin: Int? = null,
        val usualWakeMin: Int? = null,
        val regularity: Int? = null,
        val nightDipFlagged: Boolean = false,
        /** Caffeine logged: the latest time for one more drink, or already too much for bedtime. */
        val caffeineCutoffMin: Int? = null,
        val caffeineFull: Boolean = false,
        /** Nights of the last 7 with the phone on 30+ minutes in the hour before sleep ([ScreenTime]). */
        val lateScreenNights: Int = 0,
        /** The energy curve ([EnergyCurve]): the afternoon dip and the time to wind down. */
        val energyDipMin: Int? = null,
        val windDownMin: Int? = null,
        val steps: Int? = null,
        val stepGoal: Int? = null,
        /** Tags on today with a finding that their nights go worse ([Discoveries]): tag → what goes worse. */
        val worseAfterTags: Map<String, String> = emptyMap(),
        /** Nights in a row, up to last night, asleep after 02:00 ([SleepTiming.currentLateStreak]). */
        val lateStreakNights: Int = 0,
    )

    data class Advice(val id: String, val text: String, val reason: String) {
        val line: String get() = "$text $reason"
    }

    private fun hm(min: Int): String = "%02d:%02d".format(Math.floorMod(min, 1440) / 60, Math.floorMod(min, 1440) % 60)
    private fun dur(min: Int): String = SleepScorer.formatDuration(min)

    /** Minutes from now until [min] later today (negative if it has passed; bedtimes after midnight count as tonight). */
    private fun until(now: Int, min: Int, evening: Boolean = false): Int {
        val m = if (evening && min < 12 * 60) min + 1440 else min
        return m - now
    }

    /** Each rule in priority order: the first that returns advice wins. */
    private val rules: List<Pair<String, (Input) -> Advice?>> = listOf(
        "strain_strong" to { i -> if (i.strain >= 2) Advice("strain_strong", "Make today an easy one.", "Strong signs of strain showed overnight.") else null },
        "warm_night" to { i -> i.tempAboveUsualC?.takeIf { it >= 0.6 }?.let {
            Advice("warm_night", "Rest up and keep an eye on how you feel.", "Your night temperature ran %.1f °C above your usual.".format(it)) } },
        "rest_mode" to { i -> if (i.restMode) Advice("rest_mode", "Keep it gentle: rest mode is on.", "No step goal today.") else null },
        "ready_low" to { i -> if (i.ready != null && !i.readyLearning && i.ready < 60)
            Advice("ready_low", "Go easy and get to bed on time.", "Ready is ${i.ready}.") else null },
        "strain_minor" to { i -> if (i.strain == 1) Advice("strain_minor", "Go a little easier today.", "Some signs of strain showed overnight.") else null },
        "hrv_below" to { i -> if (i.hrvStatus == HrvStatus.Status.BELOW)
            Advice("hrv_below", "Pick a lighter workout today.", "Your variability this week is below your range.") else null },
        "rhr_high" to { i -> i.restingHrAboveUsual?.takeIf { it >= 4 }?.let {
            Advice("rhr_high", "Keep effort light today.", "Resting heart rate is ${it.toInt()} bpm above your usual.") } },
        "debt_big" to { i -> if ((i.debtMin ?: 0) >= 180)
            Advice("debt_big", i.bedtimeMin?.let { "Be in bed by ${hm(it)} tonight." } ?: "Get to bed early tonight.",
                "You owe about ${dur(i.debtMin!!)} of sleep this week.") else null },
        "bank_plan" to { i -> if (i.bankExtraMin > 0 && i.bedtimeMin != null)
            Advice("bank_plan", "Go to bed by ${hm(i.bedtimeMin)} tonight.", "You're banking sleep" + (i.bankFor?.let { " before $it." } ?: ".")) else null },
        "short_night" to { i -> if (i.hasNight && ((i.sleepScore ?: 100) < 60 || (i.asleepMin ?: i.needMin) < i.needMin - 90))
            Advice("short_night", i.bedtimeMin?.let { "Protect tonight's bedtime: ${hm(it)}." } ?: "Protect tonight's bedtime.",
                "Last night was short" + (i.asleepMin?.let { " (${dur(it)})." } ?: ".")) else null },
        "caffeine_full" to { i -> if (i.caffeineFull)
            Advice("caffeine_full", "No more caffeine today.", "What you've had will still be around at bedtime.") else null },
        "caffeine_soon" to { i -> i.caffeineCutoffMin?.takeIf { until(i.nowMin, it) in 0..120 }?.let {
            Advice("caffeine_soon", "Last coffee by ${hm(it)}.", "Later than that it's still around at bedtime.") } },
        "hrv_unbalanced" to { i -> if (i.hrvStatus == HrvStatus.Status.UNBALANCED)
            Advice("hrv_unbalanced", "Keep today's effort moderate.", "Your variability swung a lot this week.") else null },
        "tag_worse" to { i -> i.worseAfterTags.entries.minByOrNull { it.key }?.let { (tag, what) ->
            Advice("tag_worse", "Plan an earlier night after “$tag”.", "Your nights after it have had $what.") } },
        "dip_flat" to { i -> if (i.nightDipFlagged)
            Advice("dip_flat", "Finish dinner and exercise a few hours before bed.", "Your heart rate hasn't dropped much at night lately.") else null },
        "screens_late" to { i -> if (i.lateScreenNights >= 3)
            Advice("screens_late", "Put the phone down 30 minutes before bed.", "Screens ran late on ${i.lateScreenNights} of the last 7 nights.") else null },
        "late_streak" to { i -> if (i.lateStreakNights >= SleepTiming.STREAK_NIGHTS)
            Advice("late_streak", i.bedtimeMin?.let { "Start winding down early enough to be in bed by ${hm(it)}." } ?: "Aim for an earlier night tonight.",
                "You've fallen asleep after 02:00 ${i.lateStreakNights} nights in a row.") else null },
        "irregular" to { i -> if (i.regularity != null && i.regularity < 60)
            Advice("irregular", i.usualWakeMin?.let { "Wake close to ${hm(it)} tomorrow." } ?: "Keep tomorrow's wake time close to usual.",
                "Your sleep times have moved around a lot.") else null },
        "debt_some" to { i -> if ((i.debtMin ?: 0) in 90 until 180)
            Advice("debt_some", i.bedtimeMin?.let { "Aim for bed by ${hm(it)}." } ?: "Aim for an earlier night.",
                "About ${dur(i.debtMin!!)} of sleep owed this week.") else null },
        "dip_ahead" to { i -> i.energyDipMin?.takeIf { until(i.nowMin, it) in 0..180 }?.let {
            Advice("dip_ahead", "Plan a short walk around ${hm(it)}.", "That's when your energy usually dips.") } },
        "steps_behind" to { i -> if (i.steps != null && i.stepGoal != null && i.nowMin >= 15 * 60 && i.nowMin < 20 * 60 && i.steps < i.stepGoal / 2)
            Advice("steps_behind", "Fit in a 20-minute walk.", "You're at %,d of %,d steps.".format(i.steps, i.stepGoal)) else null },
        "ready_high" to { i -> if (i.ready != null && !i.readyLearning && i.ready >= 85)
            Advice("ready_high", "A good day for your hardest workout.", "Ready is ${i.ready}.") else null },
        "banked" to { i -> if ((i.bankMin ?: 0) >= 120 && (i.ready ?: 0) >= 70)
            Advice("banked", "A good day to go for it.", "You have about ${dur(i.bankMin!!)} of sleep banked.") else null },
        "wind_down" to { i -> i.windDownMin?.takeIf { until(i.nowMin, it, evening = true) in 0..360 }?.let {
            Advice("wind_down", "Start winding down around ${hm(it)}.", "Your energy usually slides from then.") } },
        "ready_ok" to { i -> if (i.ready != null && !i.readyLearning && i.ready >= 70)
            Advice("ready_ok", "Go as planned today.", "Ready is ${i.ready}.") else null },
        "learning" to { i -> if (i.readyLearning) Advice("learning", "Wear the ring tonight.", "Panko is still learning what's normal for you.") else null },
        "no_night" to { i -> if (!i.hasNight) Advice("no_night", "Wear the ring to bed tonight.", "Last night isn't in yet.") else null },
    )

    /** The rule ids in priority order, for tests and the developer screen. */
    val order: List<String> get() = rules.map { it.first }

    /** The single most useful suggestion for today, or null when nothing applies. */
    fun pick(i: Input): Advice? {
        for ((_, rule) in rules) rule(i)?.let { return it }
        return null
    }

    /** Every suggestion that applies, most important first (the developer screen, tests). */
    fun all(i: Input): List<Advice> = rules.mapNotNull { it.second(i) }
}
