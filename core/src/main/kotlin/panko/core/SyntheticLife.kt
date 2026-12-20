package panko.core

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * A believable, repeatable person for the simulated ring and for screenshots: sleeps roughly 23:15–07:00 with a
 * short wake-up most nights, commutes on foot, sometimes runs in the evening, naps now and then.
 *
 * Every day is generated from (seed, date) alone, so any minute can be asked for in any order and always gives the
 * same answer. Times are UTC seconds at the start of a minute.
 */
class SyntheticLife(
    val zone: ZoneId,
    private val seed: Long = 7,
    /** Nights (dated by the morning they end) the ring spent in its case instead of on the finger. */
    private val caseNights: Set<LocalDate> = emptySet(),
    /** Between walks, sits without a single step (a desk day) instead of pottering about. */
    private val deskDay: Boolean = false,
) {

    data class DayPlan(
        val date: LocalDate,
        /** Sleep that ENDS on the morning of [date]. */
        val sleepStartUtc: Long,
        val sleepEndUtc: Long,
        val wakeBreaks: List<LongRange>,
        val walks: List<LongRange>,
        val runs: List<LongRange>,
        val nap: LongRange?,
        val restingHr: Int,
        /** The ring was off the finger (in its case) for this range, if any. */
        val offFinger: LongRange?,
    )

    private val cache = HashMap<LocalDate, DayPlan>()

    fun plan(date: LocalDate): DayPlan = cache.getOrPut(date) { makePlan(date) }

    private fun at(date: LocalDate, minuteOfDay: Int): Long = date.atStartOfDay(zone).toEpochSecond() + minuteOfDay * 60L

    private fun makePlan(date: LocalDate): DayPlan {
        val r = Random(seed * 1_000_003 + date.toEpochDay())
        val weekend = date.dayOfWeek.value >= 6
        val bed = at(date.minusDays(1), 23 * 60 + 15 + r.nextInt(-35, 40) + if (weekend) 30 else 0)
        val wake = at(date, 7 * 60 + r.nextInt(-20, 25) + if (weekend) 45 else 0)
        val breaks = (0 until r.nextInt(0, 3)).map {
            val s = bed + 60 * r.nextInt(90, ((wake - bed) / 60 - 60).toInt().coerceAtLeast(91))
            s until s + 60 * r.nextInt(3, 9)
        }
        val walks = mutableListOf<LongRange>()
        if (!weekend) {
            val out = at(date, 8 * 60 + 10 + r.nextInt(0, 15)); walks += out until out + 60 * r.nextInt(18, 28)
            val home = at(date, 17 * 60 + 40 + r.nextInt(0, 20)); walks += home until home + 60 * r.nextInt(18, 28)
        } else {
            val s = at(date, 10 * 60 + r.nextInt(0, 120)); walks += s until s + 60 * r.nextInt(40, 75)
        }
        if (r.nextInt(3) == 0) { val s = at(date, 12 * 60 + 30 + r.nextInt(0, 20)); walks += s until s + 60 * r.nextInt(12, 22) }
        val runs = if (r.nextInt(3) == 0) { val s = at(date, 18 * 60 + 45 + r.nextInt(0, 30)); listOf(s until s + 60 * r.nextInt(25, 40)) } else emptyList()
        val nap = if (r.nextInt(5) == 0) { val s = at(date, 14 * 60 + r.nextInt(0, 60)); s until s + 60 * r.nextInt(25, 50) } else null
        return DayPlan(date, bed, wake, breaks, walks, runs, nap, 54 + r.nextInt(0, 5), if (date in caseNights) bed until wake else null)
    }

    /** Steps in the minute starting at [t]. */
    fun stepsAt(t: Long): Int {
        val p = planFor(t)
        if (p.offFinger?.contains(t) == true) return 0
        if (asleep(t, p) || p.nap?.contains(t) == true) return if (p.wakeBreaks.any { t in it }) noise(t, 3) * 4 else 0
        if (p.runs.any { t in it }) return 150 + noise(t, 12)
        if (p.walks.any { t in it }) return if (noise(t, 20) == 0) 20 else 98 + noise(t, 14)
        // around the house: mostly still, now and then a few steps
        return if (!deskDay && noise(t, 9) == 0) 8 + noise(t + 7, 30) else 0
    }

    /** True heart rate in the minute starting at [t], or null if the ring is off the finger. */
    fun heartRateAt(t: Long): Int? {
        val p = planFor(t)
        if (p.offFinger?.contains(t) == true) return null
        val wobble = noise(t, 5) - 2
        return when {
            p.wakeBreaks.any { t in it } -> p.restingHr + 14 + wobble
            asleep(t, p) -> {
                // ~90-minute cycles, deepest (lowest) early in the night
                val since = (t - p.sleepStartUtc) / 60.0
                val cycle = sin(since / 90.0 * 2 * PI)
                val depth = (1.0 - since / ((p.sleepEndUtc - p.sleepStartUtc) / 60.0)).coerceIn(0.2, 1.0)
                (p.restingHr + 4 + cycle * 3 * depth - depth * 2).roundToInt() + wobble / 2
            }
            p.nap?.contains(t) == true -> p.restingHr + 6 + wobble
            p.runs.any { t in it } -> 152 + noise(t, 14)
            p.walks.any { t in it } -> 101 + noise(t, 10)
            else -> 72 + noise(t, 9)
        }
    }

    fun asleep(t: Long): Boolean = asleep(t, planFor(t))

    private fun asleep(t: Long, p: DayPlan) = t in p.sleepStartUtc until p.sleepEndUtc

    /** The plan whose day the minute belongs to (sleep belongs to the morning it ends on). */
    private fun planFor(t: Long): DayPlan {
        val local = java.time.Instant.ofEpochSecond(t).atZone(zone)
        val today = plan(local.toLocalDate())
        return if (t >= today.sleepEndUtc) {
            val tomorrow = plan(local.toLocalDate().plusDays(1))
            if (t >= tomorrow.sleepStartUtc) tomorrow else today
        } else today
    }

    private fun noise(t: Long, n: Int): Int = Random(seed xor (t / 60 * 2_654_435_761L)).nextInt(n)

    /** Per-minute steps over [from, to). Minutes with no steps are left out, like the ring does. */
    fun stepMinutes(from: Long, to: Long): Map<Long, Int> {
        val out = HashMap<Long, Int>()
        var t = from - Math.floorMod(from, 60L)
        while (t < to) { val s = stepsAt(t); if (s > 0) out[t] = s; t += 60 }
        return out
    }

    /** What the ring would have stored with automatic heart rate every [intervalAt] minutes. */
    fun heartRateReadings(from: Long, to: Long, intervalAt: (Long) -> Int): Map<Long, Int> {
        val out = HashMap<Long, Int>()
        var t = from - Math.floorMod(from, 60L)
        while (t < to) {
            val step = intervalAt(t).coerceAtLeast(1)
            if ((t / 60) % step == 0L) heartRateAt(t)?.let { out[t] = it }
            t += 60
        }
        return out
    }
}
