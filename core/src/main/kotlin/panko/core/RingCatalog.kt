package panko.core

/**
 * Which ring is which before connecting. A ring on its factory firmware advertises "Anko" followed by its Kmart
 * product number ("Anko43721207"), and the product number says the size and colour on the box, so the list of rings
 * nearby can say "Large, black" instead of a name nobody can tell apart.
 *
 * Only factory firmware says this: Panko's own firmware advertises "Panko Ring" on every ring, and a ring from another
 * seller has another name. Those have no entry, and the list shows the name as it is.
 */
object RingCatalog {
    enum class Size(val label: String) { SMALL("Small"), MEDIUM("Medium"), LARGE("Large") }
    enum class Colour(val label: String) { BLACK("black"), SILVER("silver"), ROSE_GOLD("rose gold") }

    data class Model(val product: String, val size: Size, val colour: Colour) {
        /** How it reads in a list: "Large, black". */
        val label: String get() = "${size.label}, ${colour.label}"
    }

    /**
     * Kmart's nine smart rings (kmart.com.au product pages, December 2026). Seen on real rings: 43721191, 43721207,
     * 43796298, 43796304 and 43796311. Kmart lists the Medium and Large of the third colour as "Gold" and the Small as
     * "Rose Gold"; the rings themselves are the same rose gold.
     */
    val MODELS: List<Model> = listOf(
        Model("43721184", Size.SMALL, Colour.BLACK),
        Model("43721191", Size.MEDIUM, Colour.BLACK),
        Model("43721207", Size.LARGE, Colour.BLACK),
        Model("43796274", Size.SMALL, Colour.SILVER),
        Model("43796281", Size.MEDIUM, Colour.SILVER),
        Model("43796298", Size.LARGE, Colour.SILVER),
        Model("43796304", Size.SMALL, Colour.ROSE_GOLD),
        Model("43796311", Size.MEDIUM, Colour.ROSE_GOLD),
        Model("43796328", Size.LARGE, Colour.ROSE_GOLD),
    )

    private val byProduct = MODELS.associateBy { it.product }
    private val advertised = Regex("""(?i)^\s*anko\s*(\d{8})\s*$""")

    /** The model a ring advertising [name] is, or null when the name doesn't say (Panko firmware, another seller). */
    fun fromName(name: String?): Model? =
        name?.let { advertised.find(it) }?.let { byProduct[it.groupValues[1]] }

    /**
     * Rough distance words from one signal strength reading (dBm), for telling two rings of the same model apart:
     * the one held against the phone reads clearly stronger than one a seat away. Only a guide ([Proximity] explains why).
     */
    fun nearness(dbm: Int): String = when {
        dbm >= -50 -> "right here"
        dbm >= -65 -> "close"
        dbm >= -80 -> "nearby"
        else -> "far"
    }
}
