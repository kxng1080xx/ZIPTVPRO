package com.ziptv.sources

import com.ziptv.plugins.runtime.PluginRuntime
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.URL
import kotlin.test.Test

// Which plugins of a Nuvio-format repo work in our QuickJS runtime. Skipped unless ZIPTV_PROBE=1.
class PluginRepoProbe {
    @Test fun yoruix() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        val base = "https://raw.githubusercontent.com/yoruix/nuvio-providers/main"
        val scrapers = JSONObject(URL("$base/manifest.json").readText()).getJSONArray("scrapers")
        val gate = Semaphore(4)
        runBlocking {
            (0 until scrapers.length()).map { scrapers.getJSONObject(it) }.filter { it.optBoolean("enabled", true) }.map { s ->
                async {
                    gate.withPermit {
                        val code = runCatching { URL("$base/${s.getString("filename")}").readText() }.getOrNull()
                        fun run(id: String, type: String, se: Int?, ep: Int?) = runCatching {
                            kotlinx.coroutines.runBlocking { withTimeoutOrNull(45_000) { PluginRuntime.executePlugin(code!!, id, type, se, ep, s.getString("id"), false) } }
                        }
                        val t0 = System.currentTimeMillis()
                        val movie = run("872585", "movie", null, null)
                        val t1 = System.currentTimeMillis()
                        val tv = run("1396", "tv", 1, 1)
                        val t2 = System.currentTimeMillis()
                        fun fmt(r: Result<List<PluginRuntimeResult>?>, ms: Long) = r.fold(
                            { l -> if (l == null) "TIMEOUT" else "${l.size} links ${ms / 1000}s" + (l.firstOrNull()?.let { " [${it.quality}] ${it.url.take(60)}" } ?: "") },
                            { e -> "ERR ${e.message?.take(80)}" })
                        "PROBE ${s.getString("name").padEnd(14)} movie=${fmt(movie, t1 - t0)} | tv=${fmt(tv, t2 - t1)}"
                    }
                }
            }.awaitAll().forEach { println(it) }
        }
    }

    /** Detail for the plugins that answered: names, and whether a mid-file request works (seeking / resume). */
    @Test fun yoruixDetail() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        val base = "https://raw.githubusercontent.com/yoruix/nuvio-providers/main/providers"
        for ((file, args) in listOf("moviesdrive.js" to listOf("872585", "movie"), "castle.js" to listOf("872585", "movie"),
                "vidlink.js" to listOf("1396", "tv"), "movieblast.js" to listOf("872585", "movie"), "uhdmovies.js" to listOf("872585", "movie"))) {
            val code = URL("$base/$file").readText()
            val tv = args[1] == "tv"
            val r = runBlocking { withTimeoutOrNull(90_000) { PluginRuntime.executePlugin(code, args[0], args[1], if (tv) 1 else null, if (tv) 1 else null, file, false) } }.orEmpty()
            println("PROBE == $file: ${r.size}")
            r.take(4).forEach { x ->
                val seek = runCatching {
                    val c = URL(x.url).openConnection() as java.net.HttpURLConnection
                    c.connectTimeout = 10_000; c.readTimeout = 10_000; c.instanceFollowRedirects = true
                    x.headers.orEmpty().forEach { (k, v) -> c.setRequestProperty(k, v) }
                    if (!x.url.contains(".m3u8")) c.setRequestProperty("Range", "bytes=20000000-20000999")
                    val code2 = c.responseCode
                    val ct = c.contentType
                    val head = if (ct?.contains("mpegurl", true) == true || x.url.contains(".m3u8")) c.inputStream.bufferedReader().readText().take(40).lines().joinToString(" ") else ""
                    "$code2 $ct ${c.getHeaderField("Content-Range") ?: ""} $head"
                }.getOrElse { "ERR ${it.message?.take(60)}" }
                println("PROBE   name=${x.name?.take(50)} | title=${x.title?.take(90)} | q=${x.quality} size=${x.size} | $seek")
            }
        }
    }

    @Test fun yoruixAnimeAndNames() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        val base = "https://raw.githubusercontent.com/yoruix/nuvio-providers/main/providers"
        val md = runBlocking { withTimeoutOrNull(90_000) { PluginRuntime.executePlugin(URL("$base/moviesdrive.js").readText(), "872585", "movie", null, null, "md", false) } }.orEmpty()
        md.filter { it.url.contains("hubcloud") || it.url.contains("r2.") || it.url.contains("fsl") }.distinctBy { it.url }.take(3).forEach { x ->
            val c = URL(x.url).openConnection() as java.net.HttpURLConnection
            c.requestMethod = "HEAD"; c.connectTimeout = 10_000; c.readTimeout = 10_000
            println("PROBE md file: ${c.getHeaderField("Content-Disposition") ?: "(no name) " + x.url.substringAfterLast('/').take(80)}")
        }
        for (f in listOf("hianime.js", "animepahe.js", "anizone.js", "kurage.js", "vidnestanime.js")) {
            val code = runCatching { URL("$base/$f").readText() }.getOrNull() ?: continue
            val r = runCatching { runBlocking { withTimeoutOrNull(60_000) { PluginRuntime.executePlugin(code, "209867", "tv", 1, 1, f, false) } } }
            println("PROBE anime $f: " + r.fold({ l -> if (l == null) "TIMEOUT" else "${l.size} links " + l.take(2).joinToString { "[${it.quality}] ${it.name?.take(30)} ${it.url.take(50)}" } }, { "ERR ${it.message?.take(60)}" }))
        }
    }

    @Test fun castleTiming() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        val code = URL("https://raw.githubusercontent.com/yoruix/nuvio-providers/main/providers/castle.js").readText()
        for ((id, type) in listOf("872585" to "movie", "693134" to "movie", "1396" to "tv")) {
            val t0 = System.currentTimeMillis()
            val r = runBlocking { withTimeoutOrNull(90_000) { PluginRuntime.executePlugin(code, id, type, if (type == "tv") 1 else null, if (type == "tv") 1 else null, "castle", false) } }
            println("PROBE castle $id: ${r?.size ?: "TIMEOUT"} links in ${(System.currentTimeMillis() - t0) / 1000}s " + r.orEmpty().take(3).joinToString { it.name.orEmpty().take(28) })
        }
    }

    /** End to end through Sources.lookup: the repo plugins show up next to the built-in scrapers. */
    @Test fun lookupIncludesRepoPlugins() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        AnimeSources.dir = dir
        println("PROBE plugins: " + runBlocking { AnimeSources.plugins() }.joinToString { it.name + if (it.anime) "(anime)" else "" })
        for ((label, call) in listOf("Oppenheimer" to Triple("872585", true, null as Int?), "Frieren S1E1" to Triple("209867", false, 1))) {
            val links = runBlocking { Sources.lookup(call.first, movie = call.second, season = call.third, episode = call.third).result.await() }
            println("PROBE $label: ${links.size} links; by source: " + links.groupBy { it.source.substringBefore(" ·") }.map { (k, v) -> "$k=${v.size}" }.joinToString())
        }
    }

    @Test fun manifestRead() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        for (u in listOf("https://raw.githubusercontent.com/yoruix/nuvio-providers/main/manifest.json",
                "https://raw.githubusercontent.com/cinema-os/CinemaOS-TV-App/cinemaos/plugins/cinemaos/manifest.json")) {
            val r = runCatching { URL(u).openConnection().apply { connectTimeout = 10_000; readTimeout = 20_000 }.getInputStream().bufferedReader().use { it.readText() } }
            println("PROBE read $u -> " + r.fold({ "${it.length} chars" }, { "ERR ${it::class.simpleName}: ${it.message}" }))
        }
    }

    /** Every enabled plugin of All-in-One-Nuvio: movie, TV episode and anime episode. */
    @Test fun allInOne() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        val base = "https://raw.githubusercontent.com/NuvioPlugin/All-in-One-Nuvio/main"
        val scrapers = JSONObject(URL("$base/manifest.json").readText()).getJSONArray("scrapers")
        val gate = Semaphore(6)
        runBlocking {
            (0 until scrapers.length()).map { scrapers.getJSONObject(it) }.filter { it.optBoolean("enabled", true) }.map { s ->
                async(kotlinx.coroutines.Dispatchers.IO) {
                    gate.withPermit {
                        val code = runCatching { URL("$base/${s.getString("filename")}").readText() }.getOrNull()
                            ?: return@withPermit "PROBE ${s.getString("id").padEnd(16)} NO CODE"
                        fun run(id: String, type: String, se: Int?, ep: Int?): String {
                            val t0 = System.currentTimeMillis()
                            val r = runCatching { kotlinx.coroutines.runBlocking { withTimeoutOrNull(40_000) { PluginRuntime.executePlugin(code, id, type, se, ep, s.getString("id"), false) } } }
                            val sec = (System.currentTimeMillis() - t0) / 1000
                            return r.fold({ l -> if (l == null) "T/O" else if (l.isEmpty()) "0" else "${l.size}(${sec}s ${l.first().quality})" }, { "ERR" })
                        }
                        "PROBE ${s.getString("id").padEnd(16)} movie=${run("872585", "movie", null, null)} tv=${run("1396", "tv", 1, 1)} anime=${run("209867", "tv", 1, 1)}"
                    }
                }
            }.awaitAll().forEach { println(it) }
        }
    }

    @Test fun allInOneDetail() {
        if (System.getenv("ZIPTV_PROBE") != "1") return
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "ziptv-probe").apply { mkdirs() }
        com.ziptv.plugins.configureDesktopQuickJs(dir)
        val base = "https://raw.githubusercontent.com/NuvioPlugin/All-in-One-Nuvio/main/providers"
        val cases = listOf("desiflix.js" to Triple("1396", "tv", 1),
            "desiflix.js" to Triple("872585", "movie", null), "movix.js" to Triple("872585", "movie", null), "purstream.js" to Triple("872585", "movie", null),
            "movix.js" to Triple("1396", "tv", 1))
        for ((file, c) in cases) {
            val code = runCatching { URL("$base/$file").readText() }.getOrNull() ?: continue
            val r = runBlocking { withTimeoutOrNull(60_000) { PluginRuntime.executePlugin(code, c.first, c.second, c.third, c.third, file, false) } }.orEmpty()
            println("PROBE == $file ${c.first}: ${r.size}")
            r.take(3).forEach { x ->
                val check = runCatching {
                    val con = URL(x.url).openConnection() as java.net.HttpURLConnection
                    con.connectTimeout = 10_000; con.readTimeout = 10_000
                    x.headers.orEmpty().forEach { (k, v) -> con.setRequestProperty(k, v) }
                    val hls = x.url.contains(".m3u8")
                    if (!hls) con.setRequestProperty("Range", "bytes=20000000-20000999")
                    val code2 = con.responseCode
                    val ct = con.contentType.orEmpty()
                    val peek = if (hls || ct.contains("mpegurl", true) || ct.contains("html", true)) con.inputStream.bufferedReader().readText().take(50).lines().joinToString(" ") else ""
                    "$code2 $ct ${con.getHeaderField("Content-Range") ?: ""} $peek"
                }.getOrElse { "ERR ${it.message?.take(50)}" }
                println(("PROBE   ${x.name?.take(40)} | ${x.title?.take(80)} | q=${x.quality} size=${x.size} | ${x.url.take(70)} | $check").lines().joinToString(" / "))
            }
        }
    }
}
