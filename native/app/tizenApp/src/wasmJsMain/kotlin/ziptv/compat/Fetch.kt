@file:OptIn(ExperimentalWasmJsInterop::class)

package ziptv.compat

import kotlinx.coroutines.await
import kotlin.js.Promise

/** One answer from the browser's fetch (host.js fetchText). [headers]: names lower-cased. */
class FetchResult(val status: Int, val contentType: String, val headers: Map<String, String>, val body: ByteArray, val url: String)

private fun jsFetch(method: String, url: String, headers: String, body: String?, timeoutMs: Int, max: Int): Promise<JsAny> =
    js("ZiptvHost.fetchText(method, url, headers, body, timeoutMs, max)")
private fun jsStatus(o: JsAny): Int = js("o.status")
private fun jsType(o: JsAny): String = js("o.contentType")
private fun jsHeaders(o: JsAny): String = js("o.headers || '{}'")
private fun jsText(o: JsAny): String = js("o.text")
private fun jsUrl(o: JsAny): String = js("o.url || ''")
private fun jsQuote(s: String): String = js("JSON.stringify(s)")

/**
 * Through the app's service (service.js), which sends every header; without it the browser drops User-Agent,
 * Referer, Origin and Cookie. [maxBytes]: hang up after that many (0 = all). Follows redirects. Throws java.io.IOException when it can't connect or times out.
 */
suspend fun fetch(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", body: ByteArray? = null, timeoutMs: Int = 30_000, maxBytes: Int = 0): FetchResult {
    val h = headers.entries.joinToString(",", "{", "}") { jsQuote(it.key) + ":" + jsQuote(it.value) }
    val o = try {
        jsFetch(method, url, h, body?.latin1(), timeoutMs, maxBytes).await<JsAny>()
    } catch (e: Throwable) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        throw java.io.IOException(e.message ?: "Couldn't connect to the server")
    }
    val map = org.json.JSONObject(jsHeaders(o)).let { j -> j.keys().asSequence().associate { it.lowercase() to j.optString(it) } }
    return FetchResult(jsStatus(o), jsType(o), map, latin1(jsText(o)), jsUrl(o))
}
