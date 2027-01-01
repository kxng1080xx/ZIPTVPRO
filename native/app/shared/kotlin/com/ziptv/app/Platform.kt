package com.ziptv.app

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow

/**
 * How the user drives the app. Detected once at startup, never switched by the user:
 *  - Tv: Android TV / Fire TV / projectors / anything without a touchscreen -> D-pad first, 10-foot sizing
 *  - Touch: phones and tablets
 *  - Desktop: mouse + keyboard
 * Layout density (compact vs wide) is decided separately from the window width.
 */
enum class DeviceClass { Tv, Touch, Desktop }

sealed interface PlayerState {
    data object Idle : PlayerState
    data class Buffering(val percent: Int) : PlayerState
    data object Playing : PlayerState
    data object Paused : PlayerState
    /** Reached the end of a VOD file (auto-next hooks on this). */
    data object Ended : PlayerState
    data class Failed(val message: String) : PlayerState
}

/** How the picture fills the screen: whole picture (black bars), zoomed to fill (edges cut), or stretched. */
enum class PictureSize { Fit, Fill, Stretch }

/** An audio or subtitle track. id -1 = "off" (subtitles). */
data class Track(val id: Int, val name: String)

/**
 * VLC's audio-language option only matches tracks tagged with a language; dual-audio rips often aren't, so the first
 * track (Hindi, Russian…) plays. When the track on isn't in [lang] but another one's name says it is ("Track 2 -
 * [English]", "ENG 5.1"), that one. null = keep the current track.
 */
internal fun preferredAudioTrack(tracks: List<Track>, current: Int, lang: String): Int? {
    val locale = java.util.Locale(lang)
    val words = setOf(lang, runCatching { locale.isO3Language }.getOrDefault(""), locale.getDisplayLanguage(java.util.Locale.ENGLISH))
        .map { it.lowercase() }.filter { it.isNotBlank() }.toSet()
    fun speaks(t: Track) = Regex("[a-z]+").findAll(t.name.lowercase()).any { it.value in words }
    if (tracks.size < 2 || tracks.firstOrNull { it.id == current }?.let(::speaks) == true) return null
    return tracks.firstOrNull(::speaks)?.id
}

/** A resume seek can jump from zero to the requested time before the decoder starts. */
internal class SwitchProgress(resumeMs: Long) {
    private val earliest = (resumeMs - 2_000).coerceAtLeast(0)
    private var previous: Long? = null

    fun advanced(playing: Boolean, positionMs: Long): Boolean {
        val last = previous
        previous = positionMs.takeIf { playing && it >= earliest }
        return previous != null && last != null && positionMs > last
    }
}

data class PlaybackDiagnostics(val bufferingMs: Long, val droppedFrames: Int?)

/** libVLC on Android, vlcj (VLC 3) on desktop. */
interface VideoPlayer {
    val state: StateFlow<PlayerState>
    /** Deinterlace (yadif2x = smooth 50/60 fps on interlaced sports/news). Applies on the next play(). */
    var deinterlace: Boolean
    /** Upscaler: sharpen filter (+ high-quality scaling on PC). Applies on the next play(). */
    var upscale: Boolean
    /** [deinterlace] and [upscale] work here (not on a Samsung TV: its own player processes the picture). */
    val filters: Boolean get() = true
    /** This device can run [anime4k] (PC; Android 13+). */
    val anime4kSupported: Boolean get() = false
    /** v9's Anime4K line-art shader ([ANIME4K_SKSL]) over the picture. Applies at once. */
    var anime4k: Boolean
        get() = false
        set(_) {}
    /** Applies at once. */
    var pictureSize: PictureSize
    /** Preferred audio language (ISO code, "en"): files with several audio tracks start on it. Next play(). */
    var audioLanguage: String
    /** The next play() / switchSeamless() is 4K, HDR or Dolby Vision: Android opens that in ExoPlayer, desktop gives it a bigger network cache. */
    var hardContent: Boolean
        get() = false
        set(_) {}
    /** The engine playing now ("VLC", "ExoPlayer"), for the Info panel; "" = the only one there is. */
    val engine: String get() = ""
    /** startMs > 0 resumes a movie/episode where the user left off. */
    fun play(url: String, startMs: Long = 0)
    fun togglePause()
    fun stop()
    fun release()
    fun positionMs(): Long
    fun durationMs(): Long
    /** The picture's real size (width to height) once playing; null = not known yet. */
    fun videoSize(): Pair<Int, Int>? = null
    fun diagnostics(): PlaybackDiagnostics? = null
    fun seekTo(ms: Long)
    fun audioTracks(): List<Track>
    fun subtitleTracks(): List<Track>
    fun selectAudio(id: Int)
    fun selectSubtitle(id: Int)
    /** The audio / subtitle track on now (-1 = none / unknown). */
    fun audioTrack(): Int = -1
    fun subtitleTrack(): Int = -1
    /** Adds a subtitle file (http URL) to what's playing; [select] turns it on. */
    fun addSubtitle(url: String, select: Boolean) {}
    /**
     * Cross-cuts to [url] (another quality rung of the same movie/episode): pre-buffers a muted standby decoder
     * slightly ahead on desktop (or pre-warms the upstream stream on Android's hardware SurfaceView), verifies
     * duration compatibility within [maxDurationDiffMs] so Extended/Director's Cuts don't jump mid-scene, and swaps.
     */
    fun switchSeamless(
        url: String,
        subtitles: List<Pair<String, Boolean>> = emptyList(),
        maxDurationDiffMs: Long = 20_000L,
        urgent: Boolean = false,
        onResult: (Boolean) -> Unit = {},
    ) {
        play(url, positionMs())
        subtitles.forEach { (u, sel) -> addSubtitle(u, sel) }
        onResult(true)
    }
    /** 0..100 */
    var volume: Int
    var muted: Boolean

