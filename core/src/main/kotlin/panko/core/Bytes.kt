package panko.core

/** Small byte helpers shared by the encoder and decoder. Every multi-byte field on this ring is little-endian. */
object Bytes {
    fun u8(b: ByteArray, i: Int): Int = if (i < b.size) b[i].toInt() and 0xFF else 0

    fun u16(b: ByteArray, i: Int): Int = u8(b, i) or (u8(b, i + 1) shl 8)

    fun s16(b: ByteArray, i: Int): Int = u16(b, i).toShort().toInt()

    fun u32(b: ByteArray, i: Int): Long =
        (u8(b, i).toLong()) or (u8(b, i + 1).toLong() shl 8) or
            (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 3).toLong() shl 24)

    fun putU32(b: ByteArray, i: Int, v: Long) {
        b[i] = (v and 0xFF).toByte()
        b[i + 1] = ((v shr 8) and 0xFF).toByte()
        b[i + 2] = ((v shr 16) and 0xFF).toByte()
        b[i + 3] = ((v shr 24) and 0xFF).toByte()
    }

    fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) {
            val v = x.toInt() and 0xFF
            sb.append(HEX[v shr 4]).append(HEX[v and 0xF])
        }
        return sb.toString()
    }

    /** Parses hex with optional spaces, colons or dashes. Throws IllegalArgumentException on bad input. */
    fun parseHex(s: String): ByteArray {
        val clean = s.filter { !it.isWhitespace() && it != ':' && it != '-' }.lowercase()
        require(clean.length % 2 == 0) { "Odd number of hex digits" }
        require(clean.all { it in '0'..'9' || it in 'a'..'f' }) { "Not a hex string" }
        return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private const val HEX = "0123456789abcdef"
}
