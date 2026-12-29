package panko.core

/**
 * Names you give your own rings ("Black medium", "Spare"). Panko's firmware advertises "Panko Ring" on every ring, so
 * two flashed rings can't be told apart by what they say; a name kept on the phone against the ring's address can.
 *
 * The names never go to the ring: they stay with the app, one per address, and outlive "Forget this ring" so a ring you
 * come back to is still called what you called it.
 */
object RingNames {
    const val MAX = 24

    /** A typed name made safe to keep and show: one line, single spaces, at most [MAX] characters; null when empty. */
    fun clean(raw: String?): String? =
        raw?.replace(Regex("""[\p{Cntrl}\s]+"""), " ")?.trim()?.take(MAX)?.trim()?.ifEmpty { null }

    /** Addresses compare without regard to case or stray spaces. */
    fun key(address: String): String = address.trim().uppercase()

    fun of(names: Map<String, String>, address: String?): String? = address?.let { names[key(it)] }

    /** [names] with [address] called [name]; an empty name takes the ring's name away. */
    fun with(names: Map<String, String>, address: String, name: String?): Map<String, String> {
        val n = clean(name)
        return if (n == null) names - key(address) else names + (key(address) to n)
    }

    /** One "ADDRESS=name" line per ring. */
    fun encode(names: Map<String, String>): String = names.entries.joinToString("\n") { "${it.key}=${it.value}" }

    fun decode(text: String?): Map<String, String> = text.orEmpty().lineSequence().mapNotNull { line ->
        val i = line.indexOf('=')
        val name = if (i > 0) clean(line.substring(i + 1)) else null
        if (name == null) null else key(line.substring(0, i)) to name
    }.toMap()
}
