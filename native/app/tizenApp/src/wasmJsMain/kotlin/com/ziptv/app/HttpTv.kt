package com.ziptv.app

// HttpJvm.kt's requests on the TV: the browser's fetch (it also undoes gzip itself).

internal suspend fun httpBytes(url: String, headers: Map<String, String> = emptyMap(), connectMs: Int = 10_000, readMs: Int = 15_000): ByteArray {
    val r = ziptv.compat.fetch(url, headers, timeoutMs = connectMs + readMs)
    if (r.status !in 200..299) throw HttpStatusException(r.status)
    return r.body
}

internal suspend fun httpPeek(url: String, headers: Map<String, String>): Pair<Int, String> = runCatching {
    ziptv.compat.fetch(url, mapOf("User-Agent" to "VLC/3.0.20", "Range" to "bytes=0-") + headers, timeoutMs = 5_000, maxBytes = 2048).let { it.status to it.body.decodeToString() }
}.getOrDefault(0 to "")

internal suspend fun httpText(url: String, headers: Map<String, String> = emptyMap(), connectMs: Int = 10_000, readMs: Int = 15_000): String =
    httpBytes(url, headers, connectMs, readMs).decodeToString()

internal suspend fun httpPost(url: String, body: String, contentType: String = "application/json", connectMs: Int = 10_000, readMs: Int = 20_000): Boolean =
    runCatching {
        ziptv.compat.fetch(url, mapOf("Content-Type" to contentType), "POST", body.encodeToByteArray(), connectMs + readMs).status in 200..299
    }.getOrDefault(false)
