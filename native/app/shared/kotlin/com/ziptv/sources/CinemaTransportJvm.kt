package com.ziptv.sources

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.Dns
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The scrapers' HTTP transport on the apps: the app OkHttpClient (same DNS / socket factory / connection pool)
 * minus the interceptors that overwrite User-Agent / Accept-Language and the disk cache, so each scraper controls
 * its own headers. Samsung TV: tizenApp's CinemaTransportTv.kt (fetch).
 */
internal class CinemaTransport {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .dns(object : Dns { // IPv4 first; inline so desktop shares this file
            override fun lookup(hostname: String) = Dns.SYSTEM.lookup(hostname).sortedBy { if (it is Inet4Address) 0 else 1 }
        })
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * Performs a request and reads at most [maxBytes] of the body (then closes the connection, which is
     * what lets 1-byte / 64-byte Range probes avoid downloading multi-GB files). Returns null on any
     * network failure or timeout; coroutine cancellation propagates.
     */
    suspend fun fetch(
        url: String,
        headers: Map<String, String>,
        method: String,
        body: String?,
        timeoutMs: Long,
        maxBytes: Int
    ): CinemaResponse? {
        return try {
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (method == "POST") {
                val ct = headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value
                builder.post((body ?: "").toRequestBody(ct?.toMediaTypeOrNull()))
            } else if (method == "HEAD") {
                builder.head()
            } else {
                builder.get()
            }
            val call = client.newCall(builder.build())
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            val response = call.await()
            response.use { r ->
                val bytes = withContext(Dispatchers.IO) {
                    val source = r.body?.source() ?: return@withContext ByteArray(0)
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    var total = 0
                    val stream = source.inputStream()
                    while (total < maxBytes) {
                        val n = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.toByteArray()
                }
                CinemaResponse(r.code, r.headers.toMultimap().mapKeys { it.key.lowercase() }.mapValues { it.value.joinToString(", ") }, bytes, r.request.url.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) cont.resume(response) else response.close()
            }
        })
    }

}
