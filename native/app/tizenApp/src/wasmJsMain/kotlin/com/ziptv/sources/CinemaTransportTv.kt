package com.ziptv.sources

import kotlinx.coroutines.CancellationException

/** CinemaTransportJvm.kt on the TV: through the app's service. */
internal class CinemaTransport {
    suspend fun fetch(url: String, headers: Map<String, String>, method: String, body: String?, timeoutMs: Long, maxBytes: Int): CinemaResponse? =
        try {
            val r = ziptv.compat.fetch(url, headers, method, body?.encodeToByteArray(), timeoutMs.toInt(), maxBytes)
            CinemaResponse(r.status, r.headers, r.body, r.url.ifEmpty { url })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
}
