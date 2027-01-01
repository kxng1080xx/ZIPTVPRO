package com.ziptv.sources

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import com.ziptv.app.DebugLog

// The CinemaOS built-in sources (ported from github.com/cinema-os/CinemaOS-Mobile, GPL-3.0).
// Everything else in this package is the scrapers as they were there; this file is ZIPTV's entry point.

/** One link a scraper found (the shape the CinemaOS scrapers return). */
data class PluginRuntimeResult(
    val title: String,
    val name: String? = null,
    val url: String,
    val quality: String? = null,
    val size: String? = null,
    val language: String? = null,
    val provider: String? = null,
    val type: String? = null,
    val seeders: Int? = null,
    val peers: Int? = null,
    val infoHash: String? = null,
    val headers: Map<String, String>? = null,
    val subtitles: List<PluginSubtitleResult>? = null,
    val formatText: String? = null,
)

data class PluginSubtitleResult(
    val url: String,
    val language: String,
    val name: String? = null,
    val headers: Map<String, String>? = null,
)

/** One search: [found] fills in as each source answers (the 4K badge, the Sources panel); [result] is the final list. */
class SourceSearch(val found: kotlinx.coroutines.flow.StateFlow<List<SourceLink>>, val result: Deferred<List<SourceLink>>)

/** A subtitle file that comes with a link (anime SUB streams): [label] "English", [lang] an ISO code when known. */
data class SubFile(val label: String, val lang: String?, val url: String, val headers: Map<String, String>)

/**
 * A playable link. [height] = 2160 for 4K, 1080, 720…, 0 = not stated. [audio] = "Japanese (Sub)", "English (Dub)"…
 * for anime links (the player's audio picker switches between them).
 */
data class SourceLink(
    val url: String, val headers: Map<String, String>, val height: Int, val source: String,
    val audio: String? = null, val subtitles: List<SubFile> = emptyList(),
    /** Audio languages the link says it has (ISO codes, e.g. "en", "hi"); empty = not stated. */
    val langs: Set<String> = emptySet(),
    val formats: List<String> = emptyList(),
    val fileSize: String? = null,
    val isProvider: Boolean = false,
    val heightAdvertised: Boolean = true,
    val sizeBytes: Long = 0L,
    val declaredBps: Long = 0L,
    val probedBps: Long = 0L,
    /** -1 = failed probe, 0 = unprobed, 1 = verified reachable. */
    val probeState: Int = 0,
    val requiredBps: Long = 0L,
    val sustainable: Boolean = true,
    /** The release / file name the source gave ("Show.S01E03.1080p.WEB-DL-GRP"); next episode looks for its sibling. */
    val release: String? = null,
) {
    /** 2 = has [lang], 1 = doesn't say (the provider's copies too: no head start), 0 = other languages only. */
    fun langTier(lang: String) = when {
        lang in langs -> 2
        langs.isEmpty() -> 1
        else -> 0
    }
    val hasKnownSize get() = sizeBytes > 0L
    /** Widescreen films are cropped: 3840x1600 is 4K, 1920x804 is 1080p. */
    val is4k get() = height >= 1600
    val isHd get() = height in 800 until 1600
    /** Scraper/provider family key ("4KHDHub", "Movy", "Your provider") for preferring same-cut rungs during ABR. */
    val family get() = source.substringBefore(" ·").trim()
}

/**
 * What this device shows and decodes smoothly. Auto plays the richest stream that fits: HDR/Dolby Vision only on
 * screens that show it, never a codec the device would decode in software (stutter) or Dolby Vision without the
 * HDR10 base layer on a non-DV screen (green/purple picture). Defaults = a PC: everything decodes, SDR picture.
 */
