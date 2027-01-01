package com.ziptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ziptv.sources.Sources
import com.ziptv.core.Channel
import com.ziptv.core.Cloud
import com.ziptv.core.ContentKind
import com.ziptv.core.CoreException
import com.ziptv.core.DeviceState
import com.ziptv.core.Movie
import com.ziptv.core.Provider
import com.ziptv.core.Reminder
import com.ziptv.core.SyncListener
import com.ziptv.core.UserStore
import com.ziptv.core.WatchProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * A saved playlist. remoteId != null = it lives on this device's cloud record
 * (admin-provisioned or mirrored), so the admin panel can remove it.
 */
data class Playlist(
    val name: String,
    val server: String,
    val username: String,
    val password: String,
    val remoteId: String? = null,
    val hiddenTabs: List<String> = emptyList(),
    val hiddenCategories: List<String> = emptyList(),
) {
    val id get() = "$server|$username"
    /** Built-in sources only (no IPTV login), like /play's "TMDB + scrapers": no channels, catalog from Cinemeta. */
    val noProvider get() = server.isBlank()
}

/** Saved playlists: one tab-separated line each (lists comma-joined). */
class PlaylistStore(dir: String) {
    private val file = File(dir, "playlists.tsv")
    fun load(): List<Playlist> = runCatching {
        file.readLines().mapNotNull { line ->
            val p = line.split('\t')
            if (p.size < 4) return@mapNotNull null
            fun list(i: Int) = p.getOrNull(i)?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
            Playlist(p[0], p[1], p[2], p[3], p.getOrNull(4)?.ifBlank { null }, list(5), list(6))
        }
    }.getOrDefault(emptyList())

    fun save(list: List<Playlist>) {
        file.parentFile?.mkdirs()
        file.writeText(list.joinToString("\n") {
            listOf(it.name, it.server, it.username, it.password, it.remoteId ?: "",
                it.hiddenTabs.joinToString(","), it.hiddenCategories.joinToString(",")).joinToString("\t")
        })
    }
}

enum class Tab { Home, Live, Movies, Series, Anime, Search, Settings, Web }

sealed interface Screen {
    data object Welcome : Screen
    /** Launch with a saved playlist: logo while the cached catalog loads (was a flash of the activation code). */
    data object Loading : Screen
    data class Syncing(val message: String) : Screen
    data object Main : Screen
}

private const val MAX_RETRIES = 4
private const val LOAD_TIMEOUT_MS = 20_000L // loading this long with no picture counts as a failed attempt
/** How long the filler card offers the next story episode. */
const val FILLER_OFFER_SECS = 15
private const val HARD_TIMEOUT_MS = 30_000L // 4K / HDR: big files on slow hosts take a while to start
private const val INITIAL_LINEUP_MS = 12_000L // how long a lower quality waits for the best one to be found
private const val MAX_FILL_MS = 60_000L // a buffer that keeps filling gets this long
private const val LINEUP_TTL_MS = 20 * 60_000L
private const val THROTTLE_COOLDOWN_MS = 75_000L
private const val UPGRADE_STABLE_MS = 45_000L

/** A source can keep reporting Playing after its media clock stops. */
internal class PlaybackTimeout(private val seekable: Boolean, startedAt: Long) {
    var lastProgress = startedAt
        private set
    private var lastPosition = -1L
    private var clockAt = startedAt
    private var loaded = 0
    private var seekedAt = Long.MIN_VALUE / 2

    /** Within [LOAD_TIMEOUT_MS] of a seek: buffering is the seek's, not a slow or dead link. */
    fun afterSeek(now: Long) = now - seekedAt < LOAD_TIMEOUT_MS

    fun expired(state: PlayerState, position: Long, now: Long, limit: Long): Boolean {
        // ponytail: a seek is read as the clock jumping (back, or 5 s+ ahead in one 500 ms tick), so every seekTo caller counts.
        if (seekable && lastPosition >= 0 && (position < lastPosition - 1_500 || position > lastPosition + 5_000)) {
            seekedAt = now
            lastProgress = now; clockAt = now; loaded = 0
        }
        // Still filling up: slow, not dead. Only a new high counts, and not for ever.
        if (state is PlayerState.Buffering && state.percent > loaded && now - clockAt < MAX_FILL_MS) { loaded = state.percent; lastProgress = now }
        if (state == PlayerState.Paused || (state == PlayerState.Playing && (!seekable || position != lastPosition))) {
            lastProgress = now; clockAt = now; loaded = 0
        }
        lastPosition = position
        return (state == PlayerState.Playing || state is PlayerState.Buffering || state == PlayerState.Idle) &&
            now - lastProgress > if (afterSeek(now)) maxOf(limit, LOAD_TIMEOUT_MS) else limit
    }
}

enum class PlayKind { Live, Catchup, Movie, Episode, Recording }

/** Everything the player and Continue Watching need about what's playing. */
data class Playable(
    val title: String,
    val subtitle: String,
    val url: String,
    val kind: PlayKind,
    val streamId: String,
    val image: String? = null,
    val extension: String? = null,
    val seriesId: String? = null,
    /** Movies and episodes: what the built-in sources look for (and Auto lines up alongside provider copies). */
    val source: SourceQuery? = null,
    /** An episode's own description (the pause screen; movies use TMDB's). */
    val plot: String? = null,
    /** Known runtime in seconds (0 = unknown), used by Rust's `lineupSources` to estimate file bitrate. */
    val durationSecs: Int = 0,
    /** All copies the IPTV provider has of this title/episode: `(streamUrl, rawTitle)`. */
    val providerCopies: List<Pair<String, String>> = emptyList(),
    /** Downloaded: its file (file URI) and the subtitle saved with it. Plays from here, no source needed. */
    val file: String? = null,
    val fileSubtitle: String? = null,
) {
    val live get() = kind == PlayKind.Live
    val seekable get() = kind != PlayKind.Live
    val progressKey get() = when (kind) {
        PlayKind.Movie -> "movie:$streamId"
        PlayKind.Episode -> "episode:$streamId"
        else -> null
    }
}

/** A title for the built-in sources: the show's name + season/episode for an episode. [imdb] = extra (Cinemeta) titles. */
data class SourceQuery(
    val title: String,
    val year: String?,
    val series: Boolean,
    val season: Int? = null,
    val episode: Int? = null,
    val imdb: String? = null,
)

class AppModel(val platform: Platform, val scope: CoroutineScope) {
    private val store = PlaylistStore(platform.dataDir).also {
        CrashLog.install(platform.dataDir, platform.appVersion)
        DebugLog.install(platform.dataDir)
        // Which device and CPU type (os.arch: aarch64 / armv7l / x86_64 / i686) this is, for the log /connect downloads.
        DebugLog.add("Started ${platform.appVersion} on ${System.getProperty("os.arch")} · ${System.getProperty("http.agent") ?: System.getProperty("os.name")}")
        Extras.useCacheDir(File(platform.dataDir, "cinemeta"))
        useRowStore(File(platform.dataDir, "rows"))
        com.ziptv.sources.AnimeSources.dir = File(platform.dataDir) // anime source scripts are kept here
        if (platform.device == DeviceClass.Desktop) com.ziptv.plugins.configureDesktopQuickJs(File(platform.dataDir))
    }
    val recorder by lazy { com.ziptv.core.Recorder(File(platform.dataDir, "recordings").path) }
    /** Bumped when recordings change; the list also refreshes on a timer while one is running. */
    var recordingsVersion by mutableStateOf(0); private set
    val tmdb by lazy { com.ziptv.core.Tmdb(platform.tmdbToken(), File(platform.dataDir, "tmdb.json").path) }
    val cloud: Cloud = Cloud(File(platform.dataDir, "device_code").path, platform.cloudPlatform, platform.appVersion)

    val profiles = Profiles(File(platform.dataDir))
    val downloads = Downloads(this, platform.downloadsDir?.let(::File))
    /** Phone: the TV this phone is driving. */
    val remote = RemoteControl(File(platform.dataDir), platform.deviceName, scope, ::onTvNow) { error = it }
    /** TV: lets phones drive this app. */
    val remoteHost = if (platform.device == DeviceClass.Tv && platform.updatePlatform != "tizen") // a Tizen app can't listen on the LAN
        RemoteHost(File(platform.dataDir), platform.deviceName, scope, { remoteStatus() }, { remoteCommand(it) }) else null

    var playlists by mutableStateOf(store.load()); private set
    var active by mutableStateOf<Playlist?>(null); private set
    /** LAN server: what cast receivers (and the TV page) fetch streams from. */
    val lan = com.ziptv.core.LanServer(8790.toUShort())
    val caster = com.ziptv.core.Caster(lan)
    val cast = CastController(this)
    private var libraryState by mutableStateOf<Provider?>(null)
    var library: Provider?
        get() = libraryState
        private set(v) { libraryState = v; syncLan() }
    /** The TV page and cast receivers serve whatever playlist is open here. */
    private fun syncLan() = lan.setProvider(library, user, active?.name ?: "")
    private var userState by mutableStateOf<UserStore?>(null)
    var user: UserStore?
        get() = userState
        private set(v) { userState = v; syncLan() }
    var screen by mutableStateOf<Screen>(if (playlists.isEmpty()) Screen.Welcome else Screen.Loading); private set
    var device by mutableStateOf<DeviceState?>(null); private set
    var error by mutableStateOf<String?>(null)
    var tab by mutableStateOf(Tab.Home)

    // ------------------------------------------------------------ web tabs
    // Websites added on /connect, shown as tabs (one per site); kept on disk so they show offline.
    private val webTabsFile = File(platform.dataDir, "web_tabs.tsv")
    var webTabs by mutableStateOf(runCatching {
        webTabsFile.readLines().mapNotNull { l -> l.split('\t').takeIf { it.size == 4 }?.let { com.ziptv.core.WebTab(it[0], it[1], it[2], it[3]) } }
    }.getOrDefault(emptyList())); private set
    var webTabId by mutableStateOf<String?>(null); private set
    val webTab get() = webTabs.firstOrNull { it.id == webTabId }

    fun openWebTab(id: String) {
        // The page has its own sound; the channel would play underneath it.
        if (nowPlaying != null && !fullscreen) stop()
        webTabId = id; tab = Tab.Web
    }

    /** Ad blocker for web tabs, on unless turned off in Settings (per device). */
    private val adblockOffFile = File(platform.dataDir, "adblock_off")
    var adblockOn by mutableStateOf(!adblockOffFile.exists()); private set
    val adblock: com.ziptv.core.AdBlock by lazy {
        com.ziptv.core.AdBlock(File(platform.dataDir, "adblock").path).also { a -> scope.launch(Dispatchers.IO) { a.load() } }
    }
    fun toggleAdblock() {
        adblockOn = !adblockOn
        if (adblockOn) adblockOffFile.delete() else adblockOffFile.writeText("1")
        error = if (adblockOn) "Ad blocker on" else "Ad blocker off"
    }
    /** Bumped after every sync so screens re-read the catalog. */
    var catalogVersion by mutableStateOf(0); private set
    /** Bumped when favorites/pins/progress change so lists re-read the store. */
    var userVersion by mutableStateOf(0); private set

    val player: VideoPlayer = platform.createPlayer()
    val watch = WatchTogether(this)
    var nowPlaying by mutableStateOf<Playable?>(null); private set
    var fullscreen by mutableStateOf(false)
    /** A web tab's page is fullscreen (its video): rail, header and toolbar hide, the window goes fullscreen. */
    var webFullscreen by mutableStateOf(false)
    /** The user hid the bars over web tabs (the app's tabs and the page toolbar); Back or Up at the top shows them. */
    var webBarsHidden by mutableStateOf(false)
    private val webZoomFile = File(platform.dataDir, "web_zoom")
    /** TV web tabs: the scale pages are drawn at. 0.6 = a 960 dp TV gives pages 1600 CSS px, a desktop layout. */
    var webZoom by mutableStateOf(runCatching { webZoomFile.readText().toFloat() }.getOrNull()?.takeIf { it in WEB_ZOOMS } ?: 0.6f); private set
    fun cycleWebZoom() {
        webZoom = WEB_ZOOMS[(WEB_ZOOMS.indexOf(webZoom) + 1) % WEB_ZOOMS.size]
        runCatching { webZoomFile.writeText(webZoom.toString()) }
    }
    /** Detail pages opened from elsewhere (Home, Search). */
    var openMovie by mutableStateOf<com.ziptv.core.Movie?>(null)
    /** Movie playlist page (Movies tab). */
    var openList by mutableStateOf<String?>(null)
    /** Actor page (Movies tab): their movies on this playlist. */
    var openPerson by mutableStateOf<com.ziptv.core.CastMember?>(null)
    var openSeries by mutableStateOf<com.ziptv.core.Series?>(null)
    val newEpisodes = NewEpisodes(this)
    val sports = Sports(this)
    var showGuide by mutableStateOf(false)
    /** Live TV's selected category; the full guide opens on the same one. */
    private var liveCategoryState = mutableStateOf(CAT_ALL)
    /** Remembered per playlist, so the app reopens on the category you left. */
    var liveCategory: String
        get() = liveCategoryState.value
        set(v) {
            if (v == liveCategoryState.value) return
            liveCategoryState.value = v
            user?.setSetting("live_cat", v.takeIf { it != CAT_ALL })
        }
    /** True while the OS picture-in-picture window is showing (Android): render video only. */
    var inSystemPip by mutableStateOf(false)
    /** "Picture in picture" on desktop: force the mini player even on the Live page. */
    var pip by mutableStateOf(false)
    /** The header search box (shared by every screen); typing opens the results. */
    var searchQuery by mutableStateOf("")
    internal var searchKind by mutableStateOf(SearchKind.All)
    /** The Movies / Series filters: kept while a title is open; a genre tile in Search sets the first. */
    var movieFilter by mutableStateOf(Filter())
    var seriesFilter by mutableStateOf(Filter())

    fun recentSearches(): List<String> = user?.setting("recent_searches").orEmpty().lines().filter { it.isNotBlank() }
    /** Called when a search was good for something (a result opened, Search pressed), not on every letter. */
    fun rememberSearch() {
        val q = searchQuery.trim().replace('\n', ' ')
        if (q.length >= 2) setSetting("recent_searches", (listOf(q) + recentSearches().filterNot { it.equals(q, ignoreCase = true) }).take(10).joinToString("\n"))
    }
    fun clearSearches() = setSetting("recent_searches", null)
    fun browseGenre(name: String) {
        movieFilter = Filter(genre = MOVIE_GENRES.indexOf(name) + 1)
        openMovie = null; openList = null; openPerson = null; tab = Tab.Movies
    }

