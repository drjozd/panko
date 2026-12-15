package panko.core

/**
 * Falling asleep and waking, decided live for the sleep automations: an estimate, made late on purpose so that it is
 * rarely wrong. The night's scored sleep ([SleepScorer]) is decided afterwards from the full history and is unaffected.
 *
 * - **Fell asleep:** inside the night window set in Settings (or up to [NEAR_WINDOW_MIN] before it), the ring worn and
 *   no movement for [STILL_MIN] minutes with the heart rate in that stretch at or below the evening's still level
 *   ([stillLevel]). Heart rate reaches the phone with each sync, so without a reading in the stretch (or without an
 *   evening level) it takes [STILL_NO_HR_MIN] still minutes instead. In the lead-up before the window (sitting still on
 *   the sofa looks the same) it takes more: [LEAD_UP_STILL_MIN] still minutes and a reading at least [LEAD_UP_HR_DROP]
 *   bpm below the evening level.
 * - **Woke:** after at least [MIN_ASLEEP_MIN] asleep, sustained movement: in the last hour of the night window or after
 *   it, [WAKE_STEPS] steps in 10 minutes or [WAKE_MOVING] restless minutes of the last 6; earlier in the night it takes
 *   much more ([NIGHT_WAKE_STEPS] steps in 20 minutes or [NIGHT_WAKE_MOVING] of the last 15), so a trip to the
 *   bathroom doesn't end the night.
 * - Never while the ring is off the finger or on the charger. A night that is never seen to end (the ring went on the
 *   charger in the morning) [Event.EXPIRED]s quietly: the app undoes what it changed but announces nothing.
 * - Debounced: [EVENT_GAP_MIN] minutes between a wake and the next onset.
 */
object LiveSleep {
    const val STILL_MIN = 15
    const val STILL_NO_HR_MIN = 30
    /** "At or below" the evening level, with this much room for a reading's noise. */
    const val HR_TOLERANCE = 2.0
    /** A minute with this many moving seconds (the accelerometer's minute score) counts as moving. */
    const val MOVING_SECONDS = 6
    const val NEAR_WINDOW_MIN = 90
    /** Before the night window: still this long, with the heart rate this far below the evening's still level. */
    const val LEAD_UP_STILL_MIN = 30
    const val LEAD_UP_HR_DROP = 3.0
    const val MIN_ASLEEP_MIN = 20
    const val WAKE_STEPS = 40
    const val WAKE_MOVING = 4
    const val NIGHT_WAKE_STEPS = 150
    const val NIGHT_WAKE_MOVING = 10
    /** The last hour of the night window already counts as morning. */
    const val MORNING_BEFORE_END_MIN = 60
    const val EVENT_GAP_MIN = 20
    /** Off the finger this long in the morning while asleep: the night ended unseen. */
    const val OFF_EXPIRE_MIN = 20
    /** Asleep longer than this: something was missed. */
    const val MAX_NIGHT_H = 16
    /** The alarm's dismiss counts as a wake unless one was already seen this recently. */
    const val ALARM_REPEAT_H = 3

    enum class Event { FELL_ASLEEP, WOKE, EXPIRED }

    data class State(val asleep: Boolean = false, val onsetUtc: Long = 0, val lastEventUtc: Long = 0, val lastWokeUtc: Long = 0) {
        fun encode() = "${if (asleep) 1 else 0},$onsetUtc,$lastEventUtc,$lastWokeUtc"

        companion object {
            fun decode(s: String?): State {
                val p = s?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return State()
                if (p.size < 4) return State()
                return State(p[0] == 1L, p[1], p[2], p[3])
            }
        }
    }

