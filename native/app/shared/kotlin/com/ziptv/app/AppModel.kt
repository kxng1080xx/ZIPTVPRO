package com.ziptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import java.io.File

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

enum class Tab { Home, Live, Movies, Series, Search, Settings, Web }

sealed interface Screen {
    data object Welcome : Screen
    /** Launch with a saved playlist: logo while the cached catalog loads (was a flash of the activation code). */
    data object Loading : Screen
    data class Syncing(val message: String) : Screen
    data object Main : Screen
}

private const val MAX_RETRIES = 4
private const val LOAD_TIMEOUT_MS = 20_000L // loading this long with no picture counts as a failed attempt
private const val VOD_TIMEOUT_MS = 12_000L  // movies/episodes have a backup (the built-in sources), so give up on a link sooner

private const val FIND_4K_MS = 10_000L      // 4K screens: how long to look for a 4K source before playing the provider's copy

/** A source can keep reporting Playing after its media clock stops. */
internal class PlaybackTimeout(private val seekable: Boolean, startedAt: Long) {
    var lastProgress = startedAt
        private set
    private var lastPosition = -1L

    fun expired(state: PlayerState, position: Long, now: Long, limit: Long): Boolean {
        if (state == PlayerState.Paused || (state == PlayerState.Playing && (!seekable || position != lastPosition))) {
            lastProgress = now
        }
        lastPosition = position
        return (state == PlayerState.Playing || state is PlayerState.Buffering || state == PlayerState.Idle) &&
            now - lastProgress > limit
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
    /** Movies and episodes: what the built-in sources look for if the provider can't play it (extra titles: always). */
    val source: SourceQuery? = null,
    /** An episode's own description (the pause screen; movies use TMDB's). */
    val plot: String? = null,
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
        com.ziptv.sources.AnimeSources.dir = File(platform.dataDir) // anime source scripts are kept here
        if (platform.device == DeviceClass.Desktop) com.ziptv.plugins.configureDesktopQuickJs(File(platform.dataDir))
    }
    val recorder by lazy { com.ziptv.core.Recorder(File(platform.dataDir, "recordings").path) }
    /** Bumped when recordings change; the list also refreshes on a timer while one is running. */
    var recordingsVersion by mutableStateOf(0); private set
    val tmdb by lazy { com.ziptv.core.Tmdb(platform.tmdbToken(), File(platform.dataDir, "tmdb.json").path) }
    val cloud: Cloud = Cloud(File(platform.dataDir, "device_code").path, platform.cloudPlatform, platform.appVersion)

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
    /** Detail pages opened from elsewhere (Home, Search). */
    var openMovie by mutableStateOf<com.ziptv.core.Movie?>(null)
    /** Movie playlist page (Movies tab). */
    var openList by mutableStateOf<String?>(null)
    /** Actor page (Movies tab): their movies on this playlist. */
    var openPerson by mutableStateOf<com.ziptv.core.CastMember?>(null)
    var openSeries by mutableStateOf<com.ziptv.core.Series?>(null)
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

    private fun watchForNext(item: Playable) {
        upNextJob?.cancel(); upNext = null; upNextCancelled = false
        if (!(item.kind == PlayKind.Episode && item.seriesId != null) && !(item.kind == PlayKind.Movie && queue.isNotEmpty())) return
        upNextJob = scope.launch {
            var next: Playable? = null
            var looked = false
            while (isActive && nowPlaying === item) {
                delay(1000)
                val dur = player.durationMs(); val left = dur - player.positionMs()
                val ended = player.state.value == PlayerState.Ended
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
                upNextIn = (left / 1000).toInt().coerceAtLeast(0)
                if (ended || left <= 800) { playUpNext(); break }
            }
        }
    }

    private fun nextEpisode(item: Playable): Playable? {
        val lib = library ?: return null
        if (item.kind == PlayKind.Movie) return queue.firstOrNull()?.let { moviePlayable(lib, it) }
        val sid = item.seriesId ?: return null
        val eps = episodes(lib, sid, item.title.substringBefore(" · "), item.source?.year)
        val e = eps.getOrNull(eps.indexOfFirst { it.id == item.streamId }.takeIf { it >= 0 }?.plus(1) ?: return null) ?: return null
        return episodePlayable(lib, item.title.substringBefore(" · "), sid, item.source?.year, item.image, e, e.title.ifBlank { "Episode ${e.number}" })
    }