data class DeviceCaps(
    val screen4k: Boolean = false,
    val hdr10: Boolean = false,
    val hdr10Plus: Boolean = false,
    val hlg: Boolean = false,
    val dolbyVision: Boolean = false,
    val hevc10: Boolean = true,
    val av1: Boolean = true,
    /** 10-bit H.264 ("Hi10P", common in anime): no hardware decodes it. */
    val hi10p: Boolean = true,
) {
    val hdr get() = hdr10 || hdr10Plus || hlg || dolbyVision

    fun decodes(f: Collection<String>): Boolean {
        val hdrBase = "HDR10" in f || "HDR10+" in f || "HDR" in f || "HLG" in f
        return when {
            "VVC" in f -> false
            "AV1" in f && !av1 -> false
            "H.264" in f && "10-bit" in f -> hi10p
            ("HEVC" in f && "10-bit" in f || hdrBase || "Dolby Vision" in f) && "AV1" !in f && !hevc10 -> false
            "Dolby Vision" in f && !hdrBase && !dolbyVision -> false
            else -> true
        }
    }

    /** Short summary for the player's Info panel. */
    fun label(): String = listOfNotNull(
        if (screen4k) "4K" else "HD",
        when { dolbyVision -> "Dolby Vision"; hdr10Plus -> "HDR10+"; hdr10 -> "HDR10"; hlg -> "HLG"; else -> null },
    ).joinToString(" · ")
}

object Sources {
    private val http by lazy { CinemaHttp() }

    /** Hindmoviez, VegaMovies and DesiFlix left out (mostly Indian films). HdHub, 4KHDHub, HDhub4u and Movies4u stay: their
     *  Hollywood releases are English or dual audio, and the player picks the English track. */
    private val scrapers: List<CinemaScraper> by lazy {
        listOf(
            MovyScraper(http), HdHubScraper(http), WingScraper(http), MovieBoxScraper(http),
            FourKHdHubScraper(http), HdHub4uScraper(http), Movies4uScraper(http),
            VidlinkScraper(http), VidnestScraper(http), NetMovieScraper(http),
        )
    }

    /** The lineup owns the lookup so leaving the title cancels its scraper jobs. */
    suspend fun lookup(tmdbId: String, movie: Boolean, season: Int?, episode: Int?): SourceSearch {
        val found = kotlinx.coroutines.flow.MutableStateFlow<List<SourceLink>>(emptyList())
        val result = CoroutineScope(currentCoroutineContext()).async(Dispatchers.IO) {
            try {
                find(CinemaScrapeRequest(tmdbId, if (movie) "movie" else "tv", season ?: 1, episode ?: 1), found)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                found.value
            }
        }
        return SourceSearch(found, result)
    }

    private const val EARLY_MS = 12_000L
    private const val MAX_MS = 27_000L

    private val AUDIO = Regex("""\b(dub|sub|dual)\b""", RegexOption.IGNORE_CASE)

