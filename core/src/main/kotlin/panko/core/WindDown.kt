package panko.core

/**
 * The wind-down nudge: one notification a little before the bedtime window opens, so there's time to finish up,
 * dim the lights and put the phone away. Normally [LEAD_MIN] minutes ahead; [LEAD_EARLY_MIN] when a lot of sleep is
 * owed or the smart alarm is set well before your usual wake for tomorrow. Nothing is sent once you're asleep or
 * while the ring is off your finger (on the charger, on the nightstand). The other evening notification, the
 * screen nudge, comes after the window opened and only while the phone is in use; this one comes before it.
 */
object WindDown {
    const val LEAD_MIN = 30
    const val LEAD_EARLY_MIN = 45
    /** Owed this much ([SleepBank]) and the nudge comes earlier. */
    const val OWED_EARLY_MIN = 120
    /** The alarm this much before your usual wake and the nudge comes earlier. */
    const val ALARM_EARLY_MIN = 30
    /** A check that runs this late (the phone dozes) still sends; later than this it's no longer "before". */
    const val SEND_WITHIN_MIN = 25

    enum class Why { USUAL, OWED, EARLY_ALARM }

    data class Lead(val minutes: Int, val why: Why)

    /**
     * How far ahead of the window to nudge. [owedMin] = sleep owed (positive) or null; [alarmMin] = tomorrow's smart
     * alarm (its latest wake, minute of the day) or null when none is set for tomorrow; [usualWakeMin] = your usual wake.
     */
    fun lead(owedMin: Int?, alarmMin: Int?, usualWakeMin: Int?): Lead {
        if (alarmMin != null && usualWakeMin != null && earlierBy(alarmMin, usualWakeMin) >= ALARM_EARLY_MIN) return Lead(LEAD_EARLY_MIN, Why.EARLY_ALARM)
        if ((owedMin ?: 0) >= OWED_EARLY_MIN) return Lead(LEAD_EARLY_MIN, Why.OWED)
        return Lead(LEAD_MIN, Why.USUAL)
    }

    /** Minutes [a] comes before [b] on the morning clock (both minutes of the day, compared around midnight). */
    private fun earlierBy(a: Int, b: Int): Int = Stats.minuteFromNoon(b) - Stats.minuteFromNoon(a)

    /**
     * Whether to send now: from [windowStartUtc] − lead up to [SEND_WITHIN_MIN] minutes after that, not while asleep,
     * and not when the ring is known to be off the finger ([worn] false; null = unknown, which doesn't block).
     */
    fun due(nowUtc: Long, windowStartUtc: Long, lead: Lead, asleep: Boolean, worn: Boolean?): Boolean {
        if (asleep || worn == false) return false
        val at = windowStartUtc - lead.minutes * 60L
        return nowUtc >= at && nowUtc <= at + SEND_WITHIN_MIN * 60L
    }

    /**
     * When the bedtime window opening at [startMin] (minute of the day) starts on [evening], as an instant: a start
     * before noon belongs to the small hours after it. Clock time in [zone], so a DST change that day doesn't move it.
     */
    fun windowStartUtc(evening: java.time.LocalDate, startMin: Int, zone: java.time.ZoneId): Long {
        val day = if (startMin < 12 * 60) evening.plusDays(1) else evening
        return day.atTime(startMin / 60, startMin % 60).atZone(zone).toEpochSecond()
    }

    /** Title and text of the notification. */
    fun message(windowStartMin: Int, lead: Lead, owedMin: Int?): Pair<String, String> {
        val at = "%02d:%02d".format(windowStartMin / 60, windowStartMin % 60)
        val title = "Time to start winding down"
        val why = when (lead.why) {
            Why.EARLY_ALARM -> "Your alarm is early tomorrow, so here's a head start. "
            Why.OWED -> "You owe about ${SleepScorer.formatDuration(owedMin ?: 0)} of sleep, so here's a head start. "
            Why.USUAL -> ""
        }
        return title to "${why}Your bedtime window opens at $at. Dim the lights and leave the phone be."
    }
}