    fun show(item: Any) { when (item) { is com.ziptv.core.Movie -> openMovie = item; is com.ziptv.core.Series -> openSeries = item } }
    /** What Search opened: closing that page goes back to the results. */
    private var fromSearch: Any? = null
    fun openFromSearch(item: Any, anime: Boolean = false) {
        fromSearch = item; show(item)
        tab = if (item is com.ziptv.core.Movie) Tab.Movies else if (anime) Tab.Anime else Tab.Series
    }
    fun closeMovie() { val m = openMovie; openMovie = null; backToSearch(m) }
    fun closeSeries() { val s = openSeries; openSeries = null; backToSearch(s) }
    private fun backToSearch(closed: Any?) { if (closed != null && closed === fromSearch) tab = Tab.Search; fromSearch = null }
    var sleepAt by mutableStateOf<Long?>(null); private set
    var dueReminder by mutableStateOf<Reminder?>(null)
    /** Set when GitHub has a newer v10 release for this platform. */
    var update by mutableStateOf<com.ziptv.core.UpdateInfo?>(null)
    private var dismissedUpdate: String? = null
    fun dismissUpdate() { dismissedUpdate = update?.version; update = null }
    /** Channels the live player zaps through (the list it was started from). */
    var zapList by mutableStateOf<List<Channel>>(emptyList()); private set
    private var progressJob: Job? = null

    // ------------------------------------------------------------ auto-next (series)
    /** The next episode, shown as "Up next" in the last ~20s of an episode; plays when this one ends. */
    var upNext by mutableStateOf<Playable?>(null); private set
    var upNextIn by mutableStateOf(0); private set
    private var upNextJob: Job? = null
    private var upNextCancelled = false
    /** Set when "Up next" comes up: this item then saves as watched (off Continue Watching, "Watched" in its season). */
    private var watchedKey: String? = null

    /** Time left when this item last played (the watchdog updates it). VLC reports a source that fails to open as
     *  Ended, which played the next episode: Ended only means finished when playback really got near the end. */
    private var lastLeftMs = Long.MAX_VALUE
    private fun endedForReal() = player.state.value == PlayerState.Ended && lastLeftMs <= 60_000
    /** The item whose stream the player was last told to open. Until then the player still reports the previous
     *  episode (its credits, its end), which made auto-next skip an episode. */
    private var streamOf: Playable? = null

    private fun watchForNext(item: Playable) {
        upNextJob?.cancel(); upNext = null; upNextCancelled = false; watchedKey = null
        if (!(item.kind == PlayKind.Episode && item.seriesId != null) && !(item.kind == PlayKind.Movie && queue.isNotEmpty())) return
        upNextJob = scope.launch {
            var next: Playable? = null
            var looked = false
            var started = false
            while (isActive && nowPlaying === item) {
                delay(1000)
                // Position, length and Ended belong to the previous episode until this one's stream plays.
                if (!started) {
                    started = streamOf === item && player.state.value == PlayerState.Playing && !switching
                    if (!started) continue
                }
                val dur = player.durationMs(); val left = dur - player.positionMs()
                val ended = endedForReal()
                // Position and length can come from two different streams while a source changes.
                val playing = player.state.value == PlayerState.Playing && !switching
                // Credits marked (IntroDB / AniSkip): "Up next" comes up when they start, like Nuvio; else the last 25 s.
                val credits = segments.firstOrNull { it.kind == Segment.Kind.Credits }?.startMs
                val inCredits = credits != null && dur > 0 && player.positionMs() >= credits && credits < dur
                if (!looked && dur > 0 && (left <= 25_000 || ended || inCredits)) {
                    looked = true
                    next = withContext(Dispatchers.IO) { runCatching { nextEpisode(item) }.getOrNull() }
                }
                val n = next ?: continue
                if (upNextCancelled) continue
                if (left > 26_000 && !ended && !inCredits) { upNext = null; continue } // seeked back: hide until the end again
                upNext = n
                if (watchedKey == null) { watchedKey = item.progressKey; saveProgress() }
                upNextIn = (left / 1000).toInt().coerceAtLeast(0)
                if (ended || (playing && left <= 800)) { playUpNext(); break }
            }
        }
    }

    /** The episode [delta] away from [item] (1 = next, -1 = previous); a movie's next is the queue's next. */
    private suspend fun nextEpisode(item: Playable, delta: Int = 1): Playable? {
        val lib = library ?: return null
        if (item.kind == PlayKind.Movie) return queue.firstOrNull()?.takeIf { delta > 0 }?.let { moviePlayable(lib, it) }
        val sid = item.seriesId ?: return null
        val eps = episodes(lib, sid, item.title.substringBefore(" · "), item.source?.year)
        val e = eps.getOrNull(eps.indexOfFirst { it.id == item.streamId }.takeIf { it >= 0 }?.plus(delta) ?: return null) ?: return null
        return episodePlayable(lib, item.title.substringBefore(" · "), sid, item.source?.year, item.image, e, e.title.ifBlank { "Episode ${e.number}" })
    }

    /** The first episode after [item] whose key isn't in [have]; null = none left. Blocking, throws when the list doesn't load. */
    suspend fun episodeAfter(item: Playable, have: Set<String>): Playable? {
        val lib = library ?: error("no playlist")
        val show = item.title.substringBefore(" · ")
        val eps = episodes(lib, item.seriesId ?: return null, show, item.source?.year)
        val at = eps.indexOfFirst { it.id == item.streamId }.also { if (it < 0) error("not listed") }
        val e = eps.drop(at + 1).firstOrNull { "episode:${it.id}" !in have } ?: return null
        return episodePlayable(lib, show, item.seriesId, item.source?.year, item.image, e, e.title.ifBlank { "Episode ${e.number}" })
    }

    /** A series' episodes, labelled as on IMDb/TMDB: the provider's (relabelled, gaps filled from Cinemeta), or Cinemeta's for an extra series. */
    suspend fun episodes(lib: Provider, seriesId: String, name: String, year: String?): List<com.ziptv.core.Episode> {
        if (Extras.isExt(seriesId)) return Extras.episodes(seriesId)
        // Provider down or blocking this network: IMDb's episodes still list, and play through the built-in sources.
        val own = runCatching { lib.episodes(seriesId) }
        val imdb = runCatching { Extras.imdbByTitle(name, year, series = true) }.getOrNull() ?: return own.getOrThrow()
        return Extras.relabel(own.getOrDefault(emptyList()), runCatching { Extras.episodes(Extras.extId(imdb)) }.getOrDefault(emptyList()))
            .ifEmpty { own.getOrThrow() }
    }

    fun episodePlayable(lib: Provider, show: String, seriesId: String, year: String?, cover: String?, e: com.ziptv.core.Episode, subtitle: String): Playable {
        val ext = Extras.isExt(e.id)
        val url = if (ext) e.id else lib.episodeUrl(e.id, e.extension)
        val copies = if (ext) emptyList() else listOf(url to "$show ${e.title}")
        return Playable(
            "$show · S${e.season}E${e.number}", subtitle, url, PlayKind.Episode, e.id, e.image ?: cover, e.extension, seriesId,
            SourceQuery(show, year, series = true, season = e.season.toInt(), episode = e.number.toInt(), imdb = Extras.imdbOf(seriesId) ?: Extras.imdbOf(e.id)),
            plot = e.plot.ifBlank { null },
            durationSecs = e.durationSecs.toInt(),
            providerCopies = copies,
        )
    }

    fun playUpNext() {
        val n = upNext ?: return
        upNext = null
        if (n.kind == PlayKind.Movie) { queue = queue.drop(1); keepQueue = true }
        play(n, full = true)
    }

    fun cancelUpNext() { upNextCancelled = true; upNext = null }

    // ------------------------------------------------------------ filler skip (anime)
    /** A filler episode (animefillerlist.com), from any tab: the next canon episode, offered for [FILLER_OFFER_SECS] once it
     *  plays. Shows the site doesn't list cost one cached lookup; a same-named live-action show fails the title match. */
    var fillerSkip by mutableStateOf<Playable?>(null); private set
    var fillerSkipIn by mutableStateOf(0); private set
    private var fillerJob: Job? = null

    private fun checkFiller(item: Playable) {
        dismissFiller()
        if (item.kind != PlayKind.Episode || item.seriesId == null) return
        fillerJob = scope.launch {
            val canon = withContext(Dispatchers.IO) { runCatching { nextCanon(item) }.getOrNull() } ?: return@launch
            while (nowPlaying === item && !(streamOf === item && player.state.value == PlayerState.Playing)) delay(500)
            for (s in FILLER_OFFER_SECS downTo 1) {
                if (nowPlaying !== item) break
                fillerSkip = canon; fillerSkipIn = s
                delay(1000)
            }
            fillerSkip = null
        }
    }

    /** The first non-filler episode after [item], when [item] is filler. Numbers as on animefillerlist.com: place in the
     *  episode list (specials left out), lined up by title where IMDb's list drifts ([Fillers.number]). */
    private suspend fun nextCanon(item: Playable): Playable? {
        val lib = library ?: return null
        val sid = item.seriesId ?: return null
        val show = item.title.substringBefore(" \u00b7 ")
        fun no(why: String): Playable? { DebugLog.add("Filler check: ${item.title} $why"); return null }
        val site = Fillers.of(show) ?: return no("- no filler list at animefillerlist.com/shows/${Fillers.slug(show)}")
        val eps = episodes(lib, sid, show, item.source?.year).filter { it.season > 0u }
        val i = eps.indexOfFirst { it.id == item.streamId }.takeIf { it >= 0 } ?: return no("- not in its own episode list (${eps.size})")
        val n = Fillers.number(site, eps.map { it.title }, i)
            ?: return no("- '${eps[i].title}' not found near #${i + 1} (app ${eps.size} eps, site ${site.titles.size})")
        if (n !in site.fillers) return no("= #$n, not filler")
        val shift = n - (i + 1)
        val e = (i + 1 until eps.size).firstOrNull { it + 1 + shift !in site.fillers }?.let(eps::get) ?: return no("= #$n filler, no canon after it")
        DebugLog.add("Filler check: ${item.title} = #$n filler, offering S${e.season}E${e.number}")
        return episodePlayable(lib, show, sid, item.source?.year, item.image, e, e.title.ifBlank { "Episode ${e.number}" })
    }

    fun skipFiller() { val n = fillerSkip ?: return; dismissFiller(); play(n, full = true) }
    fun dismissFiller() { fillerJob?.cancel(); fillerSkip = null }

    /** The player bar's Previous / Next: the channel either side on live, else the episode either side. */
    fun skipTo(delta: Int) {
        val item = nowPlaying ?: return
        if (item.live) return zap(delta)
        scope.launch {
            val n = withContext(Dispatchers.IO) { runCatching { nextEpisode(item, delta) }.getOrNull() } ?: return@launch
            if (nowPlaying !== item) return@launch
            if (n.kind == PlayKind.Movie) { queue = queue.drop(1); keepQueue = true }
            play(n, full = fullscreen)
        }
    }

    private val logoIndex by lazy { platform.logoIndexJson() }

    fun start() {
        lan.setRecorder(recorder) // "Record" on the TV page records here
        lan.setTmdb(tmdb)         // TV page details: backdrop, plot, cast
        lan.setSourceFinder(TvSources(this)) // TV page Auto: other copies when the provider's won't play there
        playlists.firstOrNull()?.let { open(it) }
        // Connected to a TV while something plays here: it carries on there.
        if (platform.device == DeviceClass.Touch) scope.launch {
            androidx.compose.runtime.snapshotFlow { remote.on }.collect { on ->
                val item = nowPlaying
                if (on && item != null && item.kind != PlayKind.Recording && !watch.active) { stop(); play(item, full = true) }
            }
        }
        // Cloud check-in. Every 3 s while there is no playlist yet or Settings is open (someone is adding one
        // on /connect and expects it now), else once a minute. ponytail: polling; a push channel if the
        // check-in volume ever matters (Pages free tier: 100k requests/day across all devices).
        scope.launch {
            var since = 60_000L
            while (isActive) {
                if (playlists.isEmpty() || tab == Tab.Settings || since >= 60_000L) { heartbeat(); since = 0 }
                delay(3_000); since += 3_000
            }
        }
        scope.launch { while (isActive) { tick(); delay(15_000) } }
        scope.launch { newEpisodes.watch() }
        scope.launch { sports.watch() }
        // Update check: 20 s after start, then every 30 min, so an app left open (PC, TV) still hears about
        // a release. "Later" silences that version until the next launch. 2 calls/hour: GitHub allows 60.
        scope.launch {
            delay(20_000) // after startup work
            while (isActive) {
                val u = withContext(Dispatchers.IO) { runCatching { com.ziptv.core.checkUpdate(platform.appVersion, platform.updatePlatform) }.getOrNull() }
                if (u != null && u.version != dismissedUpdate) update = u
                delay(30 * 60_000L)
            }
        }
    }

    // ---------------------------------------------------------------- cloud

    /** Check in now (Settings opened): pairing done on the other device shows without waiting 5 min. */
    fun refreshCloud() { scope.launch { heartbeat() } }

    /**
     * The debug log to this device's cloud record (/connect downloads it), the last crash on top.
     * Tried again next check-in if it fails. The server keeps the last 300 KB, so the log is cut to leave room.
     */
    private suspend fun uploadLog() {
        DebugLog.changed = false
        val crash = CrashLog.read()?.let { "--- Last crash ---\n$it\n--- Log ---\n" }.orEmpty()
        val body = org.json.JSONObject().put("action", "log").put("device_id", cloud.deviceCode())
            .put("log", "ZIPTV Pro ${platform.appVersion} · ${platform.updatePlatform} · ${platform.caps.label()}\n" +
                platform.deviceInfo.let { if (it.isEmpty()) "" else "$it\n" } + crash +
                DebugLog.read().takeLast(230_000))
        val ok = httpPost("https://ziptvpro.pages.dev/api/device", body.toString())
        if (ok) CrashLog.markSent() else DebugLog.changed = true
    }