    /** A series' episodes, labelled as on IMDb/TMDB: the provider's (relabelled, gaps filled from Cinemeta), or Cinemeta's for an extra series. */
    fun episodes(lib: Provider, seriesId: String, name: String, year: String?): List<com.ziptv.core.Episode> {
        if (Extras.isExt(seriesId)) return Extras.episodes(seriesId)
        val own = lib.episodes(seriesId)
        val imdb = runCatching { Extras.imdbByTitle(name, year, series = true) }.getOrNull() ?: return own
        return Extras.relabel(own, runCatching { Extras.episodes(Extras.extId(imdb)) }.getOrDefault(emptyList()))
    }

    fun episodePlayable(lib: Provider, show: String, seriesId: String, year: String?, cover: String?, e: com.ziptv.core.Episode, subtitle: String) =
        Playable("$show · S${e.season}E${e.number}", subtitle,
            if (Extras.isExt(e.id)) e.id else lib.episodeUrl(e.id, e.extension), PlayKind.Episode, e.id, e.image ?: cover, e.extension, seriesId,
            SourceQuery(show, year, series = true, season = e.season.toInt(), episode = e.number.toInt(), imdb = Extras.imdbOf(seriesId) ?: Extras.imdbOf(e.id)),
            plot = e.plot.ifBlank { null })

    fun playUpNext() {
        val n = upNext ?: return
        upNext = null
        if (n.kind == PlayKind.Movie) { queue = queue.drop(1); keepQueue = true }
        play(n, full = true)
    }

    fun cancelUpNext() { upNextCancelled = true; upNext = null }

    private val logoIndex by lazy { platform.logoIndexJson() }

    fun start() {
        lan.setRecorder(recorder) // "Record" on the TV page records here
        lan.setTmdb(tmdb)         // TV page details: backdrop, plot, cast
        playlists.firstOrNull()?.let { open(it) }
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
        // Update check: 20 s after start, then every 30 min, so an app left open (PC, TV) still hears about
        // a release. "Later" silences that version until the next launch. 2 calls/hour: GitHub allows 60.
        scope.launch {
            delay(20_000) // after startup work
            while (isActive) {
                val u = withContext(Dispatchers.IO) { runCatching { com.ziptv.core.checkUpdate(platform.appVersion, platform.cloudPlatform) }.getOrNull() }
                if (u != null && u.version != dismissedUpdate) update = u
                delay(30 * 60_000L)
            }
        }
    }

    // ---------------------------------------------------------------- cloud

    /** Check in now (Settings opened): pairing done on the other device shows without waiting 5 min. */
    fun refreshCloud() { scope.launch { heartbeat() } }