    @Composable
    fun Surface(modifier: Modifier)
}

/** Everything the shared UI needs from the host app. */
interface Platform {
    val device: DeviceClass
    /** "apk" or "pc": what the admin panel shows for this device. */
    val cloudPlatform: String
    /** Which release asset updates this app: "apk", "pc" (.exe/.msi), "mac" or "mac-intel" (.dmg). */
    val updatePlatform: String get() = cloudPlatform
    val appVersion: String
    /** Writable folder for the catalog cache and saved playlists. */
    val dataDir: String
    fun logoIndexJson(): String?
    fun createPlayer(): VideoPlayer
    /** TMDB read token packaged at build time ("" = no About data). */
    fun tmdbToken(): String
    /** Opens a link outside the app (trailers). False when nothing can open it. */
    fun openUrl(url: String): Boolean
    /** Coil transformation applying [whitenDarkInk] to channel logos (null = off). */
    fun logoTransformation(): coil3.transform.Transformation? = null
    /** Whole-screen mode while the player is fullscreen (desktop: borderless fullscreen window; Android: immersive). */
    fun setScreenFullscreen(on: Boolean) {}
    /** In-app updater (Android): download [url] reporting 0..1, then open the system installer.
     *  Blocking; null = installer opened, else an error to show. Unsupported -> open the link instead. */
    val inAppUpdate: Boolean get() = false
    fun downloadAndInstall(url: String, progress: (Float) -> Unit): String? = "unsupported"
    /** Android: Update was pressed, sent to "install unknown apps", and allowing it restarted the app. True once. */
    fun takeUpdateResume(): Boolean = false
    /** Launch with the OS (desktop). null = not supported here; else (on, minimized). */
    fun autostart(): Pair<Boolean, Boolean>? = null
    fun setAutostart(on: Boolean, minimized: Boolean) {}
    /** Internet tunnel to this device's LAN server (desktop: Cloudflare quick tunnel). null = not here. */
    val tunnel: ShareTunnel? get() = null
    /** The screen can show 4K (3840 px or more): built-in sources then pick 4K links first. */
    val screen4k: Boolean get() = false
    /** Screen HDR + hardware decoders, for Auto's pick. Default (PC): decodes everything, SDR picture (the frame
     *  callback is 8-bit, so HDR is tone-mapped). */
    val caps: com.ziptv.sources.DeviceCaps get() = com.ziptv.sources.DeviceCaps(screen4k = screen4k)
    /** Model, OS, screen modes, HDR, hardware decoders, audio passthrough: the uploaded log's header, to diagnose. */
    val deviceInfo: String get() = ""
    /** What other devices call this one ("Living room TV"). */
    val deviceName: String get() = "ZIPTV Pro"
    /** TV: a button pressed on the phone remote, as if on the TV's own. */
    fun pressKey(k: RemoteKey) {}
    /** Can record channels to this device. */
    val canRecord: Boolean get() = true
    /** Private folder for downloads (phones); null = no downloads here. */
    val downloadsDir: String? get() = null
    /** The connection costs data (mobile). null = offline. */
    fun metered(): Boolean? = false
    /** A download is running ([progress] 0..1, 0 = not known yet): keeps the app awake for it. null = none any more. */
    fun downloading(title: String?, progress: Float) {}
    /** Picture-in-picture where the OS supports it; false = not available. */
    fun enterPip(): Boolean = false
    /** PC: model.pip opens a floating always-on-top window instead of the in-app mini player. */
    val ownPipWindow: Boolean get() = false

    /** Space to keep clear of a camera cut-out (Android full-screen); zero elsewhere. */
    @Composable
    fun cutoutPadding(): androidx.compose.foundation.layout.PaddingValues = androidx.compose.foundation.layout.PaddingValues()

    /** Android: system back / remote BACK. Desktop: Escape. */
    @Composable
    fun BackHandler(enabled: Boolean, onBack: () -> Unit)

    /** A web tab's page (Android WebView, Windows Edge WebView2, Mac WebKit). Fills [controls]; [blockAds] = Settings switch. */
    @Composable
    fun WebPage(tab: com.ziptv.core.WebTab, adblock: com.ziptv.core.AdBlock, blockAds: Boolean, controls: WebControls, modifier: Modifier) {
        androidx.compose.material3.Text("Web tabs aren't available on this device", modifier)
    }
}

/** "Watch away from home": exposes the LAN server (Smart TV page) on a public HTTPS URL. */
interface ShareTunnel {
    /** null = off, "" = starting, else the public base URL (https://….trycloudflare.com). */
    val url: kotlinx.coroutines.flow.StateFlow<String?>
    /** What it's doing or why it stopped ("Downloading…", an error); null = nothing to say. */
    val note: kotlinx.coroutines.flow.StateFlow<String?>
    fun start(port: Int)
    fun stop()
}