    /** Activation, admin playlists, expiry. Offline = keep working with what we have. */
    private suspend fun heartbeat() {
        val s = withContext(Dispatchers.IO) { runCatching { cloud.heartbeat() }.getOrNull() } ?: return
        device = s
        if (DebugLog.changed || CrashLog.unsent()) withContext(Dispatchers.IO) { uploadLog() }
        if (s.webTabs != webTabs) {
            webTabs = s.webTabs
            runCatching {
                webTabsFile.writeText(s.webTabs.joinToString("\n") { t ->
                    listOf(t.id, t.name, t.url, t.nav).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
                })
            }
            if (tab == Tab.Web && webTab == null) tab = Tab.Home // removed on /connect
        }
        if (s.expired) {
            // Same rule as v9: an expired device loses its playlists until renewed.
            player.stop(); nowPlaying = null; fullscreen = false
            playlists = emptyList(); store.save(playlists)
            library = null; user = null; active = null; screen = Screen.Welcome
            return
        }
        val remote = s.playlists.map {
            Playlist(it.name, it.serverUrl, it.username, it.password, it.id, it.hiddenTabs, it.hiddenCategories)
        }
        val remoteIds = remote.map { it.id }.toSet()
        // Cloud is the source of truth for cloud-linked playlists; device-only ones stay.
        val merged = (remote + playlists.filter { it.remoteId == null && it.id !in remoteIds })
            // The same login added twice (or typed in and also sent from /connect) shows once.
            .distinctBy { Triple(it.server.trim().trimEnd('/').lowercase(), it.username.trim(), it.password) }
        if (merged != playlists) {
            val wasEmpty = playlists.isEmpty()
            // Just sent from /connect (not on this device a moment ago): switch to it, like v9.
            val added = merged.firstOrNull { m -> m.remoteId != null && playlists.none { it.id == m.id } }
            playlists = merged
            store.save(merged)
            val act = active
            when {
                added != null && !wasEmpty && added.id != act?.id -> { open(added); error = "Switched to ${added.name}" }
                act == null || merged.none { it.id == act.id } -> merged.firstOrNull()?.let { open(it) } ?: run {
                    player.stop(); library = null; user = null; active = null; screen = Screen.Welcome
                }
                else -> active = merged.first { it.id == act.id } // picks up hidden-category changes
            }
            if (wasEmpty && merged.isNotEmpty()) error = "Playlist connected"
        }
    }

    // ------------------------------------------------------------ playlists

    private fun fileFor(p: Playlist, prefix: String) =
        File(platform.dataDir, "$prefix-${p.id.hashCode().toUInt()}.json").path

    /** Opens a playlist: cached catalog shows instantly, then a fresh sync runs. */
    fun open(p: Playlist) {
        stop()
        active = p
        val lib = Provider(p.server, p.username, p.password)
        library = lib
        openUser(p)
        if (p.noProvider) {
            // Nothing to download: Movies/Series/Home show the built-in catalog, played from the sources.
            if (tab == Tab.Live) tab = Tab.Home
            catalogVersion++
            screen = Screen.Main
            return
        }
        // Read the saved catalog right away on IO: queued on the UI thread it waited for the window to
        // finish drawing (~1 s at launch) before starting.
        val reading = scope.async(Dispatchers.IO) {
            logoIndex?.let { runCatching { lib.setLogoIndex(it) } }
            lib.load(fileFor(p, "catalog"))
        }
        scope.launch {
            val cached = reading.await()
            if (cached) {
                catalogVersion++
                screen = Screen.Main
                sync(background = true)
            } else {
                sync(background = false)
            }
        }
    }

    /** The active profile's data for [p], and the player set the way it says. */
    private fun openUser(p: Playlist) {
        val path = fileFor(p, profiles.prefix())
        val new = !profiles.main && !File(path).exists()
        user = UserStore(path).also { u ->
            if (new) { val from = UserStore(fileFor(p, "user")); Profiles.DEVICE_SETTINGS.forEach { k -> from.setting(k)?.let { u.setSetting(k, it) } } }
        }
        player.deinterlace = user?.setting("deinterlace") == "1"
        applyPicture()
        player.pictureSize = PictureSize.entries.firstOrNull { it.name == user?.setting("picture") } ?: PictureSize.Fit
        player.audioLanguage = audioLanguage
        liveCategoryState.value = user?.setting("live_cat") ?: CAT_ALL
        userVersion++
        downloads.start()
    }

    fun switchProfile(id: String) {
        profiles.picking = false
        if (id == profiles.active) return
        stop()
        profiles.activate(id)
        openMovie = null; openSeries = null; openList = null; openPerson = null; searchQuery = ""; showGuide = false; sports.openId = null; tab = Tab.Home
        active?.let(::openUser)
    }

    fun removeProfile(id: String) {
        if (id == profiles.active) switchProfile("")
        profiles.remove(id)
    }

