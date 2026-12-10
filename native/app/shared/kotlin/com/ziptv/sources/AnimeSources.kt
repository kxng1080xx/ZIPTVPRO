package com.ziptv.sources

import com.ziptv.plugins.runtime.PluginRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.URL

/**
 * The JavaScript plugin sources, run in QuickJS (com.ziptv.plugins, ported from Nuvio): the CinemaOS anime sources
 * (MegaPlay, Anikoto, AnimeSalt, AnimeWorld, KickAssAnime) plus picked plugins from Nuvio-format repos. The scripts
 * are downloaded once and refreshed every 6 h (so a repo's fixes arrive without an app update); the last copy keeps
 * working offline.
 */
object AnimeSources {
    /** [only] = plugin ids to use (null = all enabled); [anime] = the plugin is an anime source (else movies/TV). */
    private class Repo(val manifest: String, val folder: String, val only: Set<String>?, val anime: (String) -> Boolean)

    private val REPOS = listOf(
        Repo("https://raw.githubusercontent.com/cinema-os/CinemaOS-TV-App/cinemaos/plugins/cinemaos/manifest.json", "plugins", null) { true },
        // yoruix/nuvio-providers (GPL-3): only the plugins that answered in our runtime when checked (Dec 2026); the
        // others were dead, rate-limited, Telugu-only, unresolved gate pages, or couldn't be verified as the right title.
        Repo("https://raw.githubusercontent.com/yoruix/nuvio-providers/main/manifest.json", "plugins-yoruix", setOf("castle", "kurage")) { it == "kurage" },
    )
    private const val REFRESH_MS = 6 * 60 * 60_000L
    /** A repo that gave nothing (offline, never downloaded) is asked again after this, not on every lookup. */
    private const val RETRY_MS = 10 * 60_000L

    /** Where the scripts are kept (the app's data folder); set at startup. */
    @Volatile var dir: File? = null

    class Plugin(val id: String, val name: String, val types: List<String>, val code: String, val anime: Boolean)

    /** Per repo (by manifest URL): when it was loaded and what it gave. */
    private val loaded = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Plugin>>>()

    /** Asked twice: one slow answer from arm.haglund.dev or Cinemeta used to lose a long show's episode. */
    private fun read(url: String): String? = (1..2).firstNotNullOfOrNull {
        runCatching {
            URL(url).openConnection().apply { connectTimeout = 10_000; readTimeout = 20_000 }.getInputStream().bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    suspend fun plugins(): List<Plugin> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        // Each repo is cached on its own: one that's down doesn't make the others download again.
        REPOS.flatMap { repo ->
            loaded[repo.manifest]?.takeIf { (at, list) -> now - at < if (list.isEmpty()) RETRY_MS else REFRESH_MS }?.second
                ?: load(repo).also { loaded[repo.manifest] = now to it }
        }
    }

    private fun load(repo: Repo): List<Plugin> {
        val folder = File(dir ?: File(System.getProperty("java.io.tmpdir")), repo.folder).apply { mkdirs() }
        val manifestFile = File(folder, "manifest.json")
        val manifest = read(repo.manifest)?.also { runCatching { manifestFile.writeText(it) } } ?: manifestFile.takeIf { it.exists() }?.readText()
            ?: return emptyList()
        val fresh = manifestFile.exists() && System.currentTimeMillis() - manifestFile.lastModified() < 1000 // just downloaded
        val base = repo.manifest.substringBeforeLast('/')
        val scrapers = runCatching { JSONObject(manifest).getJSONArray("scrapers") }.getOrNull() ?: return emptyList()
        return (0 until scrapers.length()).mapNotNull { i ->
            val s = scrapers.optJSONObject(i) ?: return@mapNotNull null
            val id = s.optString("id")
            if (!s.optBoolean("enabled", true) || (repo.only != null && id !in repo.only)) return@mapNotNull null
            val file = s.optString("filename").takeIf { it.endsWith(".js") && !it.contains("..") } ?: return@mapNotNull null
            val local = File(folder, file)
            val code = (if (fresh || !local.exists()) read("$base/$file")?.also { runCatching { local.parentFile?.mkdirs(); local.writeText(it) } } else null)
                ?: local.takeIf { it.exists() }?.readText() ?: return@mapNotNull null
            val types = s.optJSONArray("supportedTypes")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            Plugin(id, s.optString("name").ifBlank { file }, types, code, repo.anime(id))
        }
    }

    /**
     * Long-running shows (Naruto Shippuden, One Piece…) are one entry on arm.haglund.dev with no TMDB season,
     * numbered by overall episode, so "season 3, episode 5" finds nothing there. This turns it into the
     * show's MyAnimeList/AniList id + overall episode (counted on IMDb's list via Cinemeta), which the
     * plugins also take. null = not such a show.
     */
    fun overall(tmdbId: String, season: Int, episode: Int): Pair<String, Int>? = runCatching {
        val arm = org.json.JSONArray(read("https://arm.haglund.dev/api/v2/themoviedb?id=$tmdbId") ?: return null)
        val e = (0 until arm.length()).map { arm.getJSONObject(it) }.firstOrNull {
            it.optString("media") in setOf("TV", "ONA") && it.isNull("themoviedb-season") && (it.has("myanimelist") || it.has("anilist"))
        } ?: return null
        val id = if (e.has("myanimelist")) "mal:${e.optInt("myanimelist")}" else "anilist:${e.optInt("anilist")}"
        if (season <= 1) return id to episode
        val imdb = e.optString("imdb").takeIf { it.startsWith("tt") } ?: return null
        val videos = JSONObject(read("https://v3-cinemeta.strem.io/meta/series/$imdb.json") ?: return null)
            .optJSONObject("meta")?.optJSONArray("videos") ?: return null
        val before = (0 until videos.length()).count { i ->
            val v = videos.optJSONObject(i); val s = v?.optInt("season") ?: 0
            s in 1 until season
        }
        id to before + episode
    }.getOrNull()

    /** One plugin's links; throws on failure (Sources logs why). PluginRuntime caps each run at 60 s. */
    suspend fun run(p: Plugin, tmdbId: String, movie: Boolean, season: Int?, episode: Int?): List<PluginRuntimeResult> {
        // Nuvio's rule: an episodic plugin that declares "series" gets "series", else "tv".
        val type = when {
            movie -> "movie"
            season != null && episode != null && p.types.any { it.equals("series", true) } -> "series"
            else -> "tv"
        }
        return PluginRuntime.executePlugin(p.code, tmdbId, type, season, episode, p.id, respectSearchPause = false)
    }
}