    /** "Anikoto · DUB": the source's short name, plus sub/dub when the link says (anime has both). */
    private fun links(name: String, results: List<PluginRuntimeResult>, anime: Boolean = false) = results
        .filter { r -> r.url.startsWith("http") && r.infoHash == null }
        .map { r ->
            val audio = AUDIO.find(listOfNotNull(r.name, r.title, r.language).joinToString(" "))?.value?.uppercase()
            val (_, gb) = CinemaKit.parseSize(r.size.orEmpty())
            val h = CinemaKit.qualityNum(listOfNotNull(r.quality, r.title, r.name).joinToString(" "))
            SourceLink(
                r.url, r.headers.orEmpty(), h,
                listOfNotNull(name.substringAfter("· ").trim(), audio).joinToString(" · "),
                audio = if (anime) animeAudio(r) else null,
                subtitles = r.subtitles.orEmpty().map { s -> subFile(s) },
                formats = SourceFormat.parse(listOfNotNull(r.formatText ?: r.title, r.name, r.quality).joinToString(" ")),
                fileSize = r.size?.trim()?.takeIf { it.isNotEmpty() },
                langs = SourceLanguage.parse(listOfNotNull(r.language, r.name, r.title).joinToString(" ")).codes,
                heightAdvertised = h > 0,
                sizeBytes = if (gb > 0.0) (gb * 1_073_741_824.0).toLong() else 0L,
                release = r.title?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
        // One file listed twice under fresh tokens (Reanime's HD-1/HD-2 both point at one flixcloud file): same
        // host + path, release and size. Only when both are known, so bare /stream?id= links never merge.
        .distinctBy { l -> if (l.release != null && l.fileSize != null) listOf(l.url.substringBefore('?'), l.release, l.fileSize) else l.url }

    private val PROVIDER_TAG = Regex(
        """^\s*(?:\[\s*([a-z]{2,6})\s*]|\|\s*([a-z]{2,6})\s*\||([a-z]{2,6})\s*(?::|\s-\s))\s*""",
        RegexOption.IGNORE_CASE,
    )

    private fun providerLangs(rawTitle: String): Set<String> {
        val out = LinkedHashSet(SourceLanguage.parse(rawTitle).codes)
        val tag = PROVIDER_TAG.find(rawTitle)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }?.lowercase()
        when (tag) {
            "en", "eng", "us", "usa", "uk", "ca" -> out += "en"
            "fr", "fre", "fra", "vf", "vff", "vfq", "vostfr" -> out += "fr"
            "es", "esp", "lat", "latam" -> out += "es"
            "pt", "por", "br", "ptbr" -> out += "pt"
            "de", "ger", "deu" -> out += "de"
            "it", "ita" -> out += "it"
            "ru", "rus" -> out += "ru"
            "ar", "ara" -> out += "ar"
            "tr", "tur" -> out += "tr"
            "nl", "nld", "dut" -> out += "nl"
            "pl", "pol" -> out += "pl"
            "hi", "hin" -> out += "hi"
        }
        return out
    }

    /** Wraps an IPTV provider VOD copy as a normal [SourceLink] so Auto ranks provider + scrapers in one unified pool. */
    fun providerLink(url: String, rawTitle: String, label: String = "Your provider"): SourceLink {
        val advertised = SourceFormat.nameHeight(rawTitle)
        // Standard Xtream VOD without an explicit 4K/720p/SD tag is typically 1080p, so place it in the 1080p rung.
        val height = if (advertised > 0) advertised else 1080
        return SourceLink(
            url = url,
            headers = emptyMap(),
            height = height,
            source = label,
            formats = SourceFormat.parse(rawTitle),
            langs = providerLangs(rawTitle),
            isProvider = true,
            heightAdvertised = advertised > 0,
        )
    }

    /** CinemaOS's anime audio label: "Japanese (Sub)", "English (Dub)", "Hindi (Dub)"… null = can't tell. */
    private fun animeAudio(r: PluginRuntimeResult): String? {
        val info = SourceLanguage.parse(listOfNotNull(r.language, r.name, r.title).joinToString(" "))
        val code = info.primary ?: return null
        val suffix = when (info.kind) {
            StreamAudioKind.DUB -> "Dub"
            StreamAudioKind.SUB -> "Sub"
            StreamAudioKind.ORIGINAL -> if (code == "ja") "Sub" else "Original"
            else -> if (code == "ja") "Sub" else "Dub"
        }
        return "${SourceLanguage.labelOf(code)} ($suffix)"
    }

    /** "…/subtitles/eng-2.vtt" with no language given -> "English" (from the file name's ISO 639-2 code). */
    private fun subFile(s: PluginSubtitleResult): SubFile {
        val given = s.language.takeIf { it.isNotBlank() && !it.equals("Unknown", true) }
        val code = given?.takeIf { it.length in 2..3 } ?: Regex("""(?:^|[/_.-])([a-z]{3})(?:-\d+)?\.(?:vtt|srt|ass)""").find(s.url.substringBefore('?'))?.groupValues?.get(1)
        val fromCode = code?.let { java.util.Locale.forLanguageTag(if (it == "ger") "de" else if (it == "fre") "fr" else if (it == "chi") "zh" else it).getDisplayLanguage(java.util.Locale.ENGLISH) }
            ?.takeIf { it.isNotBlank() && !it.equals(code, true) }
        val label = (s.name?.takeIf { it.isNotBlank() && !it.equals("Unknown", true) } ?: given?.takeIf { it.length > 3 } ?: fromCode ?: code?.uppercase() ?: "Subtitles")
        return SubFile(label, code, s.url, s.headers.orEmpty())
    }

    private const val ANIME_MAX_MS = 45_000L // the JS anime sources chain several lookups

    private suspend fun find(req: CinemaScrapeRequest, found: kotlinx.coroutines.flow.MutableStateFlow<List<SourceLink>>): List<SourceLink> = coroutineScope {
        fun report(l: List<SourceLink>) = l.also { if (it.isNotEmpty()) found.update { cur -> (cur + it).distinctBy { x -> x.url } } }
        val start = System.currentTimeMillis()
        fun secs() = "%.1fs".format((System.currentTimeMillis() - start) / 1000.0)
        // Tagged: searches overlap (details page, player, TV page).
        val tag = "  [${req.tmdbId}${if (req.isMovie) "" else " S${req.season}E${req.episode}"}]"
        fun log(m: String) = DebugLog.add("$tag $m")
        /** Runs one source and logs what it gave (or why not): the device's debug log on /connect. */
        suspend fun logged(name: String, block: suspend () -> List<PluginRuntimeResult>): List<PluginRuntimeResult> = try {
            block().also { log("$name: ${it.size} in ${secs()}") }
        } catch (c: kotlinx.coroutines.CancellationException) {
            // A source's own timeout is a CancellationException too: only rethrow when this search was cancelled.
            if (!currentCoroutineContext().isActive) { log("$name: cut off at ${secs()}"); throw c }
            log("$name: timed out at ${secs()}"); emptyList()
        } catch (e: Exception) {
            log("$name: error at ${secs()}: ${e.message ?: e.javaClass.simpleName}"); emptyList()
        }
        // Anime (arm.haglund.dev knows the TMDB id): the CinemaOS anime sources first, then the regular ones.
        // arm.haglund.dev not answering = maybe anime: run the anime sources too rather than miss the episode.
        val known = runCatching { http.isAnimeTmdb(req.tmdbId) }.getOrNull()
        val anime = known != false
        log("${req.mediaType}, anime: ${known ?: "unknown (arm.haglund.dev didn't answer)"}")
        // Plugin scripts may need downloading: only anime waits for them, everything else starts its scrapers at once.
        val all = async { runCatching { AnimeSources.plugins() }.getOrDefault(emptyList()) }
        val plugins = if (anime) all.await().filter { it.anime } else emptyList()
        if (anime && plugins.isEmpty()) log("no anime source scripts (download failed, none saved)")
        // Long-running shows: the same episode by MAL id + overall number (worked out once, only if needed).
        val overall = lazy {
            async(Dispatchers.IO) {
                if (req.isMovie) null else AnimeSources.overall(req.tmdbId, req.season, req.episode)
                    .also { log("overall episode: ${it?.let { (id, ep) -> "$id ep $ep" } ?: "none"}") }
            }
        }
        val pluginJobs = plugins.map { p ->
            async {
                val byTmdb = suspend { logged(p.name) { AnimeSources.run(p, req.tmdbId, req.isMovie, req.season.takeIf { !req.isMovie }, req.episode.takeIf { !req.isMovie }) } }
                // The anime sites index by MAL id + overall number: one run instead of a TMDB run that finds nothing past
                // season 1 (half the script work on slow devices). arm.haglund.dev down = no mapping coming: TMDB first.
                val mapped = if (req.isMovie || known == null) null else overall.value.await()
                val r = if (mapped == null) byTmdb().ifEmpty {
                    overall.value.await()?.let { (id, ep) -> logged("${p.name} by $id") { AnimeSources.run(p, id, false, null, ep) } }.orEmpty()
                } else logged("${p.name} by ${mapped.first}") { AnimeSources.run(p, mapped.first, false, null, mapped.second) }.ifEmpty { byTmdb() }
                report(links(p.name, r, anime = true))
            }
        }
        // Movie/TV plugins (Nuvio-format repos) run for every title, next to the built-in scrapers, once their scripts are in.
        val generalJobs = listOf(async {
            all.await().filter { !it.anime }.map { p ->
                async { report(links(p.name, logged(p.name) { AnimeSources.run(p, req.tmdbId, req.isMovie, req.season.takeIf { !req.isMovie }, req.episode.takeIf { !req.isMovie }) })) }
            }.awaitAll().flatten()
        })
        val scraperJobs = scrapers.map { s ->
            async {
                val r = logged(s.name) { withTimeoutOrNull(s.budgetMs) { s.getStreams(req) } ?: error("over its ${s.budgetMs / 1000}s budget") }
                report(links(s.name, r))
            }
        }
        val jobs = pluginJobs + generalJobs + scraperJobs
        val max = if (anime) ANIME_MAX_MS else MAX_MS
        while (true) {
            val t = System.currentTimeMillis() - start
            if (jobs.all { it.isCompleted } || t > max) break
            // Movies/TV: stop early once something answered. Anime: no early stop — the first anime source's links
            // often turn out dead, and the others are the fallback (the player starts on the first link anyway).
            if (!anime && t > EARLY_MS && jobs.any { it.isCompleted && it.getCompleted().isNotEmpty() }) break
            delay(250)
        }
        val done = jobs.filter { it.isCompleted }.flatMap { it.getCompleted() }.distinctBy { it.url } // priority order kept
        log("found ${done.size} links in ${secs()}${if (jobs.all { it.isCompleted }) "" else " (stopped waiting for the rest)"}")
        jobs.forEach { it.cancel() }
        done
    }

    internal fun preferredAutoSource(ranked: List<SourceLink>, audioLanguage: String, caps: DeviceCaps = DeviceCaps()): SourceLink? {
        val first = ranked.firstOrNull() ?: return null
        val languageMatches = ranked.filter { it.langTier(audioLanguage) == first.langTier(audioLanguage) }
        // Within the best quality on offer only: one link that looks slow is no reason to drop to 720p.
        val best = languageMatches.firstOrNull { it.sustainable && rung(it) == rung(first) && caps.decodes(it.formats) == caps.decodes(first.formats) } ?: first
        if (!best.is4k) return best
        // Keep 4K when a lighter known encode fits. Unknown bitrates are resolution-based guesses.
        return languageMatches.filter {
            it.is4k && it.sustainable == best.sustainable && it.hasKnownSize == best.hasKnownSize &&
                it.probeState == best.probeState && caps.decodes(it.formats) == caps.decodes(best.formats) &&
                (it.sizeBytes > 0 || it.declaredBps > 0)
        }.minByOrNull { it.requiredBps } ?: best
    }

    /**
     * Best first via the Rust core's `lineupSources` engine (with a pure-Kotlin mirror fallback for unit tests
     * running without the native library): reachable links first, chosen audio language first, screen-capped
     * highest quality first (4K on 4K screens, 1080p on HD screens), then host sustainability & format richness.
     */
    fun ranked(
        links: List<SourceLink>,
        screen4k: Boolean,
        lang: String = "en",
        durationSecs: Int = 0,
        bandwidthBps: Long = 0L,
        caps: DeviceCaps = DeviceCaps(screen4k = screen4k),
    ): List<SourceLink> {
        // +20: the core takes an unsigned score, and HDR on an SDR screen scores below zero.
        fun formatScore(l: SourceLink) = (SourceFormat.score(l.formats, caps) + 20).coerceAtLeast(0)
        if (links.isEmpty()) return emptyList()
        val unique = links.distinctBy { it.url }
        val byUrl = unique.associateBy { it.url }
        val candidates = unique.mapIndexed { idx, l ->
            com.ziptv.core.SourceCandidate(
                url = l.url,
                height = l.height.coerceAtLeast(0).toUInt(),
                langTier = l.langTier(lang).toUByte(),
                formatScore = formatScore(l).toUInt(),
                sizeBytes = l.sizeBytes.coerceAtLeast(0L).toULong(),
                declaredBps = l.declaredBps.coerceAtLeast(0L).toULong(),
                probedBps = l.probedBps.coerceAtLeast(0L).toULong(),
                probeState = l.probeState.coerceIn(-1, 1).toByte(),
                isProvider = l.isProvider,
                order = idx.toUInt(),
            )
        }
        val rustRanked = runCatching {
            com.ziptv.core.lineupSources(
                candidates,
                screen4k,
                durationSecs.coerceAtLeast(0).toUInt(),
                bandwidthBps.coerceAtLeast(0L).toULong(),
            )
        }.getOrNull()
        val ranked = if (rustRanked != null) {
            rustRanked.mapNotNull { r ->
                byUrl[r.url]?.copy(requiredBps = r.requiredBps.toLong(), sustainable = r.sustainable)
            }
        } else {
            unique.map { l ->
                val req = defaultRequiredBps(l, durationSecs)
                val eff = if (l.probedBps > 0L) l.probedBps else bandwidthBps
                val fit = if (eff <= 0L) 1 else if (eff >= req) 2 else 0
                Triple(l.copy(requiredBps = req, sustainable = fit != 0 && l.probeState >= 0), fit, formatScore(l))
            }.sortedWith(
                compareByDescending<Triple<SourceLink, Int, Int>> { it.first.probeState >= 0 }
                    .thenByDescending { it.first.langTier(lang) }
                    .thenByDescending { caps.decodes(it.first.formats) }
                    .thenBy { quality(it.first, screen4k) }
                    .thenByDescending { it.second }
                    .thenByDescending { it.first.probeState }
                    .thenByDescending { it.first.height }
                    .thenByDescending { it.third }
            ).map { it.first }
        }
        // Stable sort keeps the core's host and format ordering inside each size group.
        return ranked.sortedWith(
            compareByDescending<SourceLink> { it.probeState >= 0 }
                // Known to be in another language only: last. One that doesn't say usually has the right one too.
                .thenByDescending { it.langTier(lang) > 0 }
                // A stream this device can't decode smoothly (or shows in wrong colours) only plays when nothing else does.
                .thenByDescending { caps.decodes(it.formats) }
                // Every 4K link (4K screens), then every 1080p one, and only then 720p.
                .thenBy { quality(it, screen4k) }
                .thenByDescending { it.langTier(lang) }
                .thenByDescending { it.sustainable }
                .thenByDescending { it.hasKnownSize }
        )
    }

    private fun defaultRequiredBps(l: SourceLink, durationSecs: Int): Long {
        if (l.declaredBps > 0L) return (l.declaredBps * 5L / 4L).coerceAtLeast(800_000L)
        if (l.sizeBytes > 0L) {
            val dur = if (durationSecs >= 180) durationSecs.toLong() else 6_000L
            return ((l.sizeBytes * 8L / dur) * 5L / 4L).coerceIn(800_000L, 120_000_000L)
        }
        return when {
            l.height >= 2160 -> 20_000_000L
            l.height >= 1440 -> 11_000_000L
            l.height >= 1080 -> 6_500_000L
            l.height >= 720 -> 3_000_000L
            l.height > 0 -> 1_500_000L
            else -> 5_000_000L
        }
    }

    private fun quality(l: SourceLink, screen4k: Boolean): Int {
        val h = l.height
        return when {
            screen4k && l.is4k -> 0
            l.isHd -> 1
            h in 720 until 1080 -> 2
            l.is4k -> 3
            h == 0 -> 4
            else -> 5
        }
    }

    /** 4K, 1080p, or less: links on the same rung are tried one after the other before going down. */
    internal fun rung(l: SourceLink) = if (l.is4k) 2 else if (l.isHd) 1 else 0
}