    /** Step 1 of adding: checks the login and lists the provider's categories to choose from.
     *  Empty list = nothing to choose (plain M3U, or the categories didn't load); error = bad login. */
    fun checkPlaylist(p: Playlist, onDone: (List<com.ziptv.core.Category>, String?) -> Unit) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    val prov = Provider(p.server, p.username, p.password)
                    prov.login()
                    Result.success(runCatching { prov.fetchCategories() }.getOrDefault(emptyList()))
                } catch (e: CoreException) { Result.failure(e) }
            }
            r.onSuccess { onDone(it, null) }.onFailure { onDone(emptyList(), it.message ?: "Could not sign in") }
        }
    }

    /** Start without an IPTV provider: movies and series from the built-in sources only (no Live TV). */
    fun useWithoutProvider() {
        val p = playlists.firstOrNull { it.noProvider } ?: Playlist("Built-in sources", "", "", "")
        if (p !in playlists) { playlists = playlists + p; store.save(playlists) }
        open(p)
    }

    /** Provider account (expiry, connections) per playlist id, for Settings. null = couldn't check. */
    val accounts = androidx.compose.runtime.mutableStateMapOf<String, com.ziptv.core.AccountInfo?>()

    fun loadAccounts() {
        for (p in playlists) if (p.id !in accounts && p.username.isNotBlank()) {
            accounts[p.id] = null
            scope.launch {
                accounts[p.id] = withContext(Dispatchers.IO) { runCatching { Provider(p.server, p.username, p.password).login() }.getOrNull() }
            }
        }
    }

    /** Validates the login first, so a typo never leaves a broken playlist saved. */
    fun add(p: Playlist, onDone: (String?) -> Unit) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    Provider(p.server, p.username, p.password).login()
                    // Mirror to the cloud so the admin panel sees it (best-effort).
                    val rid = runCatching { cloud.addPlaylist(p.name, p.server, p.username, p.password, p.hiddenCategories) }.getOrNull()
                    Result.success(p.copy(remoteId = rid?.ifBlank { null }))
                } catch (e: CoreException) {
                    Result.failure(e)
                }
            }
            result.onSuccess { saved ->
                playlists = listOf(saved) + playlists.filterNot { it.id == saved.id }
                store.save(playlists)
                open(saved)
                onDone(null)
            }.onFailure { onDone(it.message ?: "Could not sign in") }
        }
    }

    /** A playlist's categories to choose from: the loaded catalog's when it's the open one, else the provider's. */
    fun categoriesOf(p: Playlist, onDone: (List<com.ziptv.core.Category>?) -> Unit) {
        scope.launch {
            val lib = library.takeIf { active?.id == p.id }
            onDone(withContext(Dispatchers.IO) {
                runCatching {
                    lib?.let { l -> listOf(ContentKind.LIVE, ContentKind.MOVIE, ContentKind.SERIES).flatMap { l.categories(it) } }
                        ?.takeIf { it.isNotEmpty() }
                        ?: Provider(p.server, p.username, p.password).fetchCategories()
                }.getOrNull()
            })
        }
    }

    /** Rename / change which categories show. Saved here and on the cloud copy (so check-ins keep it). */
    fun editPlaylist(p: Playlist, name: String, hidden: List<String>) {
        val edited = p.copy(name = name.ifBlank { p.name }, hiddenCategories = hidden)
        playlists = playlists.map { if (it.id == p.id) edited else it }
        store.save(playlists)
        if (active?.id == p.id) { active = edited; catalogVersion++ }
        edited.remoteId?.let { rid ->
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { cloud.updatePlaylist(rid, edited.name, edited.hiddenCategories) } }
                    .onFailure { error = "Saved on this device; the server didn't take it (${it.message})" }
            }
        }
    }

    fun remove(p: Playlist) {
        p.remoteId?.let { rid -> scope.launch(Dispatchers.IO) { runCatching { cloud.removePlaylist(rid) } } }
        playlists = playlists.filterNot { it.id == p.id }
        store.save(playlists)
        File(fileFor(p, "catalog")).delete()
        if (active?.id == p.id) {
            stop(); library = null; user = null; active = null
            playlists.firstOrNull()?.let { open(it) } ?: run { screen = Screen.Welcome }
        }
    }

    /** Device AND cloud. Cloud first: if it can't be reached nothing changes, or the next heartbeat would re-add them. */
    fun removeAll(onDone: (String?) -> Unit) {
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching { cloud.removeAllPlaylists() }.exceptionOrNull()?.message
            }
            if (err == null) {
                stop()
                playlists.forEach { File(fileFor(it, "catalog")).delete() }
                playlists = emptyList(); store.save(playlists)
                library = null; user = null; active = null; screen = Screen.Welcome
            }
            onDone(err)
        }
    }

    fun sync(background: Boolean = true) {
        val lib = library ?: return
        val p = active?.takeUnless { it.noProvider } ?: return
        if (!background) screen = Screen.Syncing("Connecting")
        scope.launch {
            try {
                val summary = withContext(Dispatchers.IO) {
                    lib.sync(object : SyncListener {
                        override fun onProgress(message: String) {
                            if (!background) scope.launch { screen = Screen.Syncing(message) }
                        }
                    }).also { lib.save(fileFor(p, "catalog")) }
                }
                catalogVersion++
                screen = Screen.Main
                if (summary.skipped.isNotEmpty()) {
                    val what = listOf("live" to "channels", "vod" to "movies", "series" to "series")
                        .filter { (key, _) -> summary.skipped.any { key in it } }.joinToString { it.second }
                    error = "Couldn't refresh $what. Showing the last copy."
                }
            } catch (e: CoreException) {
                error = e.message
                screen = if (catalogVersion > 0) Screen.Main else Screen.Welcome
            }
        }
    }

    // --------------------------------------------------------- user data

    fun isHiddenTab(tab: Tab) = (tab == Tab.Live && active?.noProvider == true) ||
        active?.hiddenTabs?.any { it.equals(tab.name, ignoreCase = true) } == true
    fun isHiddenCategory(id: String) = active?.hiddenCategories?.contains(id) == true

    fun isFavorite(kind: ContentKind, id: String) = user?.isFavorite(kind, id) == true
    fun toggleFavorite(kind: ContentKind, id: String) {
        user?.toggleFavorite(kind, id); userVersion++
    }
    fun togglePin(kind: ContentKind, categoryId: String) {
        user?.togglePin(kind, categoryId); userVersion++
    }

    fun addReminder(r: Reminder) { user?.addReminder(r); userVersion++; error = "Reminder set for ${r.title}" }
    fun removeReminder(r: Reminder) { user?.removeReminder(r.streamId, r.start); userVersion++ }
    fun hasReminder(streamId: String, start: Long) = user?.reminders()?.any { it.streamId == streamId && it.start == start } == true

    // ------------------------------------------------------------ playback

    fun playChannel(ch: Channel, list: List<Channel>, full: Boolean) {
        val lib = library ?: return
        zapList = list
        user?.addRecent(ch.streamId); userVersion++
        play(Playable(ch.name, "Live", liveUrl(lib, ch.streamId), PlayKind.Live, ch.streamId, ch.logo), full)
    }

    /** Catch-up -> back to the live channel; live -> reconnect at the live edge (v9 "Go Live"). */
    fun goLive() {
        val cur = nowPlaying ?: return
        scope.launch {
            val ch = zapList.firstOrNull { it.streamId == cur.streamId } ?: channel(cur.streamId) ?: return@launch
            if (nowPlaying !== cur) return@launch
            nowPlaying = null // force a fresh connection
            playChannel(ch, zapList.ifEmpty { listOf(ch) }, fullscreen)
        }
    }

    internal suspend fun channel(id: String): Channel? = library?.let { lib -> withContext(Dispatchers.IO) { lib.channelsByIds(listOf(id)).firstOrNull() } }

    fun playReminder(r: Reminder) { scope.launch { channel(r.streamId)?.let { playChannel(it, listOf(it), full = true) } } }

    /** Details page for a continue-watching entry (movie detail or the series' episodes). */
    fun openDetails(p: WatchProgress) {
        val lib = library ?: return
        scope.launch {
            if (p.kind == ContentKind.MOVIE) withContext(Dispatchers.IO) { lib.moviesByIds(listOf(p.streamId)).firstOrNull() }?.let { openMovie = it; tab = Tab.Movies }
            else p.seriesId?.let { id -> withContext(Dispatchers.IO) { lib.seriesByIds(listOf(id)).firstOrNull() } }?.let { openSeries = it; tab = Tab.Series }
        }
    }

    /** Next/previous channel in the list playback started from. */
    fun zap(delta: Int) {
        val cur = nowPlaying?.takeIf { it.live } ?: return
        val i = zapList.indexOfFirst { it.streamId == cur.streamId }
        if (i < 0 || zapList.isEmpty()) return
        val next = zapList[(i + delta + zapList.size) % zapList.size]
        playChannel(next, zapList, full = fullscreen)
    }

    /** What this phone sent to the TV, and whose Continue watching its place goes in. */
    private var onTv: Pair<Playable, UserStore?>? = null
    private var tvSavedAt = 0L

    private fun playOnTv(item: Playable, restart: Boolean) {
        val p = item.progressKey?.let { user?.progress(it) }?.takeIf { it.durationMs <= 0 || it.positionMs * 100 < it.durationMs * 95 }
        onTv = item to user
        remote.send("play", "playlist" to active?.id, "item" to item.toJson(), "pos" to p?.positionMs, "dur" to p?.durationMs, "at" to p?.updatedAt, "restart" to restart)
        if (!item.live) remote.open = true
    }

    /** The TV's place in what this phone put on (or the next episodes of it), kept here too. */
    private fun onTvNow(now: RemoteNow) {
        val (sent, store) = onTv ?: return
        val item = now.item ?: return
        val same = item.progressKey != null && (item.progressKey == sent.progressKey || (item.seriesId != null && item.seriesId == sent.seriesId))
        val t = System.currentTimeMillis()
        if (!same || now.state != "playing" || now.positionMs < 5_000 || now.durationMs <= 0 || t - tvSavedAt < 10_000) return
        tvSavedAt = t
        store?.setProgress(item.progressAt(now.positionMs, now.durationMs, t / 1000)); userVersion++
    }

    /** [restart]: from the beginning (on a TV the phone drives; here the caller has cleared the place already). */
    fun play(wanted: Playable, full: Boolean, restart: Boolean = false) {
        if (!keepQueue) queue = emptyList() // anything picked by hand ends a playlist run
        keepQueue = false
        if (remote.on && wanted.kind != PlayKind.Recording) return playOnTv(wanted, restart)
        val item = downloads.local(wanted)
        // Same stream already running (preview -> fullscreen): just resize, never reconnect —
        // a restart costs a provider connection and is often refused on busy accounts.
        if (nowPlaying?.url == item.url && player.state.value !is PlayerState.Failed && playError == null) { fullscreen = full; return }
        sourceSearchJob?.cancel(); searchingSources = false
        lineupCollectJob?.cancel()
        progressJob?.cancel()
        saveProgress() // the item being replaced
        val previousLineup = playbackLineup
        nowPlaying = item
        fullscreen = full
        retry = 0; playError = null; link = null; finding = null; sourceOptions = null
        autoQuality = true; switching = false; lastLeftMs = Long.MAX_VALUE
        stalledUrls.clear(); deadUrls.clear(); throttledUntil.clear(); incompatibleUpgradeUrls.clear()
        // ponytail: "anime" = started from the Anime tab (owner's rule); anime opened from Home/Search plays plain.
        playingAnime = tab == Tab.Anime
        applyPicture()
        loadSegments(item)
        checkFiller(item)
        // Played before: straight to that link, and no search unless it fails (see tryRememberedLink).
        val session = if (item.source != null && item.file == null) prepareLineup(item, search = linkMemory.get(memoryKey(item)) == null) else null
        playbackLineup = session
        previousLineup?.let { releaseUnusedLineup(it) }
        if (session == null) startStream(item) // live, catch-up, local recording: open immediately
        item.progressKey?.let { startProgressSaver() }
        watchForNext(item)
        watchPlayback(item, session)
    }

    /** Intro / recap / credits of what's playing (empty until known, or when nobody marked it). */
    var segments by mutableStateOf<List<Segment>>(emptyList()); private set

    private fun loadSegments(item: Playable) {
        segments = emptyList()
        val q = item.source ?: return
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    val imdb = q.imdb ?: Extras.imdbByTitle(q.title, q.year, q.series) ?: return@runCatching emptyList()
                    SkipTimes.of(imdb, q.season, q.episode)
                }.getOrDefault(emptyList())
            }
            if (nowPlaying === item) segments = found
        }
    }

    /** Subtitles found online for what's playing, ranked for the Subtitles menu; null = looking. */
    var onlineSubs by mutableStateOf<List<OnlineSub>?>(null); private set
    /** The online subtitle turned on (url), so the menu can tick it; null = none (then it isn't put back either). */
    var onlineSubOn by mutableStateOf<String?>(null)
    /** The online subtitle downloading now, and the last one that couldn't be (urls), for the menu. */
    var onlineSubBusy by mutableStateOf<String?>(null); private set
    var onlineSubFailed by mutableStateOf<String?>(null); private set
    /** The online subtitle's local copy (file URI) and the title it's for: it goes back on after every change of source. */
    private var onlineSubFile: Pair<Playable, String>? = null
    private var onlineSubsFor: Playable? = null

    /** Looks once per title, when the Subtitles menu opens (not at every play: most people never need it). */
    fun findOnlineSubs() {
        val item = nowPlaying ?: return
        if (onlineSubsFor === item) return
        onlineSubsFor = item; onlineSubOn = null; onlineSubFailed = null
        val q = item.source ?: run { onlineSubs = emptyList(); return }
        onlineSubs = null
        scope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    val imdb = q.imdb ?: Extras.imdbByTitle(q.title, q.year, q.series) ?: return@runCatching emptyList()
                    OnlineSubs.find(imdb, q.season.takeIf { q.series }, q.episode.takeIf { q.series })
                }.getOrDefault(emptyList())
            }
            if (nowPlaying === item) onlineSubs = OnlineSubs.ranked(found, audioLanguage, link?.release)
        }
    }

    /**
     * Downloads an online subtitle, then adds it to what's playing and turns it on; [onOn] once it's on. A local file,
     * not a link: VLC reads it whole, and [subtitleSpecs] puts it back after a change of source.
     */
    fun useOnlineSub(s: OnlineSub, onOn: () -> Unit = {}) {
        val item = nowPlaying ?: return
        onlineSubBusy = s.url; onlineSubFailed = null
        scope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching { OnlineSubs.download(s.url) }.onFailure { DebugLog.add("Subtitle download failed: ${it.message}") }.getOrNull()
            }
            if (onlineSubBusy == s.url) onlineSubBusy = null
            if (nowPlaying !== item) return@launch
            if (uri == null) { onlineSubFailed = s.url; return@launch }
            onlineSubFile = item to uri
            player.addSubtitle(uri, select = true)
            onlineSubOn = s.url
            onOn()
        }
    }

    /** "Skip intro" / "Skip recap": jump to where it ends. */
    fun skip(s: Segment) { player.seekTo(s.endMs) }

    // ------------------------------------------------------ loading / retry / adaptive quality
    // Live / catch-up / recordings: loading, then up to MAX_RETRIES automatic retries.
    // Movies / episodes: unified source pool (provider copies + scraped sources), lined up on the
    // Details page via the Rust engine (`lineupSources` + `probeSource`), defaulting to Auto quality
    // (highest sustainable rung first, seamless step-down on stalls and step-up when bandwidth recovers).

    /** 0 = first attempt; 1..MAX_RETRIES = which retry is loading now (live / catch-up). */
    var retry by mutableStateOf(0); private set
    /** Set once every retry or source failed. */
    var playError by mutableStateOf<String?>(null); private set
    private var watchJob: Job? = null
    private var lineupCollectJob: Job? = null

    /** True when Auto (Adaptive) quality mode is active; false when the user manually pinned a source. */
    var autoQuality by mutableStateOf(true); private set
    /** True while a standby decoder / pre-warm swap is in flight. */
    var switching by mutableStateOf(false); private set

    /** "Finding best quality…" while initial VOD sources are being lined up; null once playing. */
    var finding by mutableStateOf<String?>(null); private set
    /** The source link playing now (provider copy or scraped source, unified). */
    var link by mutableStateOf<com.ziptv.sources.SourceLink?>(null); private set
    /** Every link lined up for what's playing, ranked best-first by the Rust engine. */
    var sourceOptions by mutableStateOf<List<com.ziptv.sources.SourceLink>?>(null); private set
    var searchingSources by mutableStateOf(false); private set

    /** Broken / 404 / HTML links for the active playback session (never retried). */
    private val deadUrls = ConcurrentHashMap.newKeySet<String>()
    /** Links stepped down from due to slow throughput -> epoch ms when eligible to try again. */
    private val throttledUntil = ConcurrentHashMap<String, Long>()
    /** Links whose total duration didn't match the active cut -> excluded from voluntary smooth upgrades. */
    private val incompatibleUpgradeUrls = ConcurrentHashMap.newKeySet<String>()

    private fun startStream(item: Playable, resumeMs: Long? = null) {
        val url = item.file ?: link?.let { viaProxy(it) } ?: item.url.takeUnless { Extras.isExt(it) }?.let { liveViaProxy(item, it) } ?: return
        streamOf = item
        DebugLog.add("Play ${item.title} ${item.subtitle}: ${link?.let { "${it.source} ${it.height}p ${it.url.take(90)}" } ?: if (item.file != null) "downloaded" else "provider"}")
        player.hardContent = link?.let(::isHardLink) == true
        // A watched episode (kept so it shows as Watched) starts over, not at its end.
        player.play(url, resumeMs ?: item.progressKey?.let { user?.progress(it) }
            ?.takeIf { it.durationMs <= 0 || it.positionMs * 100 < it.durationMs * 95 }?.positionMs ?: 0L)
        addSubtitles(item, link)
    }

    /** Subtitle specs `(url, selectNow)` for [l]: its own, and the online one picked for this title (that one on). */
    private fun subtitleSpecs(l: com.ziptv.sources.SourceLink?): List<Pair<String, Boolean>> {
        val own = l?.let(::sourceSubtitleSpecs) ?: nowPlaying?.fileSubtitle?.let { listOf(it to true) }.orEmpty()
        val online = onlineSubFile?.takeIf { it.first === nowPlaying && onlineSubOn != null }?.second ?: return own
        return own.map { it.first to false } + (online to true)
    }

    /** Proxied external subtitle specs `(url, selectNow)` for [l] (anime SUB streams & external VTTs). */
    private fun sourceSubtitleSpecs(l: com.ziptv.sources.SourceLink): List<Pair<String, Boolean>> {
        if (l.subtitles.isEmpty()) return emptyList()
        val pref = audioLanguage
        val pref3 = runCatching { java.util.Locale(pref).isO3Language }.getOrDefault(pref)
        val on = (l.subtitles.firstOrNull { it.lang == pref || it.lang == pref3 }
            ?: l.subtitles.firstOrNull { it.lang == "eng" || it.lang == "en" || it.label.startsWith("English") })
            ?.takeIf { l.audio?.endsWith("(Sub)") != false }
        return l.subtitles.map { s -> viaProxy(s.url, s.headers, "sub.vtt") to (s === on) }
    }

    /**
     * A source link's own subtitle files (anime SUB streams), added once it plays (VLC drops ones added before).
     * English comes on for a subbed link; the rest are in the Subtitles menu.
     */
    private fun addSubtitles(item: Playable, l: com.ziptv.sources.SourceLink?) {
        val specs = subtitleSpecs(l)
        if (specs.isEmpty()) return
        scope.launch {
            val until = System.currentTimeMillis() + 30_000
            while (player.state.value != PlayerState.Playing) { if (System.currentTimeMillis() > until || link !== l) return@launch; delay(300) }
            if (nowPlaying !== item || link !== l) return@launch
            for ((u, sel) in specs) player.addSubtitle(u, select = sel)
        }
    }

    /**
     * The anime audio picker (CinemaOS): one choice per audio language among the links found ("Japanese (Sub)",
     * "English (Dub)"…), each backed by the best link for it (same source, then the closest quality). Empty unless a
     * source link with an audio label is playing and there's more than one choice. Japanese first, then English.
     */
    fun audioChoices(): List<Pair<String, com.ziptv.sources.SourceLink>> {
        val cur = link?.takeIf { it.audio != null } ?: return emptyList()
        val byAudio = (sourceOptions.orEmpty() + cur).filter { it.audio != null }.groupBy { it.audio!! }
        if (byAudio.size < 2) return emptyList()
        val curSource = cur.source.substringBefore(" ·")
        return byAudio.map { (audio, ls) ->
            audio to (if (audio == cur.audio) cur else ls.sortedWith(compareByDescending<com.ziptv.sources.SourceLink> { it.source.substringBefore(" ·") == curSource }
                .thenBy { kotlin.math.abs(it.height - cur.height) }).first())
        }.sortedWith(compareByDescending<Pair<String, com.ziptv.sources.SourceLink>> { it.first.startsWith("Japanese") }
            .thenByDescending { it.first.startsWith("English") }.thenBy { it.first })
    }

    /** Through the LAN server: sends custom headers, enables VodReader byte-resume, and feeds the Rust bandwidth meter. */
    private fun viaProxy(l: com.ziptv.sources.SourceLink): String = viaProxy(l.url, l.headers)

    /**
     * A live MPEG-TS channel through the LAN server's /src/live: when the provider cuts the session (every ~25 s on
     * some panels) it reconnects and splices at the last frame, so the picture carries on instead of stalling or
     * jumping. HLS stays direct (VLC fetches it segment by segment anyway), as do catch-up and recordings (seekable).
     */
    private fun liveViaProxy(item: Playable, url: String): String {
        val port = lan.port().toInt()
        if (!item.live || port == 0 || !url.substringBefore('?').endsWith(".ts")) return url
        return "http://127.0.0.1:$port/src/live?u=${java.net.URLEncoder.encode(url, "UTF-8")}"
    }

    /** [name] gives the player a file name to go by (subtitles: "sub.vtt"). */
    private fun viaProxy(url: String, headers: Map<String, String>, name: String? = null): String {
        val port = lan.port().toInt()
        if (port == 0) return url
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        return "http://127.0.0.1:$port/src/play${name?.let { "/$it" } ?: ""}?u=${enc(url)}&h=${enc(headersText(headers))}"
    }

    private fun headersText(headers: Map<String, String>): String =
        headers.entries.joinToString("\n") { "${it.key}: ${it.value}" }

    /** Rolling proxy download speed in Mbps (null when idle / unmeasured). */
    fun throughputMbps(): Double? = lan.throughputBps().toLong().takeIf { it > 0L }?.let { it / 1_000_000.0 }

    private fun formatFileBytes(bytes: Long): String =
        if (bytes >= 1_073_741_824L) String.format(java.util.Locale.US, "%.1f GB", bytes / 1_073_741_824.0)
        else String.format(java.util.Locale.US, "%d MB", (bytes / 1_048_576L).coerceAtLeast(1L))

    /** Cached per-title lineup session shared between the Details page and the Player. */
    class LineupSession(
        val createdAt: Long = System.currentTimeMillis(),
        val ranked: MutableStateFlow<List<com.ziptv.sources.SourceLink>> = MutableStateFlow(emptyList()),
        val finished: MutableStateFlow<Boolean> = MutableStateFlow(false),
    ) {
        @Volatile internal var providerLinks: List<com.ziptv.sources.SourceLink> = emptyList()
        @Volatile internal var scrapedLinks: List<com.ziptv.sources.SourceLink> = emptyList()
        internal val probes = ConcurrentHashMap<String, com.ziptv.core.SourceProbe>()
        internal val probing = ConcurrentHashMap.newKeySet<String>()
        @Volatile internal var durationSecs: Int = 0
        internal var detailObservers = 0
        @Volatile internal var job: Job? = null
    }

    private val lineups = ConcurrentHashMap<String, LineupSession>()
    /** The item whose links all failed and was searched once more (one re-search per play). */
    private var researchedFor: Playable? = null
    /** Links too heavy for the connection during this play: not stepped "down" to again. */
    private val stalledUrls = ConcurrentHashMap.newKeySet<String>()

    private val probeBudget = Semaphore(2)
    @Volatile private var playbackLineup: LineupSession? = null

    suspend fun observeDetailLineup(item: Playable, onUpdate: (List<com.ziptv.sources.SourceLink>) -> Unit) {
        val session = prepareLineup(item)
        session.detailObservers++
        try {
            session.ranked.collect { onUpdate(it) }
        } finally {
            session.detailObservers--
            releaseUnusedLineup(session)
        }
    }

    private fun releaseUnusedLineup(session: LineupSession) {
        if (session === playbackLineup || session.detailObservers > 0) return
        if (session.job?.isActive == true) {
            session.job?.cancel()
            if (!session.finished.value) lineups.entries.removeIf { it.value === session }
        }
    }

    private fun lineupKey(item: Playable): String {
        val q = item.source ?: return item.url
        return "${active?.id.orEmpty()}:${q.series}:${q.imdb ?: q.title.lowercase().trim()}:${q.year.orEmpty()}:${q.season ?: 0}:${q.episode ?: 0}:${audioLanguage}"
    }

    private val linkMemory = LinkMemory(platform.dataDir)

    /** By id, not [lineupKey]: Continue watching knows less about a title (year, IMDb id) than its page does. */
    private fun memoryKey(item: Playable) = item.progressKey?.let { "${active?.id.orEmpty()}:$it:$audioLanguage" } ?: lineupKey(item)

    /** One key per series (any episode), for picking the next episode from the same release. */
    private fun seriesKey(item: Playable): String? {
        val q = item.source?.takeIf { it.series && it.episode != null } ?: return null
        return "${active?.id.orEmpty()}:${item.seriesId ?: q.imdb ?: q.title.lowercase().trim()}:${audioLanguage}"
    }

    /** The link [item] last played on: tried first, so reopening starts at once. True = it plays. */
    private suspend fun tryRememberedLink(item: Playable, session: LineupSession): Boolean {
        val key = memoryKey(item)
        val cached = linkMemory.get(key)?.takeIf { it.url !in deadUrls } ?: return false
        link = cached
        startStream(item)
        suspend fun outcome(ms: Long) = withTimeoutOrNull(ms) { player.state.first { it == PlayerState.Playing || it is PlayerState.Failed } }
        // Slow to start: search meanwhile, in case it's dead.
        val s = outcome(4_000L) ?: run {
            if (nowPlaying !== item) return false
            startSearch(item, session)
            outcome(if (isHardLink(cached)) HARD_TIMEOUT_MS else 16_000L)
        }
        if (nowPlaying !== item) return false
        // An expired link can answer with a short notice clip instead of the film.
        val saved = item.progressKey?.let { user?.progress(it) }?.durationMs ?: 0L
        val notice = player.durationMs() in 1 until saved / 2
        if (s == PlayerState.Playing && !notice) { DebugLog.add("  resumed on the saved link"); return true }
        DebugLog.add("  the saved link no longer works: searching")
        deadUrls += cached.url
        withContext(Dispatchers.IO) { linkMemory.remove(key) }
        link = null
        player.stop()
        startSearch(item, session)
        return false
    }

    /** The next episode's sibling of the series' last link (same release file, else same source/quality/audio),
     *  only among links in the best audio-language tier on offer. */
    private fun bingeLink(item: Playable, pool: List<com.ziptv.sources.SourceLink>): com.ziptv.sources.SourceLink? {
        val q = item.source ?: return null
        val (prev, ps, pe) = seriesKey(item)?.let { linkMemory.binge(it) } ?: return null
        val alive = pool.filter { it.url !in deadUrls && it.probeState >= 0 }
        val tier = alive.maxOfOrNull { it.langTier(audioLanguage) } ?: return null
        // The same release, but never a lower quality than the best there is now.
        return LinkMemory.bingeMatch(alive.filter { it.langTier(audioLanguage) == tier }, prev, ps, pe, q.season, q.episode ?: return null)
            ?.takeIf { b -> val best = bestPlayable(pool); best == null || Sources.rung(b) >= minOf(Sources.rung(best), if (platform.screen4k) 2 else 1) }
    }

    private fun rememberLink(item: Playable, l: com.ziptv.sources.SourceLink) {
        val key = memoryKey(item)
        val series = seriesKey(item)
        val q = item.source
        scope.launch(Dispatchers.IO) {
            linkMemory.put(key, l)
            if (series != null && q?.episode != null) linkMemory.putBinge(series, l, q.season, q.episode)
        }
    }

    @Volatile private var cachedMaxCons: Int = -1
    @Volatile private var cachedMaxConsFor: String? = null

    // For downloads: the same links, proxy and subtitles playback uses.
    /** [item]'s links, best first, once the search is over (or [maxMs] passed). */
    internal suspend fun lineupFor(item: Playable, maxMs: Long): List<com.ziptv.sources.SourceLink> {
        val s = prepareLineup(item)
        s.detailObservers++
        return try { withTimeoutOrNull(maxMs) { s.finished.first { it } }; s.ranked.value }
            finally { s.detailObservers--; releaseUnusedLineup(s) }
    }
    internal fun proxied(l: com.ziptv.sources.SourceLink) = viaProxy(l)
    internal fun chosenSubtitle(l: com.ziptv.sources.SourceLink) = sourceSubtitleSpecs(l).firstOrNull { it.second }?.first

    internal suspend fun isSingleConnectionPlan(): Boolean {
        val pid = active?.id ?: return false
        if (cachedMaxConsFor == pid && cachedMaxCons >= 0) return cachedMaxCons == 1
        val lib = library ?: return false
        val mc = withContext(Dispatchers.IO) { runCatching { lib.login().maxConnections.toInt() }.getOrDefault(0) }
        cachedMaxCons = mc
        cachedMaxConsFor = pid
        return mc == 1
    }

    /**
     * Starts lining up, probing, and Rust-ranking all sources (provider copies + scrapers) immediately —
     * called as soon as the user opens a Movie or Series details page so the quality ladder is ready before Play.
     * [search] = false only sets it up: [startSearch] goes looking when the links it has aren't enough.
     */
    fun prepareLineup(item: Playable, search: Boolean = true): LineupSession {
        val key = lineupKey(item)
        val now = System.currentTimeMillis()
        lineups[key]?.let { existing ->
            val stale = now - existing.createdAt >= LINEUP_TTL_MS
            val emptyDone = existing.finished.value && existing.ranked.value.isEmpty()
            if (!stale && !emptyDone) {
                if (item.providerCopies.size > existing.providerLinks.size) {
                    existing.providerLinks = item.providerCopies.map { (u, n) -> com.ziptv.sources.Sources.providerLink(u, n) }
                    recomputeLineup(existing)
                }
                if (search) startSearch(item, existing)
                return existing
            }
        }
        val session = LineupSession().apply { durationSecs = item.durationSecs }
        if (item.providerCopies.isNotEmpty()) {
            session.providerLinks = item.providerCopies.map { (u, n) -> com.ziptv.sources.Sources.providerLink(u, n) }
            recomputeLineup(session)
        } else if (!Extras.isExt(item.url) && item.url.startsWith("http")) {
            session.providerLinks = listOf(com.ziptv.sources.Sources.providerLink(item.url, item.title))
            recomputeLineup(session)
        }
        lineups[key] = session
        if (search) startSearch(item, session)
        return session
    }

    /** Looks for [item]'s links on every source, once per session. */
    private fun startSearch(item: Playable, session: LineupSession) {
        if (session.job != null) return
        if (session === playbackLineup) searchingSources = true
        session.job = scope.launch(Dispatchers.IO) {
            // Discover any extra provider versions ("Dune 4K" + "Dune") when Play started outside MovieDetail.
            val lib = library
            if (item.kind == PlayKind.Movie && !Extras.isExt(item.streamId) && lib != null && session.providerLinks.size <= 1) {
                val versions = runCatching { lib.movieVersions(item.streamId) }.getOrDefault(emptyList())
                if (versions.isNotEmpty()) {
                    session.providerLinks = versions.map { v ->
                        com.ziptv.sources.Sources.providerLink(lib.movieUrl(v.streamId, v.extension), v.name)
                    }
                    recomputeLineup(session)
                }
            }
            probeTopCandidates(session)

            val q = item.source
            val search = if (q != null) runCatching { sourceSearch(q) }.getOrNull() else null
            if (search == null) {
                session.finished.value = true
                return@launch
            }
            val lineupScope = this
            val collector = launch {
                search.found.collect { list ->
                    session.scrapedLinks = list
                    recomputeLineup(session)
                    lineupScope.probeTopCandidates(session)
                }
            }
            val finalScraped = runCatching { search.result.await() }.getOrDefault(emptyList())
            collector.cancel()
            session.scrapedLinks = finalScraped
            recomputeLineup(session)
            probeTopCandidates(session)
            session.finished.value = true
        }
    }

    @Synchronized
    private fun recomputeLineup(session: LineupSession) {
        val merged = (session.providerLinks + session.scrapedLinks).distinctBy { it.url }.map { l ->
            val p = session.probes[l.url] ?: return@map l
            val measuredHeight = p.maxHeight.toInt().takeIf { it > 0 }
            val totalB = p.totalBytes.toLong().takeIf { it > 0L }
            l.copy(
                height = measuredHeight ?: l.height,
                heightAdvertised = l.heightAdvertised || measuredHeight != null,
                sizeBytes = totalB ?: l.sizeBytes,
                fileSize = l.fileSize ?: totalB?.takeIf { it >= 10_000_000L }?.let { formatFileBytes(it) },
                declaredBps = p.declaredBps.toLong().takeIf { it > 0L } ?: l.declaredBps,
                probedBps = p.bps.toLong(),
                probeState = if (p.ok) 1 else -1,
            )
        }
        session.ranked.value = com.ziptv.sources.Sources.ranked(
            merged,
            platform.screen4k,
            audioLanguage,
            session.durationSecs,
            lan.throughputBps().toLong(),
            platform.caps,
        )
    }

    /** Probes the top unprobed candidates in the background so dead hosts sink and sustainable hosts win before Play. */
    private fun CoroutineScope.probeTopCandidates(session: LineupSession) {
        val candidates = session.ranked.value
            .filter { it.probeState == 0 && it.langTier(audioLanguage) > 0 }
            .take(3)
        for (c in candidates) {
            if (!session.probing.add(c.url)) continue
            launch(Dispatchers.IO) {
                try {
                    probeBudget.withPermit {
                        val cur = link
                        if (playbackLineup === session && cur != null && isTopRung(cur) &&
                            player.state.value == PlayerState.Playing &&
                            session.ranked.value.any { it.probeState == 1 && it.url != cur.url &&
                                it.audio == cur.audio && it.langTier(audioLanguage) > 0 && it.sustainable &&
                                (it.height in 1 until cur.height || (it.height == cur.height && it.requiredBps < cur.requiredBps)) }
                        ) return@withPermit
                        if (c.isProvider && nowPlaying != null && isSingleConnectionPlan()) return@withPermit
                        val p = lan.probeSource(c.url, headersText(c.headers), 196_608u, 4_500u)
                        ensureActive()
                        session.probes[c.url] = p
                        recomputeLineup(session)
                    }
                } finally {
                    session.probing.remove(c.url)
                }
            }
        }
    }

    /** The sources' links for a title (shared with the details page). */
    suspend fun sourceLinks(q: SourceQuery): List<com.ziptv.sources.SourceLink> = sourceSearch(q)?.result?.await().orEmpty()

    /** The (shared, cached) search for a title; null = no TMDB id to search by. */
    suspend fun sourceSearch(q: SourceQuery): com.ziptv.sources.SourceSearch? {
        val id = withContext(Dispatchers.IO) {
            q.imdb?.let { Extras.tmdbId(it, q.series) }
                ?: runCatching { tmdb.lookup(if (q.series) ContentKind.SERIES else ContentKind.MOVIE, q.title, q.year) }.getOrNull()
                    ?.tmdbId?.takeIf { it > 0 }?.toString()
                ?: Extras.tmdbIdByTitle(q.title, q.year, q.series)
        }
        val what = "${q.title}${q.year?.let { " ($it)" }.orEmpty()}${if (q.series) " S${q.season}E${q.episode}" else ""}"
        if (id == null) { DebugLog.add("Search $what: no TMDB id found, nothing to search by"); return null }
        DebugLog.add("Search $what: tmdb $id")
        return com.ziptv.sources.Sources.lookup(id, !q.series, q.season, q.episode)
    }

    private var sourceSearchJob: Job? = null

    /** Sources panel: ensure the lineup is synced to [sourceOptions]. */
    fun findSources() {
        val item = nowPlaying ?: return
        if (item.source == null) return
        if (item.file != null) { sourceOptions = emptyList(); return }
        val session = prepareLineup(item)
        sourceOptions = session.ranked.value
        searchingSources = !session.finished.value
    }

    /** Re-enables Auto (Adaptive) quality mode from the Sources menu and upgrades if a better sustainable rung exists. */
    fun enableAutoQuality() {
        val item = nowPlaying ?: return
        autoQuality = true
        throttledUntil.clear()
        val session = if (item.source != null && item.file == null) prepareLineup(item) else return
        val top = bestPlayable(session.ranked.value)
        val cur = link
        if (top != null && cur != null && top.url != cur.url && top.height > cur.height) {
            scope.launch {
                val conflict = cur.isProvider && top.isProvider && isSingleConnectionPlan()
                if (!conflict) swapSeamlessTo(item, top, urgent = false, maxDurationDiffMs = 20_000L)
            }
        }
    }

    /** Sources panel: manually pin [l] (turns Auto off) and cross-cut from the current position. */
    fun useSource(l: com.ziptv.sources.SourceLink?) {
        val item = nowPlaying ?: return
        val target = l ?: sourceOptions?.firstOrNull { it.isProvider } ?: return
        autoQuality = false
        applyManualSwitch(item, target)
    }

    /** Anime audio picker ("Japanese (Sub)" / "English (Dub)"): switches audio stream while keeping Auto setting intact. */
    fun selectAnimeAudio(l: com.ziptv.sources.SourceLink) {
        val item = nowPlaying ?: return
        applyManualSwitch(item, l)
    }

    private fun applyManualSwitch(item: Playable, target: com.ziptv.sources.SourceLink) {
        saveProgress()
        retry = 0; playError = null
        // Picked by hand: say so at once (the old source keeps playing underneath until the new one has a frame).
        finding = "Switching…"
        val cur = link
        val isPlaying = player.state.value == PlayerState.Playing || player.state.value == PlayerState.Paused
        scope.launch {
            val conflict = cur != null && cur.isProvider && target.isProvider && isSingleConnectionPlan()
            if (cur != null && isPlaying && !conflict) {
                // urgent: take over on the first decoded frame, not after the 4 s run-ahead Auto's smooth swaps use.
                val ok = swapSeamlessTo(item, target, urgent = true, maxDurationDiffMs = 600_000L)
                if (nowPlaying === item) finding = null
                if (!ok && nowPlaying === item) {
                    link = target
                    startStream(item, player.positionMs().takeIf { it > 0L })
                }
            } else {
                finding = null
                link = target
                startStream(item, player.positionMs().takeIf { it > 0L })
                watchPlayback(item, item.source?.let { prepareLineup(item) })
            }
        }
    }

    private suspend fun swapSeamlessTo(
        item: Playable,
        target: com.ziptv.sources.SourceLink,
        urgent: Boolean,
        maxDurationDiffMs: Long,
    ): Boolean {
        if (nowPlaying !== item) return false
        switching = true
        return try {
            val done = kotlinx.coroutines.CompletableDeferred<Boolean>()
            player.hardContent = isHardLink(target)
            player.switchSeamless(
                url = viaProxy(target),
                subtitles = subtitleSpecs(target),
                maxDurationDiffMs = maxDurationDiffMs,
                urgent = urgent,
            ) { ok -> done.complete(ok) }
            val ok = withTimeoutOrNull(if (isHardLink(target)) HARD_TIMEOUT_MS else 14_000L) { done.await() } ?: false
            if (ok && nowPlaying === item) {
                link = target
                saveProgress()
            }
            ok
        } finally {
            switching = false
        }
    }

    /** 4K, HDR or Dolby Vision: the hard streams Android plays in ExoPlayer ([VideoPlayer.hardContent]). */
    private fun isHardLink(l: com.ziptv.sources.SourceLink): Boolean =
        l.is4k || l.formats.any { it == "HDR10" || it == "HDR10+" || it == "HDR" || it == "HLG" || it == "Dolby Vision" }

    /** The best 4K link not yet failed, in the lineup's order; preferred language first. */
    private fun next4k(pool: List<com.ziptv.sources.SourceLink>): com.ziptv.sources.SourceLink? {
        val left = pool.filter { it.is4k && it.url !in deadUrls && it.probeState >= 0 }
        return Sources.preferredAutoSource(left, audioLanguage, platform.caps) ?: left.maxByOrNull { it.langTier(audioLanguage) }
    }

    private fun isTopRung(l: com.ziptv.sources.SourceLink): Boolean =
        if (platform.screen4k) l.is4k else l.isHd

    /** Before something below 4K plays although there were 4K links: says why none of them does. */
    private suspend fun explainNo4k(item: Playable, session: LineupSession, next: com.ziptv.sources.SourceLink, cause: String? = null) {
        if (next.is4k || (!platform.screen4k && link?.is4k != true)) return
        val all = session.ranked.value.filter { it.is4k }
        val bad = all.firstOrNull { it.url in deadUrls } ?: all.firstOrNull { it.probeState < 0 } ?: all.firstOrNull { !platform.caps.decodes(it.formats) } ?: return
        finding = "4K won't play. Checking why…"
        val why = if (!platform.caps.decodes(bad.formats)) "this device can't show its format" else {
            val (code, body) = httpPeek(bad.url, bad.headers)
            if (code == 0) "its host didn't answer" else linkTrouble(code, body) ?: cause ?: "the player couldn't open it"
        }
        if (nowPlaying !== item) return
        DebugLog.add("  no 4K: $why (${all.size} links, ${bad.source})")
        finding = "4K won't play: $why.\nSwitching to ${if (next.height > 0) "${if (next.isHd) 1080 else next.height}p" else "another source"}."
        delay(3_500)
        if (nowPlaying === item) finding = null
    }

    private fun bestPlayable(pool: List<com.ziptv.sources.SourceLink>, nowMs: Long = System.currentTimeMillis()): com.ziptv.sources.SourceLink? {
        val alive = pool.filter { it.url !in deadUrls && it.probeState >= 0 }
        return Sources.preferredAutoSource(alive.filter { (throttledUntil[it.url] ?: 0L) <= nowMs }, audioLanguage, platform.caps)
            ?: alive.firstOrNull()
            ?: pool.firstOrNull { it.url !in deadUrls }
    }

    private fun pickStepDown(
        cur: com.ziptv.sources.SourceLink,
        pool: List<com.ziptv.sources.SourceLink>,
        measuredBps: Long,
        nowMs: Long,
    ): com.ziptv.sources.SourceLink? {
        val minLang = cur.langTier(audioLanguage).coerceAtMost(1)
        val candidates = pool.filter { c ->
            c.url != cur.url &&
                c.url !in deadUrls &&
                c.probeState >= 0 &&
                (throttledUntil[c.url] ?: 0L) <= nowMs &&
                c.audio == cur.audio &&
                c.langTier(audioLanguage) >= minLang &&
                (cur.langTier(audioLanguage) == 0 || c.langTier(audioLanguage) > 0) &&
                c.url !in stalledUrls && c.height > 0 && Sources.rung(c) <= Sources.rung(cur)
        }
        return candidates.sortedWith(
            compareByDescending<com.ziptv.sources.SourceLink> { platform.caps.decodes(it.formats) }
                .thenByDescending { Sources.rung(it) } // the other links of this quality first
                .thenByDescending { measuredBps <= 0L || it.requiredBps <= measuredBps }
                .thenByDescending { it.height }
                .thenByDescending { it.hasKnownSize }
                .thenBy { it.requiredBps }
                .thenByDescending { it.family == cur.family }
                .thenByDescending { it.probeState }
        ).firstOrNull()
    }

    private fun pickStepUp(
        cur: com.ziptv.sources.SourceLink,
        ceiling: Int,
        pool: List<com.ziptv.sources.SourceLink>,
        nowMs: Long,
    ): com.ziptv.sources.SourceLink? {
        val curLang = cur.langTier(audioLanguage)
        return Sources.preferredAutoSource(pool.filter { c ->
            c.url != cur.url &&
                c.url !in deadUrls &&
                c.url !in incompatibleUpgradeUrls &&
                c.probeState >= 0 &&
                (throttledUntil[c.url] ?: 0L) <= nowMs &&
                c.audio == cur.audio &&
                c.langTier(audioLanguage) >= curLang &&
                Sources.rung(c) > Sources.rung(cur) && // 1080p for 804p is the same picture: no switch
                platform.caps.decodes(c.formats) &&
                (platform.screen4k || c.height <= ceiling)
        }, audioLanguage, platform.caps)
    }

    private fun watchPlayback(item: Playable, session: LineupSession? = null) {
        watchJob?.cancel()
        lineupCollectJob?.cancel()
        if (session != null) {
            sourceOptions = session.ranked.value
            searchingSources = session.job != null && !session.finished.value
            lineupCollectJob = scope.launch {
                launch {
                    session.ranked.collect { list ->
                        if (nowPlaying === item) sourceOptions = list
                    }
                }
                session.finished.collect { done ->
                    if (nowPlaying === item) searchingSources = session.job != null && !done
                }
            }
        }

        watchJob = scope.launch {
            val playStartedAt = System.nanoTime() / 1_000_000
            if (session != null && link == null && !tryRememberedLink(item, session) && nowPlaying === item) {
                startSearch(item, session)
                val what = if (item.kind == PlayKind.Episode) "episode" else "movie"
                // Checked links only: a dead one at the top would end the wait for a good one.
                fun ready() = session.ranked.value.any { it.probeState >= 0 && it.langTier(audioLanguage) > 0 && isTopRung(it) && (it.hasKnownSize || it.probeState > 0) } ||
                    bingeLink(item, session.ranked.value) != null
                val hasTopAlready = ready()
                if (!hasTopAlready && !session.finished.value) {
                    finding = if (session.ranked.value.isEmpty()) "Finding your $what…" else "Lining up best quality…"
                    // The best quality is worth a wait: something lower only once every source has answered, or after a while.
                    val since = System.nanoTime() / 1_000_000
                    while (nowPlaying === item && !ready() && !session.finished.value &&
                        System.nanoTime() / 1_000_000 - since < (if (session.ranked.value.any { it.probeState >= 0 }) INITIAL_LINEUP_MS else 28_000L)) delay(250)
                    if (!isActive || nowPlaying !== item) return@launch
                    finding = null
                }
                val initial = bingeLink(item, session.ranked.value) ?: bestPlayable(session.ranked.value)
                if (initial == null) {
                    // Wait until search finishes completely before declaring nothing found.
                    if (!session.finished.value) {
                        finding = "Finding your $what…"
                        runCatching { session.finished.first { it } }
                        finding = null
                    }
                    val retryInitial = bestPlayable(session.ranked.value)
                    if (retryInitial == null) {
                        if (researchedFor !== item) {
                            researchedFor = item
                            DebugLog.add("  no links: searching again")
                            lineups.remove(lineupKey(item))
                            watchPlayback(item, prepareLineup(item)) // replaces this job
                            return@launch
                        }
                        DebugLog.add("Not found: ${item.title} ${item.subtitle} (search gave no links)")
                        if (nowPlaying === item) { playError = "Not found on any source right now."; player.stop() }
                        return@launch
                    }
                    link = retryInitial
                } else {
                    link = initial
                }
                link?.let { explainNo4k(item, session, it) }
                if (nowPlaying !== item) return@launch
                startStream(item)
            }

            fun newTimeout() = PlaybackTimeout(item.seekable, System.nanoTime() / 1_000_000)
            var timeout = newTimeout()
            var playingSince = 0L
            var measuredRuntime = false
            var hasPlayed = false
            var continuousPlaySince = 0L
            var bufferingSince = 0L
            var lowSpeedSince = 0L
            var lastSwitchAt = playStartedAt
            var rememberedUrl: String? = null
            var audioCheckedFor: String? = null
            val recentStalls = ArrayDeque<Long>()

            var upgradeProbe: kotlinx.coroutines.Deferred<com.ziptv.core.SourceProbe?>? = null
            var upgradeFrom: String? = null
            var upgradeTo: String? = null

            fun cancelUpgradeProbe() {
                upgradeProbe?.cancel()
                upgradeProbe = null
                upgradeFrom = null
                upgradeTo = null
            }

            while (isActive && nowPlaying === item) {
                delay(500)
                if (switching) {
                    cancelUpgradeProbe()
                    timeout = newTimeout()
                    continue
                }
                val s = player.state.value
                val t = System.nanoTime() / 1_000_000
                val nowWall = System.currentTimeMillis()
                // Untagged dual-audio files start on track 1: switch to the preferred language's track once per stream
                // (anime links pick Sub/Dub on purpose; a later pick in the Audio menu is the user's).
                val streamUrl = link?.url ?: item.url
                if (s == PlayerState.Playing && audioCheckedFor != streamUrl && link?.audio == null) {
                    val tracks = player.audioTracks()
                    if (tracks.isNotEmpty()) {
                        audioCheckedFor = streamUrl
                        preferredAudioTrack(tracks, player.audioTrack(), audioLanguage)?.let(player::selectAudio)
                    }
                }
                val limit = if (item.source == null) LOAD_TIMEOUT_MS else if (link?.let(::isHardLink) == true) HARD_TIMEOUT_MS else LOAD_TIMEOUT_MS
                val stuck = timeout.expired(s, if (item.seekable) player.positionMs() else 0L, t, limit)

                if (!autoQuality || s != PlayerState.Playing || stuck || upgradeFrom != link?.url) {
                    cancelUpgradeProbe()
                }
                // Update duration in LineupSession once VLC knows the exact runtime so bitrate estimates sharpen.
                if (session != null && !measuredRuntime && s == PlayerState.Playing) {
                    val durS = (player.durationMs() / 1000L).toInt()
                    if (durS >= 180) {
                        measuredRuntime = true
                        if (session.durationSecs != durS) {
                            session.durationSecs = durS
                            recomputeLineup(session)
                        }
                    }
                }

                // ---- Adaptive Bitrate (ABR) for VOD in Auto mode ----
                val cur = link?.let { active -> session?.ranked?.value?.firstOrNull { it.url == active.url } ?: active }
                if (session != null && autoQuality && cur != null && !stuck && s !is PlayerState.Failed) {
                    if (s == PlayerState.Playing) {
                        hasPlayed = true
                        bufferingSince = 0L
                        if (continuousPlaySince == 0L) continuousPlaySince = t
                        val bps = lan.throughputBps().toLong()
                        if (session.probes[cur.url]?.isHls != true && cur.requiredBps > 0L && bps in 1L until (cur.requiredBps * 78L / 100L)) {
                            if (lowSpeedSince == 0L) lowSpeedSince = t
                        } else {
                            lowSpeedSince = 0L
                        }
                    } else if (s is PlayerState.Buffering && hasPlayed && !timeout.afterSeek(t)) {
                        if (bufferingSince == 0L) {
                            bufferingSince = t
                            probeTopCandidates(session)
                            recentStalls.addLast(t)
                            while (recentStalls.isNotEmpty() && t - recentStalls.first() > 60_000L) recentStalls.removeFirst()
                        }
                        continuousPlaySince = 0L
                    } else if (s == PlayerState.Paused) {
                        bufferingSince = 0L
                        lowSpeedSince = 0L
                    }

                    // 1. Step down seamlessly if the network cannot sustain the current quality rung.
                    val stallLong = hasPlayed && bufferingSince > 0L && (t - bufferingSince) >= 10_000L
                    val multiStall = hasPlayed && recentStalls.size >= 4
                    if (stallLong || multiStall) { // never while it plays smoothly, whatever the measured speed says
                        startSearch(item, session) // the saved link is too much for the connection: find others
                        cancelUpgradeProbe()
                        val bps = lan.throughputBps().toLong()
                        val lower = pickStepDown(cur, session.ranked.value, bps, nowWall)
                        if (lower != null) {
                            throttledUntil[cur.url] = nowWall + THROTTLE_COOLDOWN_MS; stalledUrls += cur.url
                            if (cur.is4k && !lower.is4k) finding = "4K is too heavy for this connection.\nSwitching to ${if (lower.isHd) 1080 else lower.height}p."
                            bufferingSince = 0L; lowSpeedSince = 0L; recentStalls.clear()
                            val conflict = cur.isProvider && lower.isProvider && isSingleConnectionPlan()
                            val ok = if (conflict) {
                                val pos = player.positionMs().takeIf { it > 0L }
                                link = lower
                                startStream(item, pos)
                                true
                            } else {
                                swapSeamlessTo(item, lower, urgent = s is PlayerState.Buffering, maxDurationDiffMs = 22_000L)
                            }
                            finding = null
                            if (ok) {
                                lastSwitchAt = System.nanoTime() / 1_000_000
                                continuousPlaySince = lastSwitchAt
                                timeout = newTimeout()
                                continue
                            } else {
                                deadUrls += lower.url
                            }
                        }
                    }

                    // 2. Step up seamlessly when a higher rung finishes scraping or after sustained smooth playback.
                    val ceiling = if (platform.screen4k) 2160 else 1080
                    if (hasPlayed && s == PlayerState.Playing && !multiStall && lowSpeedSince == 0L && cur.height < ceiling && (t - lastSwitchAt) >= 12_000L) {
                        val higher = pickStepUp(cur, ceiling, session.ranked.value, nowWall)
                        if (upgradeTo != higher?.url) cancelUpgradeProbe()
                        if (higher != null) {
                            val wasThrottledBefore = throttledUntil.containsKey(higher.url)
                            val lateDiscovery = !wasThrottledBefore && (t - playStartedAt) <= 30_000L
                            val neededStable = if (lateDiscovery) 4_000L else UPGRADE_STABLE_MS
                            if (continuousPlaySince > 0L && (t - continuousPlaySince) >= neededStable) {
                                val pending = upgradeProbe
                                if (pending == null) {
                                    val conflict = cur.isProvider && higher.isProvider && isSingleConnectionPlan()
                                    if (!conflict) {
                                        upgradeFrom = cur.url
                                        upgradeTo = higher.url
                                        upgradeProbe = async(Dispatchers.IO) {
                                            probeBudget.withPermit {
                                                try {
                                                    lan.probeSource(higher.url, headersText(higher.headers), 1_048_576u, 6_000u)
                                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                                    throw cancelled
                                                } catch (_: Exception) {
                                                    null
                                                }
                                            }
                                        }
                                    }
                                } else if (pending.isCompleted) {
                                    val probe = pending.await()
                                    cancelUpgradeProbe()
                                    if (probe == null) {
                                        throttledUntil[higher.url] = nowWall + 90_000L
                                        continue
                                    }
                                    session.probes[higher.url] = probe
                                    recomputeLineup(session)
                                    if (!probe.ok) {
                                        deadUrls += higher.url
                                    } else if (probe.bps > 0uL && probe.bps.toLong() < (higher.requiredBps * 125L / 100L)) {
                                        throttledUntil[higher.url] = System.currentTimeMillis() + 90_000L
                                    } else if (nowPlaying === item && autoQuality) {
                                        val ok = swapSeamlessTo(item, higher, urgent = false, maxDurationDiffMs = 3_500L)
                                        if (ok) {
                                            lastSwitchAt = System.nanoTime() / 1_000_000
                                            continuousPlaySince = lastSwitchAt
                                            timeout = newTimeout()
                                            continue
                                        } else {
                                            incompatibleUpgradeUrls += higher.url
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (!stuck && (s == PlayerState.Playing || s == PlayerState.Paused)) {
                    if (s == PlayerState.Playing) player.durationMs().takeIf { it > 0 }?.let { lastLeftMs = it - player.positionMs() }
                    if (playingSince == 0L) playingSince = t
                    if (timeout.lastProgress - playingSince > 10_000) {
                        retry = 0
                        // Played cleanly for 10 s: reopen on it next time, and the next episode follows it.
                        link?.takeIf { session != null && it.url != rememberedUrl }?.let { rememberedUrl = it.url; rememberLink(item, it) }
                    }
                    continue
                }
                playingSince = 0
                // A live stream never "ends": Ended there is the provider dropping the connection. A movie/episode that
                // "ends" far from its end (or before it ever played) is a source that failed to open: try the next one.
                // ponytail: a VOD whose length VLC never reports counts as failed too; none seen so far.
                val earlyEnd = s == PlayerState.Ended && (item.live || lastLeftMs > 60_000)
                if (s !is PlayerState.Failed && !earlyEnd && !stuck) continue
                DebugLog.add("  failed (${if (stuck) "no progress: " + when (s) { is PlayerState.Buffering -> "buffering ${s.percent}%"; PlayerState.Playing -> "frozen at ${player.positionMs() / 1000}s"; else -> "never opened" } else if (earlyEnd) "ended early" else (s as? PlayerState.Failed)?.message ?: "error"}): ${link?.source ?: "provider"}${probeNote(session, link?.url)}")
                if (session != null) {
                    saveProgress()
                    val failedLink = link
                    startSearch(item, session)
                    link?.url?.let { failed ->
                        deadUrls += failed
                        val key = memoryKey(item)
                        launch(Dispatchers.IO) { if (linkMemory.get(key)?.url == failed) linkMemory.remove(key) }
                    }
                    // A 4K link picked by hand: the other 4K links first, Auto's choice (often 1080p) only when none is left.
                    var next = (if (!autoQuality && failedLink != null && failedLink.height >= 2160) next4k(session.ranked.value) else null)
                        ?.also { DebugLog.add("  you picked 4K: trying the next 4K link (${it.source})") }
                        ?: bestPlayable(session.ranked.value)
                    // The provider's copy can fail before the other sources are found: wait for them instead of
                    // showing "Try again" while the search is still running.
                    fun lower() = next == null || (failedLink != null && Sources.rung(next!!) < Sources.rung(failedLink))
                    if (lower() && !session.finished.value) {
                        player.stop()
                        finding = "Finding another source…"
                        withTimeoutOrNull(if (next == null) 60_000L else INITIAL_LINEUP_MS) {
                            while (lower() && !session.finished.value) { delay(500); next = bestPlayable(session.ranked.value) }
                        }
                        finding = null
                        if (nowPlaying !== item) break
                        next = bestPlayable(session.ranked.value)
                    }
                    val to = next
                    if (to != null) {
                        val at = player.positionMs().takeIf { it > 0L }
                        explainNo4k(item, session, to, if (stuck) "it loads too slowly" else (s as? PlayerState.Failed)?.message?.replaceFirstChar { it.lowercase() })
                        if (nowPlaying !== item) break
                        link = to
                        startStream(item, at)
                        timeout = newTimeout()
                        hasPlayed = false; continuousPlaySince = 0L; bufferingSince = 0L; lowSpeedSince = 0L; recentStalls.clear()
                        continue
                    }
                    // Every link found failed. Source links expire (tokens, sessions): search once more before giving up.
                    if (researchedFor !== item && item.source != null) {
                        researchedFor = item
                        DebugLog.add("  all ${session.ranked.value.size} links failed: searching again")
                        lineups.remove(lineupKey(item)); link = null // deadUrls kept: an identical URL is the same dead link
                        watchPlayback(item, prepareLineup(item)) // replaces this job
                        break
                    }
                    DebugLog.add("Gave up: ${item.title} ${item.subtitle} (all ${session.ranked.value.size} links failed)")
                    if (nowPlaying === item) {
                        playError = if (Extras.isExt(item.url)) "Not found on any source right now." else "Your provider and the other sources couldn't play it."
                        player.stop()
                    }
                    break
                }
                if (retry >= MAX_RETRIES) {
                    playError = "Tried 5 times. " + ((s as? PlayerState.Failed)?.message ?: "The stream did not start.")
                    player.stop()
                    break
                }
                retry++
                delay(1_000L * retry)
                if (nowPlaying !== item) break
                saveProgress()
                startStream(item)
                timeout = newTimeout()
            }
        }
    }

    /** For the debug log: could this device reach the link's host before playing (blocked network vs player)? */
    private fun probeNote(session: LineupSession?, url: String?): String {
        val p = url?.let { session?.probes?.get(it) } ?: return " (host not probed)"
        return if (p.ok) " (host answered, ${p.bps / 8_000u} kB/s)" else " (host didn't answer the probe)"
    }

    /** "Try again" on the failure message: a fresh round of attempts. */
    fun retryNow() {
        val item = nowPlaying ?: return
        retry = 0; playError = null; link = null
        deadUrls.clear(); throttledUntil.clear()
        lineups[lineupKey(item)]?.takeIf { it.finished.value }?.let { lineups.remove(lineupKey(item)) }
        val session = item.source?.takeIf { item.file == null }?.let { prepareLineup(item) }
        if (session == null) startStream(item)
        watchPlayback(item, session)
    }

    fun stop() {
        pip = false
        sourceSearchJob?.cancel(); searchingSources = false
        lineupCollectJob?.cancel()
        upNextJob?.cancel(); upNext = null
        progressJob?.cancel()
        watchJob?.cancel(); retry = 0; playError = null; link = null; finding = null; sourceOptions = null
        switching = false; deadUrls.clear(); throttledUntil.clear(); incompatibleUpgradeUrls.clear()
        saveProgress()
        player.stop()
        nowPlaying = null
        val previousLineup = playbackLineup
        playbackLineup = null
        previousLineup?.let { releaseUnusedLineup(it) }
        fullscreen = false
    }

    private var lastCloudBackup = 0L

    private fun startProgressSaver() {
        progressJob = scope.launch {
            while (isActive) { delay(10_000); saveProgress() }
        }
    }

    private fun saveProgress() {
        val item = nowPlaying ?: return
        val key = item.progressKey ?: return
        val dur = player.durationMs()
        // ponytail: once "Up next" showed, seeking back still counts as watched; clears on the next play.
        val pos = if (key == watchedKey) dur else player.positionMs()
        if (pos < 5_000 || dur <= 0) return
        if (pos * 100 >= dur * 95) downloads.watched(item)
        val kind = if (item.kind == PlayKind.Movie) ContentKind.MOVIE else ContentKind.SERIES
        val p = WatchProgress(key, kind, item.title, item.subtitle, item.image, item.streamId, item.extension, item.seriesId,
            pos, dur, System.currentTimeMillis() / 1000)
        user?.setProgress(p); userVersion++
        val now = System.currentTimeMillis()
        val pid = active?.remoteId ?: active?.id ?: ""
        if (profiles.main && now - lastCloudBackup > 30_000) { // companion hand-off mirror, throttled (built-in titles too: ext ids play anywhere)
            lastCloudBackup = now
            scope.launch(Dispatchers.IO) { cloud.recordHistory(pid, p) }
        }
    }

    /** What [withNextEpisodes] gives without going online: a finished episode's next one isn't in yet. */
    fun unfinished(cont: List<WatchProgress>) = notRemoved(cont, removedCards()).filter { it.durationMs <= 0 || it.positionMs * 100 < it.durationMs * 95 }

    /** Continue Watching: a show whose newest episode was watched to the end gets its next episode instead, at 0:00
     *  (the row says "Next episode"); the last episode leaves the row. Blocking: reads episode lists. */
    suspend fun withNextEpisodes(cont: List<WatchProgress>): List<WatchProgress> = notRemoved(cont, removedCards()).mapNotNull { p ->
        if (p.durationMs <= 0 || p.positionMs * 100 < p.durationMs * 95) return@mapNotNull p
        val lib = library ?: return@mapNotNull null
        val sid = p.seriesId ?: return@mapNotNull null
        val show = p.title.substringBefore(" · ")
        val eps = runCatching { episodes(lib, sid, show, null) }.getOrNull() ?: return@mapNotNull null
        val e = eps.getOrNull(eps.indexOfFirst { it.id == p.streamId }.takeIf { it >= 0 }?.plus(1) ?: return@mapNotNull null)
            ?: return@mapNotNull null
        p.copy(key = "episode:${e.id}", title = "$show · S${e.season}E${e.number}", subtitle = e.title.ifBlank { "Episode ${e.number}" },
            image = e.image ?: p.image, streamId = e.id, extension = e.extension, positionMs = 0, durationMs = e.durationSecs.toLong() * 1000)
    }

    /** What the row's X took off, and when (unix s), by [cardId]. */
    private fun removedCards(): Map<String, Long> = runCatching {
        org.json.JSONObject(user?.setting("continue_removed") ?: "{}").let { j -> j.keys().asSequence().associateWith { j.optLong(it) } }
    }.getOrDefault(emptyMap())

    /** The X on a Continue Watching card. Only the card goes: the position and Watched marks stay, and watching it again brings it back. */
    fun removeFromContinue(p: WatchProgress) {
        val all = removedCards() + (cardId(p) to System.currentTimeMillis() / 1000)
        setSetting("continue_removed", org.json.JSONObject(all.entries.sortedByDescending { it.value }.take(300).associate { it.key to it.value }).toString())
    }

    fun resume(p: WatchProgress) {
        val lib = library ?: return
        val movie = p.kind == ContentKind.MOVIE
        val se = Regex("""S(\d+)E(\d+)""").find(p.title.substringAfter(" · ", ""))
        val q = SourceQuery(p.title.substringBefore(" · "), p.subtitle.takeIf { movie && it.matches(Regex("""\d{4}.*""")) }, !movie,
            se?.groupValues?.get(1)?.toInt(), se?.groupValues?.get(2)?.toInt(), Extras.imdbOf(if (movie) p.streamId else p.seriesId) ?: Extras.imdbOf(p.streamId))
        if (Extras.isExt(p.streamId)) {
            play(Playable(p.title, p.subtitle, p.streamId, if (movie) PlayKind.Movie else PlayKind.Episode, p.streamId, p.image, null, p.seriesId, q), full = true)
            return
        }
        // From the other device: the cloud keeps no file type, so find it in this catalog first.
        if (p.extension == null) {
            scope.launch {
                val ext = withContext(Dispatchers.IO) {
                    runCatching {
                        if (p.kind == ContentKind.MOVIE) lib.moviesByIds(listOf(p.streamId)).firstOrNull()?.extension
                        else p.seriesId?.let { sid -> lib.episodes(sid).firstOrNull { it.id == p.streamId }?.extension }
                    }.getOrNull()
                }
                resume(p.copy(extension = ext ?: "mp4"))
            }
            return
        }
        val url = if (p.kind == ContentKind.MOVIE) lib.movieUrl(p.streamId, p.extension) else lib.episodeUrl(p.streamId, p.extension)
        play(Playable(p.title, p.subtitle, url, if (p.kind == ContentKind.MOVIE) PlayKind.Movie else PlayKind.Episode,
            p.streamId, p.image, p.extension, p.seriesId, q), full = true)
    }

    fun playCatchup(ch: Channel, title: String, start: Long, end: Long) {
        val lib = library ?: return
        val minutes = ((end - start) / 60).toUInt().coerceAtLeast(1u)
        play(Playable(title, "Catch-up · ${ch.name}", lib.catchupUrl(ch.streamId, start, minutes), PlayKind.Catchup, ch.streamId, ch.logo), true)
    }

    // ------------------------------------------------------- movie playlists
    // "Transformers marathon": movies played back to back. Kept per playlist in the user store as
    // "name<TAB>id,id,..." lines (ponytail: plain text, no core change; move to the core if the TV page needs them).

    /** Movies still to come in the playlist that's playing (the current one excluded). */
    private var queue: List<Movie> = emptyList()
    private var keepQueue = false

    fun movieLists(): List<Pair<String, List<String>>> = userVersion.let {
        user?.setting("movie_lists").orEmpty().lines().filter { it.contains('\t') }.map { l ->
            l.substringBefore('\t') to l.substringAfter('\t').split(',').filter { it.isNotBlank() }
        }
    }

    private fun saveLists(lists: List<Pair<String, List<String>>>) =
        setSetting("movie_lists", lists.filter { it.second.isNotEmpty() }.joinToString("\n") { "${it.first}\t${it.second.joinToString(",")}" }.ifEmpty { null })

    /** Adds the movie to the list (creating it), or takes it out if it's already there. */
    fun toggleInList(name: String, movieId: String) {
        val n = name.replace(Regex("[\t\n\r]"), " ").trim().ifEmpty { return }
        val lists = movieLists().toMutableList()
        val i = lists.indexOfFirst { it.first.equals(n, ignoreCase = true) }
        if (i < 0) lists += n to listOf(movieId)
        else lists[i] = lists[i].first to lists[i].second.let { if (movieId in it) it - movieId else it + movieId }
        saveLists(lists)
    }

    fun deleteList(name: String) { if (openList == name) openList = null; saveLists(movieLists().filterNot { it.first == name }) }

    /** Moves the movie at [from] one place up (-1) or down (+1): play order. */
    fun moveInList(name: String, from: Int, by: Int) = saveLists(movieLists().map { (n, ids) ->
        if (n != name || from + by !in ids.indices) n to ids
        else n to ids.toMutableList().apply { add(from + by, removeAt(from)) }
    })

    /** Plays the list from [startAt]; each movie resumes where it was left, the next starts when it ends. */
    fun playList(name: String, startAt: Int = 0) {
        val lib = library ?: return
        val ids = movieLists().firstOrNull { it.first == name }?.second ?: return
        scope.launch {
            val movies = withContext(Dispatchers.IO) { lib.moviesByIds(ids) }.associateBy { it.streamId }.let { by -> ids.mapNotNull { by[it] } }
            val first = movies.getOrNull(startAt) ?: return@launch
            keepQueue = true
            queue = movies.drop(startAt + 1)
            play(moviePlayable(lib, first), full = true)
        }
    }

    fun moviePlayable(lib: Provider, m: Movie, copies: List<Movie> = emptyList()): Playable {
        val ext = Extras.isExt(m.streamId)
        val url = if (ext) m.streamId else lib.movieUrl(m.streamId, m.extension)
        val provCopies = if (ext) emptyList() else (copies.ifEmpty { listOf(m) }).map { c ->
            lib.movieUrl(c.streamId, c.extension) to c.name
        }
        return Playable(
            m.name, m.year ?: "Movie", url, PlayKind.Movie, m.streamId, m.poster, m.extension,
            source = SourceQuery(m.name, m.year, series = false, imdb = Extras.imdbOf(m.streamId)),
            providerCopies = provCopies,
        )
    }

    fun setSetting(key: String, value: String?) { user?.setSetting(key, value); userVersion++ }

    /** v9's Stream Format: some providers only serve live channels as HLS (.m3u8). */
    fun liveUrl(lib: Provider, id: String): String = lib.liveUrl(id).let {
        if (user?.setting("stream_format") == "m3u8" && it.endsWith(".ts")) it.dropLast(3) + ".m3u8" else it
    }

    /** Remembered per playlist; restarts the current stream so it takes effect now. */
    fun toggleDeinterlace() {
        val on = !player.deinterlace
        player.deinterlace = on
        user?.setSetting("deinterlace", if (on) "1" else null)
        userVersion++
        nowPlaying?.let { item -> val full = fullscreen; nowPlaying = null; play(item, full) }
        error = if (on) "Deinterlace on (smooth 60fps)" else "Deinterlace off"
    }

    /** The Upscaler / Anime4K switches (Settings, player), remembered per playlist. */
    val upscaleSetting get() = user?.setting("upscale") == "1"
    val anime4kSetting get() = user?.setting("anime4k") == "1"
    /** What's playing came from the Anime tab: there the Upscaler means Anime4K. */
    var playingAnime by mutableStateOf(false); private set
    /** The Upscaler is on and runs as Anime4K for what's playing (where the device can run it). */
    val upscaleAsAnime4k get() = upscaleSetting && playingAnime && player.anime4kSupported

    /** Sets the player from the switches: on anime the Upscaler is Anime4K instead of VLC's sharpen filter. */
    private fun applyPicture() {
        player.upscale = upscaleSetting && !upscaleAsAnime4k
        player.anime4k = anime4kSetting || upscaleAsAnime4k
    }

    /** Upscaler; restarts the current stream so VLC's filter takes effect now. */
    fun toggleUpscale() {
        val on = !upscaleSetting
        user?.setSetting("upscale", if (on) "1" else null)
        applyPicture()
        userVersion++
        nowPlaying?.let { item -> val full = fullscreen; nowPlaying = null; play(item, full) }
        error = when {
            !on -> "Upscaler off"
            upscaleAsAnime4k -> "Upscaler on (Anime4K for anime)"
            else -> "Upscaler on (sharper picture)"
        }
    }

    /**
     * The player's Upscaler menu: Off, Upscaler ([up]: VLC's sharpen, Anime4K on the Anime tab) or Anime4K ([a4k]:
     * everywhere). Restarts the stream only when the sharpen filter changes (VLC takes filters at open).
     */
    fun setUpscaler(up: Boolean, a4k: Boolean) {
        val restart = up != upscaleSetting
        user?.setSetting("upscale", if (up) "1" else null)
        user?.setSetting("anime4k", if (a4k) "1" else null)
        applyPicture()
        userVersion++
        if (restart) nowPlaying?.let { item -> val full = fullscreen; nowPlaying = null; play(item, full) }
        error = when {
            a4k -> "Anime4K on (crisper line art)"
            upscaleAsAnime4k -> "Upscaler on (Anime4K for anime)"
            up -> "Upscaler on (sharper picture)"
            else -> "Upscaler off"
        }
    }

    /** Anime4K (v9's line-art shader) on everything; a shader over the picture, so no restart. */
    fun toggleAnime4k() {
        val on = !anime4kSetting
        user?.setSetting("anime4k", if (on) "1" else null)
        applyPicture()
        userVersion++
        error = if (on) "Anime4K on (crisper line art)" else "Anime4K off"
    }

    /** Settings > Playback > Audio language (ISO code); English unless changed. Sources in it play first. */
    val audioLanguage: String get() = user?.setting("audio_lang") ?: "en"

    fun setAudioLanguage(code: String) {
        setSetting("audio_lang", code.takeIf { it != "en" })
        player.audioLanguage = code
        lineups.clear()
    }

    /** Picture size button: Fit -> Fill -> Stretch, remembered per playlist like the other picture settings. */
    fun nextPictureSize() {
        val next = PictureSize.entries[(player.pictureSize.ordinal + 1) % PictureSize.entries.size]
        player.pictureSize = next
        setSetting("picture", next.name.takeIf { next != PictureSize.Fit })
        error = when (next) { PictureSize.Fit -> "Fit"; PictureSize.Fill -> "Fill"; PictureSize.Stretch -> "Stretch" }
    }

    /** Records the live channel until the current show ends (1h when there's no guide). */
    fun recordNow() {
        val item = nowPlaying?.takeIf { it.live } ?: return
        val lib = library ?: return
        scope.launch {
            val t = System.currentTimeMillis() / 1000
            val end = withContext(Dispatchers.IO) {
                runCatching { lib.epg(item.streamId) }.getOrDefault(emptyList()).firstOrNull { it.start <= t && it.end > t }
            }
            val title = end?.title ?: item.title
            // One-stream plans: the player already holds the only connection, so the recorder's
            // would be refused (0-byte "Failed" recordings). Free it for the recording instead.
            val maxCons = withContext(Dispatchers.IO) { runCatching { lib.login().maxConnections }.getOrNull() } ?: 0u
            val single = maxCons == 1u
            if (single) stop()
            val id = recorder.record(item.url, title, item.title, t, end?.end ?: (t + 3600))
            liveRecordings = liveRecordings + (item.streamId to id)
            recordingsVersion++
            error = if (single) "Recording $title. Your plan allows one stream at a time, so playback stopped. It will be in Recordings."
                else "Recording $title"
        }
    }

    /** stream id -> recording id for "record now" captures, so the menu can offer Stop. */
    var liveRecordings by mutableStateOf<Map<String, String>>(emptyMap()); private set

    /** The running "record now" capture of this channel, if any (finished ones drop out). */
    fun recordingOf(streamId: String): String? {
        val id = liveRecordings[streamId] ?: return null
        val running = recorder.list().any { it.id == id && it.status == com.ziptv.core.RecordingStatus.RECORDING }
        if (!running) liveRecordings = liveRecordings - streamId
        return id.takeIf { running }
    }

    fun stopRecording(streamId: String) {
        liveRecordings[streamId]?.let { recorder.stop(it) }
        liveRecordings = liveRecordings - streamId
        recordingsVersion++
        error = "Recording stopped — it's in Recordings on Home"
    }

    /** Schedules a future (or current) programme; the app must stay open (same as v9). */
    fun recordProgramme(ch: Channel, title: String, start: Long, end: Long) {
        val lib = library ?: return
        val id = recorder.record(liveUrl(lib, ch.streamId), title, ch.name, start, end)
        recordingsVersion++
        error = "Recording scheduled: $title"
        // Already on air: it starts now, so free the connection now instead of on the next tick.
        if (start <= System.currentTimeMillis() / 1000) {
            freedFor += id
            scope.launch { freePlayerFor(title) }
        }
    }

    /** Recordings whose start already stopped playback (once each, so the user can resume watching). */
    private val freedFor = mutableSetOf<String>()

    /**
     * One-stream plans: a scheduled recording that starts while something plays gets refused by the
     * provider (0-byte "Failed"). Just before it starts, stop playback so the recorder gets the
     * connection — the same trade "Record this channel" makes. The recorder retries for about a
     * minute, so the 15 s tick is early enough. Also covers schedules made on the TV web page.
     */
    private suspend fun freeConnectionForSchedule() {
        if (nowPlaying == null) return
        val t = System.currentTimeMillis() / 1000
        val due = recorder.list().firstOrNull {
            it.status == com.ziptv.core.RecordingStatus.SCHEDULED && it.start - t <= 20 && it.id !in freedFor
        } ?: return
        freedFor += due.id
        freePlayerFor(due.title)
    }

    /** Stops playback when the plan allows a single stream. Local recordings don't use the provider. */
    private suspend fun freePlayerFor(title: String) {
        if (nowPlaying == null || nowPlaying?.kind == PlayKind.Recording) return
        val lib = library ?: return
        val maxCons = withContext(Dispatchers.IO) { runCatching { lib.login().maxConnections }.getOrNull() } ?: 0u
        if (maxCons != 1u) return
        stop()
        error = "Recording $title. Your plan allows one stream at a time, so playback stopped. It will be in Recordings."
    }

    fun playRecording(r: com.ziptv.core.Recording) {
        // file:///C:/… (VLC rejects File.toURI's single-slash "file:/C:/…").
        val url = java.io.File(r.path).toPath().toUri().toString()
        play(Playable(r.title, "Recording · ${r.channel}", url, PlayKind.Recording, r.id), full = true)
    }

    fun deleteRecording(r: com.ziptv.core.Recording) {
        recorder.delete(r.id); recordingsVersion++
    }

    fun setSleepTimer(minutes: Int?) {
        sleepAt = minutes?.let { System.currentTimeMillis() + it * 60_000L }
        error = minutes?.let { "Sleep timer: $it min" } ?: "Sleep timer off"
    }

    /** Sleep timer + reminders. */
    private suspend fun tick() {
        sleepAt?.let { if (System.currentTimeMillis() >= it) { sleepAt = null; stop() } }
        freeConnectionForSchedule()
        val due = user?.dueReminders(System.currentTimeMillis() / 1000, 60) ?: emptyList()
        if (due.isNotEmpty()) { dueReminder = due.first(); userVersion++ }
    }
}

/** A show is one Continue Watching card, whichever episode it's on. */
internal fun cardId(p: WatchProgress): String = p.seriesId?.let { "series:$it" } ?: p.key

/** Without the cards taken off since they were last watched, on this device or the paired one. */
internal fun notRemoved(cont: List<WatchProgress>, removed: Map<String, Long>): List<WatchProgress> =
    cont.filter { it.updatedAt > (removed[cardId(it)] ?: -1) }

/** "http://host:8080/get.php?username=U&password=P&type=m3u_plus" -> (host, U, P). */
fun parseM3uUrl(url: String): Triple<String, String, String>? {
    val q = url.substringAfter('?', "")
    if (q.isEmpty()) return null
    val params = q.split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
    val user = params["username"] ?: return null
    val pass = params["password"] ?: return null
    val host = url.substringBefore('?').substringBeforeLast('/')
    return Triple(host, user, pass)
}

/** "FHD", "4K"… from the provider's raw channel name. */
fun qualityBadge(rawName: String): String? {
    val n = rawName.uppercase()
    return when {
        Regex("""\b(4K|UHD|2160P?)\b""").containsMatchIn(n) -> "4K"
        Regex("""\b(FHD|1080P?)\b""").containsMatchIn(n) -> "FHD"
        Regex("""\b(HD|720P?)\b""").containsMatchIn(n) -> "HD"
        else -> null
    }
}

/** TV web tab zoom steps, the toolbar cycles through them: 100%, 75%, 60%, 50%. */
private val WEB_ZOOMS = listOf(1f, 0.75f, 0.6f, 0.5f)
