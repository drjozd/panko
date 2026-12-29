package panko.core

import kotlin.math.abs
import kotlin.math.max

/**
 * Which stored heart-rate minutes to show.
 *
 * The ring reads a pulse by light, and a moving hand changes that light as regularly as a pulse does. On a walk the
 * reading follows the arm's swing and lands on a multiple of the step rate (half of it, the step rate itself, one and
 * a half times it: 150 to 170 on a brisk walk). The stored minutes are kept as the ring sent them; this decides, each
 * time a screen is drawn, which of them are believable. Change a rule here and the whole history follows.
 *
 * Three rules, in this order:
 *  1. RHYTHM: you were walking in that minute and the value sits within [RHYTHM_PCT] of 0.5, 1, 1.5 or 2 times the
 *     step rate. The step rate is the fullest of that minute and its two neighbours (a minute you started or stopped
 *     walking in holds fewer steps than your rate). A real heart rate that happens to equal one of them is hidden
 *     too: the two can't be told apart afterwards.
 *  2. MOVING: the ring itself graded the reading as taken on a moving hand (Panko firmware 1.210 and later, see
 *     [quality]) and nothing stands by it. A moving hand's reading stays when at least [MOVING_SUPPORT] other
 *     readings within [MOVING_SUPPORT_S] lie within [MOVING_SUPPORT_SHARE] of it: a heart rate holds from one minute
 *     to the next, and what a hand's movement makes up seldom does. Up to 0.2.145 every such reading was hidden, and
 *     a walk or a climb showed no heart rate at all.
 *  3. SPIKE: a single reading far from the readings around it (more than [SPIKE_BPM] and [SPIKE_SHARE] from the
 *     median of the others within ten minutes) with no reading within three minutes anywhere near it. A real change
 *     lasts: a climb or a run gives several high readings in a row, and those stay.
 *
 * Readings rules 1 and 2 leave out are not thrown away: [Cleaned.moving] hands them over so the day's chart can show
 * them marked "while moving". From firmware 1.224 the ring keeps the ones on the walking rhythm too, which it dropped
 * before.
 *
 * Measured on a tester's ring, 11-12 Dec 2026 (firmware 1.212 and 1.213): of 95 readings graded moving, 65 to 116
 * beats a minute, rule 2 keeps 85; the ten it hides stood alone (65, 77, 80, 93, 96, 99, 102, 108, 113, 116).
 * Measured on a test ring's log of 25-26 Nov 2026 (374 readings, firmware 1.205): rule 3 hides seven, 91 to 141
 * beats a minute among neighbours in the 60s, every one of them in a minute the ring logged movement.
 */
object HeartFilter {
    enum class Reason { MOVING, RHYTHM, SPIKE }

    /**
     * [shown] in time order; [hidden] says why each of the others is left out. [moving], in time order, are the hidden
     * readings a moving hand accounts for (rules 1 and 2): a screen can draw them marked as such, but they stay out
     * of every figure worked out from the day (lowest, average, highest, resting, what goes to Health Connect).
     */
    data class Cleaned(val shown: List<Pair<Long, Int>>, val hidden: Map<Long, Reason>, val moving: List<Pair<Long, Int>> = emptyList())

    /** Steps in a minute from which it counts as a minute of walking, and its count as your step rate. */
    const val WALK_STEPS = 80
    /** Steps in the reading's own minute before the walking rule looks at it at all. */
    const val SOME_STEPS = 20
    const val RHYTHM_PCT = 0.10
    const val SPIKE_BPM = 20.0
    const val SPIKE_SHARE = 0.25
    const val NEIGHBOUR_S = 600L
    const val SUPPORT_S = 180L
    const val SUPPORT_SHARE = 0.12
    const val MIN_NEIGHBOURS = 3
    /** Other readings that must stand by a moving hand's reading, how near in time and how near in value. */
    const val MOVING_SUPPORT = 2
    const val MOVING_SUPPORT_S = 300L
    const val MOVING_SUPPORT_SHARE = 0.12

    /** Bit of a stored quality value: the ring graded the reading as taken on a moving hand. */
    const val QUALITY_MOVING = 0x100

    /**
     * A 16 a0 packet's bytes 6 and 7 as one stored value: [QUALITY_MOVING] from the grade byte's bit 1, and the
     * minute's movement count (0-255) in the low byte. Stock firmware and Panko firmware before 1.210 send zeros.
     */
    fun quality(gradeByte: Int, movement: Int): Int = (if (gradeByte and 0x02 != 0) QUALITY_MOVING else 0) or (movement and 0xff)

    /**
     * [heartRate] and [steps] by minute (UTC seconds at the start of the minute), [quality] by minute where the ring
     * sent one. Pass steps and quality from ten minutes either side of the heart rates you want judged.
     */
    fun clean(heartRate: Map<Long, Int>, steps: Map<Long, Int>, quality: Map<Long, Int> = emptyMap()): Cleaned {
        val hidden = HashMap<Long, Reason>()
        for ((t, v) in heartRate) {
            val here = steps[t] ?: 0
            val rate = max(here, max(steps[t - 60] ?: 0, steps[t + 60] ?: 0))
            if (here >= SOME_STEPS && rate >= WALK_STEPS && (1..4).any { m -> abs(v - rate * m / 2.0) <= RHYTHM_PCT * rate * m / 2.0 })
                hidden[t] = Reason.RHYTHM
        }
        // a moving hand's reading: judged against every reading that isn't on the walking rhythm, moving ones included
        val offRhythm = heartRate.entries.filter { it.key !in hidden }.sortedBy { it.key }.map { it.key to it.value }
        for ((i, r) in offRhythm.withIndex()) {
            val (t, v) = r
            if ((quality[t] ?: 0) and QUALITY_MOVING == 0) continue
            var support = 0
            var j = i - 1
            while (j >= 0 && t - offRhythm[j].first <= MOVING_SUPPORT_S) { if (abs(offRhythm[j].second - v) <= MOVING_SUPPORT_SHARE * v) support++; j-- }
            j = i + 1
            while (j < offRhythm.size && offRhythm[j].first - t <= MOVING_SUPPORT_S) { if (abs(offRhythm[j].second - v) <= MOVING_SUPPORT_SHARE * v) support++; j++ }
            if (support < MOVING_SUPPORT) hidden[t] = Reason.MOVING
        }
        val kept = heartRate.entries.filter { it.key !in hidden }.sortedBy { it.key }.map { it.key to it.value }
        for ((i, r) in kept.withIndex()) {
            val (t, v) = r
            val near = ArrayList<Pair<Long, Int>>()
            var j = i - 1
            while (j >= 0 && t - kept[j].first <= NEIGHBOUR_S) { near += kept[j]; j-- }
            j = i + 1
            while (j < kept.size && kept[j].first - t <= NEIGHBOUR_S) { near += kept[j]; j++ }
            if (near.size < MIN_NEIGHBOURS) continue
            val median = Stats.median(near.map { it.second.toDouble() }) ?: continue
            if (abs(v - median) <= max(SPIKE_BPM, SPIKE_SHARE * median)) continue
            if (near.any { (u, w) -> abs(u - t) <= SUPPORT_S && abs(w - v) <= SUPPORT_SHARE * v }) continue
            hidden[t] = Reason.SPIKE
        }
        val moving = heartRate.entries.filter { hidden[it.key] == Reason.MOVING || hidden[it.key] == Reason.RHYTHM }
            .sortedBy { it.key }.map { it.key to it.value }
        return Cleaned(kept.filter { it.first !in hidden }, hidden, moving)
    }
}
