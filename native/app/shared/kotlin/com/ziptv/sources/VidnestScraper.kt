package com.ziptv.sources

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Port of yoruix/nuvio-providers vidnest.js (same as /play's): six Vidnest servers asked at once; answers may be
 * AES-GCM encrypted (tried locally with the base64 passphrase as key and a 12-byte IV in front, else the provider's
 * decrypt service). CDNs that check Origin/Referer get them as playback headers (the JS wraps those in a proxy).
 */
class VidnestScraper(private val http: CinemaHttp) : CinemaScraper {
    override val id = "nuvio-vidnest"
    override val name = "Vidnest"
    override val description = "Vidnest HLS / MP4 streams (English)"
    override val budgetMs = 16_000L

    override suspend fun getStreams(req: CinemaScrapeRequest): List<PluginRuntimeResult> {
        if (!Regex("^\\d+$").matches(req.tmdbId)) return emptyList()
        val kind = if (req.isMovie) "movie" else "tv"
        val tail = if (req.isMovie) "" else "/${req.season}/${req.episode}"
        val found = coroutineScope {
            SERVERS.map { srv ->
                async {
                    val q = if (srv == "flixhq") "?server=upcloud" else ""
                    var d = http.json("$BASE/$srv/$kind/${req.tmdbId}$tail$q", API_HEADERS, 8_000) ?: return@async emptyList()
                    if (d.optBoolean("encrypted") && d.str("data") != null) d = decrypt(d.getString("data")) ?: return@async emptyList()
                    sources(d).map { srv to it }
                }
            }.awaitAll().flatten()
        }
        return found.distinctBy { it.second.first }.map { (srv, s) ->
            val (url, lang) = s
            val h = Regex("(\\d{3,4})p").find(url)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val q = if (h > 0) "${h}p" else "Auto"
            PluginRuntimeResult(
                name = "$q · $srv", title = "Vidnest · $srv · $q", url = url, quality = q, language = lang ?: "English", provider = "Vidnest",
                type = if (Regex("\\.mp4(\\?|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)) "mp4" else "hls",
                headers = playbackHeaders(url),
            )
        }
    }

    /** url to language, from the shapes the servers answer with. */
    private fun sources(d: JSONObject): List<Pair<String, String?>> {
        val list: JSONArray = d.optJSONArray("sources") ?: d.optJSONArray("streams")
            ?: return listOfNotNull((d.str("url") ?: (d.opt("data") as? String))?.let { it to null })
        return (0 until list.length()).mapNotNull { i ->
            val x = list.optJSONObject(i) ?: return@mapNotNull null
            val u = x.str("file") ?: x.str("url") ?: x.str("src") ?: x.str("link") ?: return@mapNotNull null
            if (u.startsWith("http")) u to x.str("language") else null
        }
    }

    private fun playbackHeaders(url: String): Map<String, String> {
        val origin = when {
            url.contains("lethe399key.com") -> "https://lethe399key.com"
            url.contains("flashstream.cc") || url.contains("streamsvr/") || url.contains("/pl/") || url.contains("rogflix") -> "https://flashstream.cc"
            else -> return mapOf("User-Agent" to UA)
        }
        return mapOf("User-Agent" to UA, "Origin" to origin, "Referer" to "$origin/")
    }

    private suspend fun decrypt(data: String): JSONObject? {
        runCatching {
            val raw = Base64.decode(data, Base64.DEFAULT)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(Base64.decode(KEY, Base64.DEFAULT), "AES"), GCMParameterSpec(128, raw, 0, 12))
            return JSONObject(String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8))
        }
        val body = JSONObject().put("encryptedData", data).put("passphrase", KEY).toString()
        val r = http.fetch(DECRYPT, mapOf("Content-Type" to "application/json"), method = "POST", body = body, timeoutMs = 8_000) ?: return null
        return runCatching { JSONObject(JSONObject(r.text).getString("decrypted")) }.getOrNull()
    }

    private companion object {
        const val BASE = "https://first.vidnest.fun"
        const val DECRYPT = "https://aesdec.nuvioapp.space/decrypt"
        const val KEY = "A7kP9mQeXU2BWcD4fRZV+Sg8yN0/M5tLbC1HJQwYe6o="
        const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/137.0.0.0 Safari/537.36"
        val SERVERS = listOf("hollymoviehd", "primesrc", "ophim", "flixhq", "vidlink", "rogflix")
        val API_HEADERS = mapOf("User-Agent" to UA, "Accept" to "*/*", "Origin" to "https://vidnest.fun", "Referer" to "https://vidnest.fun/")
    }
}
