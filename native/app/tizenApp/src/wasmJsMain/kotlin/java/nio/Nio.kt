package java.nio.charset

/** Only what tells the byte codecs apart: latin1 (one byte per char) or UTF-8. */
class Charset(val name: String) {
    internal val latin = name.uppercase().let { it == "ISO-8859-1" || it == "LATIN1" || it == "US-ASCII" || it == "ASCII" }
    fun name() = name
    fun displayName() = name
    override fun toString() = name
    override fun equals(other: Any?) = other is Charset && other.name.equals(name, true)
    override fun hashCode() = name.uppercase().hashCode()
    companion object {
        fun forName(name: String) = Charset(name)
        fun defaultCharset() = Charset("UTF-8")
    }
}

object StandardCharsets {
    val UTF_8 = ziptv.compat.Charsets.UTF_8
    val ISO_8859_1 = ziptv.compat.Charsets.ISO_8859_1
    val US_ASCII = ziptv.compat.Charsets.US_ASCII
}
