package com.ziptv.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

// The small web requests (Cinemeta rows, skip times, subtitles, sports, fillers, plugin scripts, the debug log).
// Apps: blocking HttpURLConnection on the IO dispatcher. Samsung TV: fetch (tizenApp's HttpTv.kt, same names).

/** GET [url]. Throws [HttpStatusException] for a non-2xx answer, IOException when it can't connect. */
internal suspend fun httpBytes(url: String, headers: Map<String, String> = emptyMap(), connectMs: Int = 10_000, readMs: Int = 15_000): ByteArray =
    withContext(Dispatchers.IO) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = connectMs; c.readTimeout = readMs
        headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            if (c.responseCode !in 200..299) throw HttpStatusException(c.responseCode)
            val s = if (c.contentEncoding == "gzip") java.util.zip.GZIPInputStream(c.inputStream) else c.inputStream
            s.use { it.readBytes() }
        } finally { c.disconnect() }
    }

/** What a link's host answers when the whole file is asked for, as a player does: status and the first 2 KB. 0 = no answer. */
internal suspend fun httpPeek(url: String, headers: Map<String, String>): Pair<Int, String> = withContext(Dispatchers.IO) {
    runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 3_000; c.readTimeout = 3_000
        (mapOf("User-Agent" to "VLC/3.0.20", "Range" to "bytes=0-") + headers).forEach { (k, v) -> c.setRequestProperty(k, v) }
        try {
            val code = c.responseCode
            val buf = ByteArray(2048)
            val n = runCatching { (if (code >= 400) c.errorStream else c.inputStream)?.read(buf) ?: 0 }.getOrDefault(0)
            code to String(buf, 0, n.coerceAtLeast(0), Charsets.UTF_8)
        } finally { c.disconnect() }
    }.getOrDefault(0 to "")
}

internal suspend fun httpText(url: String, headers: Map<String, String> = emptyMap(), connectMs: Int = 10_000, readMs: Int = 15_000): String =
    httpBytes(url, headers, connectMs, readMs).toString(Charsets.UTF_8)

/** POST [body]; true = 2xx. Never throws for a network failure (false). */
internal suspend fun httpPost(url: String, body: String, contentType: String = "application/json", connectMs: Int = 10_000, readMs: Int = 20_000): Boolean =
    withContext(Dispatchers.IO) {
        runCatching {
            (URL(url).openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; doOutput = true; connectTimeout = connectMs; readTimeout = readMs
                setRequestProperty("Content-Type", contentType)
                outputStream.use { it.write(body.toByteArray()) }
                (responseCode in 200..299).also { disconnect() }
            }
        }.getOrDefault(false)
    }