    data class Input(
        val nowUtc: Long,
        /** Local minute of the day now. */
        val minuteOfDay: Int,
        val nightStartMin: Int,
        val nightEndMin: Int,
        /** On a finger and off the charger, as [RingWear] decided it. */
        val worn: Boolean,
        /** When [worn] last changed (UTC seconds). */
        val wornChangedUtc: Long,
        /** The earliest time the inputs below can be trusted (the watch started, or the look-back). */
        val fromUtc: Long,
        /** Minute start (UTC seconds) → steps. A minute that isn't there had none. */
        val steps: Map<Long, Int> = emptyMap(),
        /** Minute start → moving seconds (0–60), when the accelerometer streams overnight. */
        val motion: Map<Long, Int> = emptyMap(),
        /** Minute start → bpm. */
        val heartRate: Map<Long, Int> = emptyMap(),
        /** The evening's still heart rate ([stillLevel]); null when unknown. */
        val stillLevel: Double? = null,
    )

    data class Step(val state: State, val event: Event?, val detail: String = "")

    /** Whether [minute] (of the day) is inside the night window or up to [beforeMin] before it. */
    fun inWindow(minute: Int, startMin: Int, endMin: Int, beforeMin: Int = NEAR_WINDOW_MIN): Boolean {
        val start = Math.floorMod(startMin - beforeMin, 1440)
        return if (start <= endMin) minute in start until endMin else minute >= start || minute < endMin
    }

    /** The morning part: the last [MORNING_BEFORE_END_MIN] minutes of the night window, or after it. */
    fun isMorning(minute: Int, startMin: Int, endMin: Int): Boolean =
        !inWindow(minute, startMin, endMin, 0) || inWindow(minute, Math.floorMod(endMin - MORNING_BEFORE_END_MIN, 1440), endMin, 0)

    /**
     * The evening's still heart rate: the median of readings in [fromUtc, toUtc) with no steps in that minute or the
     * 5 before. Null with fewer than 5 such readings.
     */
    fun stillLevel(heartRate: Map<Long, Int>, steps: Map<Long, Int>, fromUtc: Long, toUtc: Long): Double? {
        val moved = steps.filterValues { it > 0 }.keys
        val still = heartRate.filter { (t, bpm) -> t in fromUtc until toUtc && bpm in 30..220 && (0..5).none { (t / 60 - it) * 60 in moved } }
            .values.map { it.toDouble() }
        return if (still.size < 5) null else Stats.median(still)
    }

    private fun moving(i: Input, t: Long) = (i.steps[t] ?: 0) > 0 || (i.motion[t] ?: 0) >= MOVING_SECONDS

