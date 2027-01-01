@file:OptIn(ExperimentalWasmJsInterop::class)

package java.net

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

// java.net on the TV: parsing and encoding over the browser's URL. No blocking connections: the app's
// requests go through httpText/httpBytes (HttpTv.kt), so a direct HttpURLConnection fails like a dead network.

open class MalformedURLException(message: String? = null) : IOException(message)
open class URISyntaxException(input: String, reason: String) : Exception("$reason: $input")
open class SocketTimeoutException(message: String? = null) : IOException(message)
open class UnknownHostException(message: String? = null) : IOException(message)
open class ConnectException(message: String? = null) : IOException(message)

/** "href\nprotocol\nhost\nport\npathname\nsearch\nhash\nusername", or "" when [spec] doesn't parse. */
private fun jsParse(spec: String, base: String?): String = js("""(() => {
  try { const u = base == null ? new URL(spec) : new URL(spec, base);
    return [u.href, u.protocol, u.hostname, u.port, u.pathname, u.search, u.hash, u.username].join('\n'); } catch (e) { return ''; }
})()""")
private fun jsEncode(s: String): String = js("encodeURIComponent(s)")
private fun jsDecode(s: String): String = js("decodeURIComponent(s)")

private class Parsed(spec: String, base: String?) {
    val p = jsParse(spec, base).split('\n')
    val ok = p.size >= 8
    val href get() = p[0]; val protocol get() = p[1].removeSuffix(":"); val host get() = p[2].removePrefix("[").removeSuffix("]")
    val port get() = p[3].toIntOrNull() ?: -1; val path get() = p[4]; val query get() = p[5].removePrefix("?").ifEmpty { null }
    val fragment get() = p[6].removePrefix("#").ifEmpty { null }; val user get() = p[7].ifEmpty { null }
}

class URL private constructor(private val u: Parsed) {
    constructor(spec: String) : this(Parsed(spec, null).also { if (!it.ok) throw MalformedURLException("no protocol: $spec") })
    constructor(context: URL?, spec: String) : this(Parsed(spec, context?.toString()).also { if (!it.ok) throw MalformedURLException(spec) })

    val protocol: String get() = u.protocol
    val host: String get() = u.host
    val port: Int get() = u.port
    val defaultPort: Int get() = if (protocol == "https") 443 else 80
    val path: String get() = u.path
    val query: String? get() = u.query
    val file: String get() = u.path + (u.query?.let { "?$it" } ?: "")
    val ref: String? get() = u.fragment
    val authority: String get() = if (u.port >= 0) "${u.host}:${u.port}" else u.host
    val userInfo: String? get() = u.user
    fun toExternalForm() = u.href
    fun toURI() = URI(u.href)
    fun openConnection(): URLConnection = HttpURLConnection(this)
    fun openStream(): InputStream = openConnection().inputStream
    fun readText(): String = throw IOException("Blocking requests aren't available on this TV")
    fun readBytes(): ByteArray = throw IOException("Blocking requests aren't available on this TV")
    override fun toString() = u.href
    override fun equals(other: Any?) = other is URL && other.u.href == u.href
    override fun hashCode() = u.href.hashCode()
}

class URI(private val spec: String) : Comparable<URI> {
    constructor(scheme: String?, host: String?, path: String?, fragment: String?) :
        this(listOfNotNull(scheme?.let { "$it://" }, host, path, fragment?.let { "#$it" }).joinToString(""))
    private val u = Parsed(spec, null)
    val scheme: String? get() = if (u.ok) u.protocol else spec.substringBefore(':', "").ifEmpty { null }
    val host: String? get() = if (u.ok) u.host.ifEmpty { null } else null
    val port: Int get() = if (u.ok) u.port else -1
    val path: String? get() = if (u.ok) jsDecode(u.path) else spec
    val rawPath: String? get() = if (u.ok) u.path else spec
    val query: String? get() = u.query?.let { jsDecode(it) }
    val rawQuery: String? get() = u.query
    val fragment: String? get() = u.fragment
    val authority: String? get() = host?.let { if (port >= 0) "$it:$port" else it }
    val isAbsolute: Boolean get() = scheme != null
    fun resolve(other: String): URI = URI(Parsed(other, spec).let { if (it.ok) it.href else other })
    fun toURL() = URL(spec)
    fun toASCIIString() = u.href.ifEmpty { spec }
    override fun compareTo(other: URI) = toString().compareTo(other.toString())
    override fun toString() = spec
    override fun equals(other: Any?) = other is URI && other.spec == spec
    override fun hashCode() = spec.hashCode()
    companion object {
        fun create(s: String) = URI(s)
    }
}

object URLEncoder {
    /** application/x-www-form-urlencoded, as Java writes it: space -> '+', and ! ' ( ) ~ escaped. */
    fun encode(s: String, @Suppress("UNUSED_PARAMETER") enc: String = "UTF-8"): String =
        jsEncode(s).replace("%20", "+").replace("!", "%21").replace("'", "%27").replace("(", "%28").replace(")", "%29").replace("~", "%7E")
    fun encode(s: String, @Suppress("UNUSED_PARAMETER") charset: java.nio.charset.Charset): String = encode(s)
}

object URLDecoder {
    fun decode(s: String, @Suppress("UNUSED_PARAMETER") enc: String = "UTF-8"): String =
        try { jsDecode(s.replace('+', ' ')) } catch (e: Throwable) { throw IllegalArgumentException("URLDecoder: bad escape in $s") }
    fun decode(s: String, @Suppress("UNUSED_PARAMETER") charset: java.nio.charset.Charset): String = decode(s)
}

abstract class URLConnection(val url: URL) {
    var connectTimeout = 0
    var readTimeout = 0
    var doOutput = false
    var doInput = true
    var useCaches = true
    var instanceFollowRedirects = true
    open fun setRequestProperty(@Suppress("UNUSED_PARAMETER") key: String, @Suppress("UNUSED_PARAMETER") value: String) = Unit
    open fun addRequestProperty(key: String, value: String) = setRequestProperty(key, value)
    open fun getHeaderField(@Suppress("UNUSED_PARAMETER") name: String): String? = null
    open val contentType: String? get() = null
    open val contentLength: Int get() = -1
    open val contentLengthLong: Long get() = -1
    open val headerFields: Map<String?, List<String>> get() = emptyMap()
    open fun connect(): Unit = throw IOException("Blocking requests aren't available on this TV")
    open val inputStream: InputStream get() = throw IOException("Blocking requests aren't available on this TV")
    open val outputStream: OutputStream get() = throw IOException("Blocking requests aren't available on this TV")
}

open class HttpURLConnection(url: URL) : URLConnection(url) {
    var requestMethod = "GET"
    open val responseCode: Int get() = throw IOException("Blocking requests aren't available on this TV")
    open val responseMessage: String? get() = null
    open val errorStream: InputStream? get() = null
    fun disconnect() = Unit
    fun setChunkedStreamingMode(@Suppress("UNUSED_PARAMETER") n: Int) = Unit
    fun setFixedLengthStreamingMode(@Suppress("UNUSED_PARAMETER") n: Int) = Unit
    fun setFixedLengthStreamingMode(@Suppress("UNUSED_PARAMETER") n: Long) = Unit
    companion object {
        const val HTTP_OK = 200; const val HTTP_PARTIAL = 206; const val HTTP_MOVED_PERM = 301; const val HTTP_MOVED_TEMP = 302
        const val HTTP_NOT_MODIFIED = 304; const val HTTP_BAD_REQUEST = 400; const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403; const val HTTP_NOT_FOUND = 404; const val HTTP_INTERNAL_ERROR = 500
    }
}
