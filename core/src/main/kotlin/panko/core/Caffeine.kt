package panko.core

import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Caffeine in the body, and the last time for one more drink. Each drink is taken to be absorbed at once and then
 * halve every [DEFAULT_HALF_LIFE_H] hours (3–8 h between people; set your own). The cut-off is the latest time a
 * drink of your usual size can still have fallen, together with what's already in you, under [BEDTIME_LIMIT_MG] by
 * tonight's bedtime. A rough model: absorption takes about 45 minutes, and the pill, the cup and the person vary.
 */
object Caffeine {
    const val DEFAULT_HALF_LIFE_H = 5
    const val MIN_HALF_LIFE_H = 3
    const val MAX_HALF_LIFE_H = 8
    /** Caffeine left at bedtime under which sleep is unlikely to notice (mg). */
    const val BEDTIME_LIMIT_MG = 50.0
    /** Drinks this long before are left out: after two days even a slow half-life leaves nothing worth counting. */
    const val LOOK_BACK_S = 48 * 3600L

    enum class Drink(val label: String, val defaultMg: Int) {
        COFFEE("Coffee", 95), TEA("Tea", 47), ENERGY("Energy drink", 80);

        companion object {
            fun byLabel(name: String): Drink? = entries.firstOrNull { it.label.equals(name.trim(), ignoreCase = true) }
        }
    }

    data class Dose(val utc: Long, val mg: Int)

    /** Milligrams in the body at [atUtc] from the [doses] taken by then. */
    fun level(doses: Collection<Dose>, atUtc: Long, halfLifeH: Number = DEFAULT_HALF_LIFE_H): Double =
        doses.filter { it.utc <= atUtc && atUtc - it.utc <= LOOK_BACK_S }
            .sumOf { it.mg * 0.5.pow((atUtc - it.utc) / 3600.0 / halfLifeH.toDouble()) }

    data class Plan(
        val nowMg: Int,
        val bedtimeMg: Int,
        val bedtimeUtc: Long,
        /** Latest time for one more [drinkMg] drink, rounded down to 5 minutes; null when nothing more fits. */
        val cutoffUtc: Long?,
        val drinkMg: Int,
        /** What's already in you will still be over the limit at bedtime. */
        val overAlready: Boolean,
    )

    /**
     * [doses] = drinks so far; [bedtimeUtc] = tonight's bedtime (the start of the bedtime window); [drinkMg] = the
     * size of the next drink.
     */
    fun plan(doses: Collection<Dose>, nowUtc: Long, bedtimeUtc: Long, drinkMg: Int, halfLifeH: Number = DEFAULT_HALF_LIFE_H,
             limitMg: Double = BEDTIME_LIMIT_MG): Plan {
        val h = halfLifeH.toDouble()
        val atBed = level(doses, bedtimeUtc, h)
        val room = limitMg - atBed
        val cutoff = when {
            room <= 0 || drinkMg <= 0 -> null
            drinkMg <= room -> bedtimeUtc
            // drinkMg × 0.5^(Δ/h) = room  →  Δ = h × log2(drinkMg / room)
            else -> bedtimeUtc - (h * ln(drinkMg / room) / ln(2.0) * 3600).toLong()
        }?.let { it - Math.floorMod(it, 300L) }
        return Plan(level(doses, nowUtc, h).roundToInt(), atBed.roundToInt(), bedtimeUtc, cutoff, drinkMg, room <= 0)
    }
}