    /** Activation, admin playlists, expiry. Offline = keep working with what we have. */
    private suspend fun heartbeat() {
        val s = withContext(Dispatchers.IO) { runCatching { cloud.heartbeat() }.getOrNull() } ?: return
        device = s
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
        user = UserStore(fileFor(p, "user"))
        player.deinterlace = user?.setting("deinterlace") == "1"
        player.upscale = user?.setting("upscale") == "1"
        player.pictureSize = PictureSize.entries.firstOrNull { it.name == user?.setting("picture") } ?: PictureSize.Fit
        player.audioLanguage = audioLanguage
        liveCategoryState.value = user?.setting("live_cat") ?: CAT_ALL
        userVersion++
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
        val p = active ?: return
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
                    error = "Some lists could not be downloaded (${summary.skipped.joinToString()}). Kept the previous copy."
                }
            } catch (e: CoreException) {
                error = e.message
                screen = if (catalogVersion > 0) Screen.Main else Screen.Welcome
            }
        }
    }

    // --------------------------------------------------------- user data

    fun isHiddenTab(tab: Tab) = active?.hiddenTabs?.any { it.equals(tab.name, ignoreCase = true) } == true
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
        val ch = zapList.firstOrNull { it.streamId == cur.streamId }
            ?: library?.channelsByIds(listOf(cur.streamId))?.firstOrNull() ?: return
        nowPlaying = null // force a fresh connection
        playChannel(ch, zapList.ifEmpty { listOf(ch) }, fullscreen)
    }

    /** Next/previous channel in the list playback started from. */
    fun zap(delta: Int) {
        val cur = nowPlaying?.takeIf { it.live } ?: return
        val i = zapList.indexOfFirst { it.streamId == cur.streamId }
        if (i < 0 || zapList.isEmpty()) return
        val next = zapList[(i + delta + zapList.size) % zapList.size]
        playChannel(next, zapList, full = fullscreen)
    }

    fun play(item: Playable, full: Boolean) {
        if (!keepQueue) queue = emptyList() // anything picked by hand ends a playlist run
        keepQueue = false
        // Same stream already running (preview -> fullscreen): just resize, never reconnect —
        // a restart costs a provider connection and is often refused on busy accounts.
        if (nowPlaying?.url == item.url && player.state.value !is PlayerState.Failed && playError == null) { fullscreen = full; return }
        sourceSearchJob?.cancel(); searchingSources = false
        progressJob?.cancel()
        saveProgress() // the item being replaced
        nowPlaying = item
        fullscreen = full
        retry = 0; playError = null; link = null; links = null; finding = null; sourceOptions = null; tried.clear(); providerLeft = false
        loadSegments(item)
        val hunt = wants4k(item)
        if (!hunt) startStream(item) // 4K hunt: the player starts once we know which copy
        item.progressKey?.let { startProgressSaver() }
        watchForNext(item)
        watchPlayback(item, hunt4k = hunt)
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

    /** "Skip intro" / "Skip recap": jump to where it ends. */
    fun skip(s: Segment) { player.seekTo(s.endMs) }

    /** 4K screens get 4K first, wherever it comes from: a non-4K provider copy waits for the sources' 4K link. */
    private fun wants4k(item: Playable) = platform.screen4k && item.source != null && !Extras.isExt(item.url) &&
        (item.kind == PlayKind.Movie || item.kind == PlayKind.Episode) && qualityBadge(item.title) != "4K"

    // ------------------------------------------------------ loading / retry
    // Every kind of playback (live, catch-up, movies, episodes, recordings): loading, then up to
    // MAX_RETRIES automatic retries, then a message with "Try again" (PlayerStatus draws it).

    /** 0 = first attempt; 1..MAX_RETRIES = which retry is loading now. */
    var retry by mutableStateOf(0); private set
    /** Set once every retry failed. */
    var playError by mutableStateOf<String?>(null); private set
    private var watchJob: Job? = null

    private fun startStream(item: Playable, resumeMs: Long? = null) {
        // A built-in source link once the provider failed; an extra title has nothing to play until one is found.
        val url = link?.let { viaProxy(it) } ?: item.url.takeUnless { Extras.isExt(it) } ?: return
        player.play(url, resumeMs ?: item.progressKey?.let { user?.progress(it) }?.positionMs ?: 0L) // VOD: back where it was
        link?.let { addSubtitles(item, it) }
    }

    /**
     * A source link's own subtitle files (anime SUB streams), added once it plays (VLC drops ones added before).
     * English comes on for a subbed link; the rest are in the Subtitles menu.
     */
    private fun addSubtitles(item: Playable, l: com.ziptv.sources.SourceLink) {
        if (l.subtitles.isEmpty()) return
        scope.launch {
            val until = System.currentTimeMillis() + 30_000
            while (player.state.value != PlayerState.Playing) { if (System.currentTimeMillis() > until || link !== l) return@launch; delay(300) }
            if (nowPlaying !== item || link !== l) return@launch
            // Subtitles in the audio-language setting (English if that has none), for subbed links.
            val pref = audioLanguage
            val pref3 = runCatching { java.util.Locale(pref).isO3Language }.getOrDefault(pref)
            val on = (l.subtitles.firstOrNull { it.lang == pref || it.lang == pref3 }
                ?: l.subtitles.firstOrNull { it.lang == "eng" || it.lang == "en" || it.label.startsWith("English") })
                ?.takeIf { l.audio?.endsWith("(Sub)") != false }
            for (s in l.subtitles) player.addSubtitle(viaProxy(s.url, s.headers, "sub.vtt"), select = s === on)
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

    // ------------------------------------------------------ built-in sources
    // Movies and episodes play from the provider first. If that fails (or the title is an extra one the
    // provider doesn't have), the built-in sources are searched and their links tried one by one, best first.

    /** "Hold on, finding your movie elsewhere…" while the sources are being searched; null otherwise. */
    var finding by mutableStateOf<String?>(null); private set
    /** The source link playing now; null = the provider's own stream. */
    var link by mutableStateOf<com.ziptv.sources.SourceLink?>(null); private set
    /** Links still to try if this one fails (best first). */
    private var links: MutableList<com.ziptv.sources.SourceLink>? = null
    /** Links already tried for what's playing (never retried). */
    private val tried = mutableSetOf<String>()
    /** A 4K source went first on a 4K screen: if it fails, the provider's copy is next. */
    private var providerLeft = false
    /** Every link found for what's playing, best first (the player's Sources panel); null = not looked up yet. */
    var sourceOptions by mutableStateOf<List<com.ziptv.sources.SourceLink>?>(null); private set
    var searchingSources by mutableStateOf(false); private set

    /** Through the LAN server: it sends the headers the host checks (VLC can't) and resumes a dropped file at the next byte. */
    private fun viaProxy(l: com.ziptv.sources.SourceLink): String = viaProxy(l.url, l.headers)

    /** [name] gives the player a file name to go by (subtitles: "sub.vtt"). */
    private fun viaProxy(url: String, headers: Map<String, String>, name: String? = null): String {
        val port = lan.port().toInt()
        if (port == 0) return url
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
        return "http://127.0.0.1:$port/src/play${name?.let { "/$it" } ?: ""}?u=${enc(url)}&h=${enc(headers.entries.joinToString("\n") { "${it.key}: ${it.value}" })}"
    }

    /** The sources' links for a title (shared with the details page's 4K check, so Play often finds them ready). */
    suspend fun sourceLinks(q: SourceQuery): List<com.ziptv.sources.SourceLink> = sourceSearch(q)?.result?.await().orEmpty()

    /** The (shared, cached) search for a title; null = no TMDB id to search by. */
    suspend fun sourceSearch(q: SourceQuery): com.ziptv.sources.SourceSearch? {
        val id = withContext(Dispatchers.IO) {
            q.imdb?.let { Extras.tmdbId(it, q.series) }
                ?: runCatching { tmdb.lookup(if (q.series) ContentKind.SERIES else ContentKind.MOVIE, q.title, q.year) }.getOrNull()
                    ?.tmdbId?.takeIf { it > 0 }?.toString()
                ?: Extras.tmdbIdByTitle(q.title, q.year, q.series)
        } ?: return null
        return com.ziptv.sources.Sources.lookup(id, !q.series, q.season, q.episode)
    }

    private var sourceSearchJob: Job? = null

    /** Sources panel: look the links up now (without switching to them). */
    fun findSources() {
        val item = nowPlaying ?: return
        val q = item.source ?: return
        if (sourceOptions != null || searchingSources) return
        searchingSources = true
        sourceSearchJob = scope.launch {
            val found = runCatching { sourceLinks(q) }.getOrDefault(emptyList())
            if (!isActive || nowPlaying !== item) return@launch
            sourceOptions = com.ziptv.sources.Sources.ranked(found, platform.screen4k, audioLanguage)
            searchingSources = false
        }
    }

    /** Sources panel: play [l] (null = the provider's stream) from the current position; a failure moves on to the links after it. */
    fun useSource(l: com.ziptv.sources.SourceLink?) {
        val item = nowPlaying ?: return
        saveProgress()
        val all = sourceOptions.orEmpty()
        link = l
        links = if (l == null) null else all.drop(all.indexOf(l) + 1).toMutableList()
        retry = 0; playError = null; finding = null; providerLeft = false
        l?.let { tried += it.url }
        startStream(item, player.positionMs().takeIf { it > 0 })
        watchPlayback(item)
    }

    /** Plays the next source link, searching the first time. False = nothing (left) to try. */
    private suspend fun nextSource(item: Playable): Boolean {
        val q = item.source ?: return false
        val list = links ?: run {
            val what = if (item.kind == PlayKind.Episode) "episode" else "movie"
            finding = if (Extras.isExt(item.url)) "Finding your $what…" else "Hold on, finding your $what elsewhere…"
            val found = runCatching { sourceLinks(q) }.getOrDefault(emptyList())
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (nowPlaying !== item) return false
            finding = null
            val ranked = com.ziptv.sources.Sources.ranked(found, platform.screen4k, audioLanguage)
            if (nowPlaying === item) sourceOptions = ranked
            ranked.filter { it.url !in tried }.toMutableList().also { links = it }
        }
        if (nowPlaying !== item) return false
        link = list.removeFirstOrNull() ?: return false
        tried += link!!.url
        startStream(item)
        return true
    }

    private fun watchPlayback(item: Playable, hunt4k: Boolean = false) {
        watchJob?.cancel()
        watchJob = scope.launch {
            if (hunt4k) {
                // Already found by the details page (its 4K badge) = instant; else up to FIND_4K_MS.
                finding = "Looking for 4K…"
                val l = item.source?.let { q ->
                    runCatching { withTimeoutOrNull(FIND_4K_MS) { sourceSearch(q)?.found?.first { f -> f.any { it.is4k && it.langTier(audioLanguage) > 0 } } } }.getOrNull()
                }?.filter { it.is4k && it.langTier(audioLanguage) > 0 }?.maxByOrNull { it.langTier(audioLanguage) } // 4K in your language
                if (!isActive || nowPlaying !== item) return@launch
                finding = null
                if (l != null) { link = l; tried += l.url; providerLeft = true }
                startStream(item)
            }
            if (Extras.isExt(item.url) && link == null && !nextSource(item)) {
                if (nowPlaying === item) { playError = "Not found on any source right now."; player.stop() }
                return@launch
            }
            fun newTimeout() = PlaybackTimeout(item.seekable, System.nanoTime() / 1_000_000)
            var timeout = newTimeout()
            var playingSince = 0L
            while (isActive && nowPlaying === item) {
                delay(500)
                val s = player.state.value
                val t = System.nanoTime() / 1_000_000
                val limit = if (item.source != null) VOD_TIMEOUT_MS else LOAD_TIMEOUT_MS
                val stuck = timeout.expired(s, if (item.seekable) player.positionMs() else 0L, t, limit)
                if (!stuck && (s == PlayerState.Playing || s == PlayerState.Paused)) {
                    if (playingSince == 0L) playingSince = t
                    if (timeout.lastProgress - playingSince > 10_000) retry = 0
                    continue
                }
                playingSince = 0
                // A live stream never "ends": Ended there is the provider dropping the connection.
                if (s !is PlayerState.Failed && !(item.live && s == PlayerState.Ended) && !stuck) continue
                if (item.source != null) {
                    // Movies/episodes: one go on the provider, then each source link once.
                    saveProgress()
                    if (providerLeft) { // the 4K source failed: the provider's own copy
                        providerLeft = false; link = null; startStream(item); timeout = newTimeout(); continue
                    }
                    if (nextSource(item)) { timeout = newTimeout(); continue }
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
                delay(1_000L * retry) // 1, 2, 3, 4 s: gives a busy provider room
                if (nowPlaying !== item) break
                saveProgress()
                startStream(item)
                timeout = newTimeout()
            }
        }
    }

    /** "Try again" on the failure message: a fresh round of attempts. */
    fun retryNow() {
        val item = nowPlaying ?: return
        retry = 0; playError = null; link = null; links = null
        startStream(item)
        watchPlayback(item)
    }

    fun stop() {
        pip = false
        sourceSearchJob?.cancel(); searchingSources = false
        upNextJob?.cancel(); upNext = null
        progressJob?.cancel()
        watchJob?.cancel(); retry = 0; playError = null; link = null; links = null; finding = null; sourceOptions = null
        saveProgress()
        player.stop()
        nowPlaying = null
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
        val pos = player.positionMs(); val dur = player.durationMs()
        if (pos < 5_000 || dur <= 0) return
        val kind = if (item.kind == PlayKind.Movie) ContentKind.MOVIE else ContentKind.SERIES
        val p = WatchProgress(key, kind, item.title, item.subtitle, item.image, item.streamId, item.extension, item.seriesId,
            pos, dur, System.currentTimeMillis() / 1000)
        user?.setProgress(p); userVersion++
        val now = System.currentTimeMillis()
        val pid = active?.remoteId ?: active?.id ?: ""
        if (now - lastCloudBackup > 30_000 && !Extras.isExt(item.streamId)) { // companion hand-off mirror, throttled (extras: this device only)
            lastCloudBackup = now
            scope.launch(Dispatchers.IO) { cloud.recordHistory(pid, p) }
        }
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
        val movies = lib.moviesByIds(ids).associateBy { it.streamId }.let { by -> ids.mapNotNull { by[it] } }
        val first = movies.getOrNull(startAt) ?: return
        keepQueue = true
        queue = movies.drop(startAt + 1)
        play(moviePlayable(lib, first), full = true)
    }

    fun moviePlayable(lib: Provider, m: Movie) =
        Playable(m.name, m.year ?: "Movie", if (Extras.isExt(m.streamId)) m.streamId else lib.movieUrl(m.streamId, m.extension),
            PlayKind.Movie, m.streamId, m.poster, m.extension, source = SourceQuery(m.name, m.year, series = false, imdb = Extras.imdbOf(m.streamId)))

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

    /** Upscaler, remembered per playlist; restarts the current stream so it takes effect now. */
    fun toggleUpscale() {
        val on = !player.upscale
        player.upscale = on
        user?.setSetting("upscale", if (on) "1" else null)
        userVersion++
        nowPlaying?.let { item -> val full = fullscreen; nowPlaying = null; play(item, full) }
        error = if (on) "Upscaler on (sharper picture)" else "Upscaler off"
    }

    /** Settings > Playback > Audio language (ISO code); English unless changed. Sources in it play first. */
    val audioLanguage: String get() = user?.setting("audio_lang") ?: "en"

    fun setAudioLanguage(code: String) {
        setSetting("audio_lang", code.takeIf { it != "en" })
        player.audioLanguage = code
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