    fun step(s: State, i: Input): Step {
        val now = i.nowUtc
        if (s.asleep) {
            if (now - s.onsetUtc > MAX_NIGHT_H * 3600L) return Step(State(lastEventUtc = now, lastWokeUtc = s.lastWokeUtc), Event.EXPIRED, "asleep over $MAX_NIGHT_H h")
            val morning = isMorning(i.minuteOfDay, i.nightStartMin, i.nightEndMin)
            if (!i.worn) {
                return if (morning && now - i.wornChangedUtc >= OFF_EXPIRE_MIN * 60L)
                    Step(State(lastEventUtc = now, lastWokeUtc = s.lastWokeUtc), Event.EXPIRED, "ring off in the morning")
                else Step(s, null)
            }
            if (now - s.onsetUtc < MIN_ASLEEP_MIN * 60L) return Step(s, null)
            val minute = now / 60 * 60
            val since = maxOf(s.onsetUtc, i.wornChangedUtc, i.fromUtc)
            fun stepsIn(min: Int) = i.steps.filterKeys { it > minute - min * 60L && it <= minute && it >= since }.values.sum()
            fun movingIn(min: Int) = (0 until min).count { val t = minute - it * 60L; t >= since && moving(i, t) }
            val (steps, mov, needSteps, needMov) =
                if (morning) listOf(stepsIn(10), movingIn(6), WAKE_STEPS, WAKE_MOVING)
                else listOf(stepsIn(20), movingIn(15), NIGHT_WAKE_STEPS, NIGHT_WAKE_MOVING)
            if (steps >= needSteps || mov >= needMov)
                return Step(State(false, s.onsetUtc, now, now), Event.WOKE, "$steps steps, $mov restless minutes${if (morning) "" else " in the night"}")
            return Step(s, null)
        }
        if (!i.worn) return Step(s, null)
        if (now - s.lastEventUtc < EVENT_GAP_MIN * 60L) return Step(s, null)
        if (!inWindow(i.minuteOfDay, i.nightStartMin, i.nightEndMin)) return Step(s, null)
        val lastMove = (i.steps.keys.filter { (i.steps[it] ?: 0) > 0 } + i.motion.keys.filter { (i.motion[it] ?: 0) >= MOVING_SECONDS })
            .filter { it <= now }.maxOrNull()
        val stillSince = maxOf(lastMove?.plus(60) ?: 0L, i.wornChangedUtc, i.fromUtc, s.lastEventUtc)
        val stillMin = (now - stillSince) / 60
        if (stillMin < STILL_MIN) return Step(s, null)
        val hr = i.heartRate.filter { it.key in stillSince..now && it.value in 30..220 }.values.map { it.toDouble() }
        val level = i.stillLevel
        val median = Stats.median(hr)
        val leadUp = !inWindow(i.minuteOfDay, i.nightStartMin, i.nightEndMin, 0)
        val ok = when {
            leadUp -> median != null && level != null && median <= level - LEAD_UP_HR_DROP && stillMin >= LEAD_UP_STILL_MIN
            median != null && level != null -> median <= level + HR_TOLERANCE
            else -> stillMin >= STILL_NO_HR_MIN
        }
        if (!ok) return Step(s, null)
        val why = if (median != null && level != null && leadUp) "still $stillMin min before the night window, heart rate ${median.toInt()} below the evening's ${level.toInt()}"
            else if (median != null && level != null) "still $stillMin min, heart rate ${median.toInt()} at or below the evening's ${level.toInt()}"
            else "still $stillMin min"
        return Step(State(true, stillSince, now, s.lastWokeUtc), Event.FELL_ASLEEP, why)
    }

    /** The smart alarm was dismissed: a wake, unless one was seen in the last [ALARM_REPEAT_H] hours. */
    fun alarmDismissed(s: State, nowUtc: Long): Step =
        if (!s.asleep && nowUtc - s.lastWokeUtc < ALARM_REPEAT_H * 3600L) Step(s, null)
        else Step(State(false, s.onsetUtc, nowUtc, nowUtc), Event.WOKE, "alarm dismissed")
}

/**
 * Ring off and on the finger, debounced for the automations: a change counts once it has held for [HOLD_MIN] minutes
 * across at least two looks. Unknown (no link) changes nothing.
 */
object RingWear {
    const val HOLD_MIN = 5

    enum class Event { RING_OFF, RING_ON }

    data class State(val worn: Boolean? = null, val changedUtc: Long = 0, val pending: Boolean? = null, val pendingSinceUtc: Long = 0) {
        fun encode() = "${code(worn)},$changedUtc,${code(pending)},$pendingSinceUtc"

        companion object {
            private fun code(b: Boolean?) = when (b) { null -> -1; true -> 1; false -> 0 }
            private fun bool(v: Long) = when (v) { 1L -> true; 0L -> false; else -> null }
            fun decode(s: String?): State {
                val p = s?.split(',')?.mapNotNull { it.toLongOrNull() } ?: return State()
                if (p.size < 4) return State()
                return State(bool(p[0]), p[1], bool(p[2]), p[3])
            }
        }
    }

    fun step(s: State, observed: Boolean?, nowUtc: Long): Pair<State, Event?> {
        if (observed == null) return s to null
        if (s.worn == null) return State(observed, nowUtc) to null
        if (observed == s.worn) return s.copy(pending = null, pendingSinceUtc = 0) to null
        if (s.pending != observed) return s.copy(pending = observed, pendingSinceUtc = nowUtc) to null
        if (nowUtc - s.pendingSinceUtc < HOLD_MIN * 60L) return s to null
        return State(observed, s.pendingSinceUtc) to (if (observed) Event.RING_ON else Event.RING_OFF)
    }
}
