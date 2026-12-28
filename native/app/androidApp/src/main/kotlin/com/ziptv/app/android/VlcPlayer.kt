package com.ziptv.app.android

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import com.ziptv.app.PlaybackDiagnostics
import com.ziptv.app.SwitchProgress
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.ziptv.app.PlayerState
import com.ziptv.app.Track
import com.ziptv.app.VideoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * libVLC: plays the HEVC/E-AC3/MKV streams Android's own decoders choke on, and preserves hardware
 * HDR passthrough via SurfaceView.
 * HARD RULE (v9 ANR fix 6.6.1): blocking libVLC calls (stop, setMedia, play)
 * never run on the main thread — they go through a single worker thread, which
 * also keeps them in order.
 */
class VlcPlayer(context: Context) : VideoPlayer {
    private val vlc = LibVLC(
        context.applicationContext,
        arrayListOf("--network-caching=3000", "--stats", "--http-reconnect"),
    )
    private val mp = MediaPlayer(vlc)
    private val worker = Executors.newSingleThreadExecutor()
    private val switchExec = Executors.newSingleThreadExecutor()
    private val switchGen = AtomicInteger(0)
    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state
    @Volatile private var currentUrl: String? = null
    /** Set by [play] until the new media reports Opening. libVLC hands events over later, on the main thread: the
     *  previous stream's error/end could land after the next one started and fail it too. Then every source
     *  failed in a row once the provider's copy did. */
    @Volatile private var awaitingOpen = false

    private var bufferingStarted: Long? = null
    private var bufferedMs = 0L

    @Synchronized
    private fun recordState(state: PlayerState, newSource: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (newSource) {
            bufferedMs = 0L
            bufferingStarted = null
        }
        if (state is PlayerState.Buffering) {
            if (bufferingStarted == null) bufferingStarted = now
        } else {
            bufferingStarted?.let { bufferedMs += now - it }
            bufferingStarted = null
        }
        _state.value = state
    }

    @Synchronized
    override fun diagnostics(): PlaybackDiagnostics {
        val media = mp.media
        val lost = try { media?.stats?.lostPictures } finally { media?.release() }
        return PlaybackDiagnostics(bufferedMs + (bufferingStarted?.let { SystemClock.elapsedRealtime() - it } ?: 0L), lost)
    }

    init {
        mp.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Buffering -> if (e.buffering < 100f) recordState(PlayerState.Buffering(e.buffering.toInt()))
                    else if (mp.isPlaying) recordState(PlayerState.Playing)
                MediaPlayer.Event.Opening -> { awaitingOpen = false }
                MediaPlayer.Event.Playing -> { awaitingOpen = false; recordState(PlayerState.Playing) }
                MediaPlayer.Event.Paused -> recordState(PlayerState.Paused)
                MediaPlayer.Event.TimeChanged -> fixAudioAt.let { at ->
                    if (at >= 0 && e.timeChanged in at + 500..at + 5_000) { fixAudioAt = -1; worker.execute { reapplyAudio() } }
                }
                // Ignored while the next media hasn't opened yet: they belong to the stream being replaced.
                MediaPlayer.Event.EncounteredError -> if (!awaitingOpen) recordState(PlayerState.Failed("The provider refused or dropped the stream."))
                MediaPlayer.Event.EndReached -> if (!awaitingOpen) recordState(PlayerState.Ended)
                MediaPlayer.Event.Stopped -> if (!awaitingOpen && _state.value !is PlayerState.Failed && _state.value != PlayerState.Ended) recordState(PlayerState.Idle)
            }
        }
    }

    override var deinterlace = false
    override var upscale = false

    /** Android 13+: a runtime shader (AGSL) on the video view. It can't touch a SurfaceView's picture, so while
     *  Anime4K is on the video goes through a TextureView (no HDR passthrough then). Older Android (Fire TV today):
     *  no Anime4K. ponytail: a GLES pass over libVLC's SurfaceTexture would bring it to API 24+, if Fire TV needs it. */
    override val anime4kSupported = android.os.Build.VERSION.SDK_INT >= 33
    private val anime4kState = androidx.compose.runtime.mutableStateOf(false)
    override var anime4k: Boolean
        get() = anime4kState.value
        set(v) {
            val on = v && anime4kSupported
            if (on == anime4kState.value) return
            anime4kState.value = on
            // Main thread: re-attaching swaps the video view (SurfaceView <-> TextureView).
            main.post {
                layouts.lastOrNull()?.let(::attach)
                if (!on && android.os.Build.VERSION.SDK_INT >= 31) layouts.forEach { it.setRenderEffect(null) }
                anime4kKey = null
            }
        }
    private var anime4kShader: android.graphics.RuntimeShader? = null
    /** What the effect on the view was made for (view size, video size, picture size); null = none yet. */
    private var anime4kKey: List<Any>? = null

    /** Puts (or refreshes) the Anime4K effect on [v] for its size and the video's. Main thread. */
    @androidx.annotation.RequiresApi(33)
    private fun applyAnime4k(v: VLCVideoLayout) {
        val (vw, vh) = videoSize() ?: return
        if (v.width == 0 || v.height == 0) return
        val key = listOf(v.width, v.height, vw, vh, pictureSize)
        if (key == anime4kKey) return
        val shader = anime4kShader ?: android.graphics.RuntimeShader(com.ziptv.app.ANIME4K_SKSL).also { anime4kShader = it }
        val (px, py) = com.ziptv.app.anime4kPx(vw, vh, v.width.toFloat(), v.height.toFloat(), pictureSize)
        shader.setFloatUniform("px", px, py)
        shader.setFloatUniform("sharp", com.ziptv.app.ANIME4K_SHARP)
        v.setRenderEffect(android.graphics.RenderEffect.createRuntimeShaderEffect(shader, "image"))
        anime4kKey = key
    }
    override var audioLanguage = "en"
    private var lastVolume = 100
    override var volume: Int
        get() = lastVolume // not VLC's own: that reads 0 until its audio starts
        set(v) { lastVolume = v.coerceIn(0, 100); if (!muted) mp.volume = lastVolume }
    private val mutedState = androidx.compose.runtime.mutableStateOf(false) // state, so the volume icon follows it
    override var muted: Boolean
        get() = mutedState.value
        set(m) { mutedState.value = m; mp.volume = if (m) 0 else lastVolume }

    /** VLC can restart its audio output after a seek and come back silent (mute + unmute fixed it). So once playback
     *  has run half a second past the seek point, set the volume again. -1 = nothing pending. */
    @Volatile private var fixAudioAt = -1L
    private fun reapplyAudio() {
        val v = if (muted) 0 else lastVolume
        mp.volume = if (v == 0) 1 else 0
        mp.volume = v
    }

    private fun buildMedia(url: String, startMs: Long): Media = Media(vlc, Uri.parse(url)).apply {
        setHWDecoderEnabled(true, false)
        if (startMs > 0) addOption(":start-time=${"%.2f".format(Locale.US, startMs / 1000.0)}")
        if (deinterlace) { addOption(":deinterlace=1"); addOption(":deinterlace-mode=yadif2x") }
        if (upscale) { addOption(":video-filter=sharpen"); addOption(":sharpen-sigma=0.45") }
        addOption(":audio-language=$audioLanguage")
    }

    override fun play(url: String, startMs: Long) {
        switchGen.incrementAndGet()
        currentUrl = url
        if (muted || lastVolume < 100) fixAudioAt = startMs.coerceAtLeast(0) // the level chosen before, on the new audio output
        awaitingOpen = true // a stream that never opens is still caught by the app's load timeout
        recordState(PlayerState.Buffering(0), newSource = true)
        worker.execute {
            val media = buildMedia(url, startMs)
            mp.media = media
            media.release()
            mp.play()
        }
    }

    override fun switchSeamless(
        url: String,
        subtitles: List<Pair<String, Boolean>>,
        maxDurationDiffMs: Long,
        urgent: Boolean,
        onResult: (Boolean) -> Unit,
    ) {
        val gen = switchGen.incrementAndGet()
        val prevUrl = currentUrl
        val prevDur = durationMs()
        val deadline = SystemClock.elapsedRealtime() + 12_000L
        switchExec.execute {
            // Pre-warm the target stream before touching Android's single hardware SurfaceView / MediaCodec:
            // if the candidate CDN is unreachable or returns HTML, active playback never blinks.
            if (url.startsWith("http") && !warmStream(url)) {
                if (switchGen.get() == gen) onResult(false)
                return@execute
            }
            if (switchGen.get() != gen) return@execute
            if (SystemClock.elapsedRealtime() >= deadline) {
                onResult(false)
                return@execute
            }
            val resumeMs = positionMs().coerceAtLeast(0L)
            val opened = worker.submit<Boolean> {
                if (switchGen.get() != gen) return@submit false
                mp.stop()
                recordState(PlayerState.Buffering(0), newSource = true)
                val media = buildMedia(url, resumeMs)
                mp.media = media
                media.release()
                currentUrl = url
                mp.play()
                true
            }
            val progress = SwitchProgress(resumeMs)
            while (SystemClock.elapsedRealtime() < deadline) {
                if (switchGen.get() != gen) return@execute
                if (!opened.isDone) {
                    Thread.sleep(40)
                    continue
                }
                if (!runCatching { opened.get() }.getOrDefault(false)) break
                if (progress.advanced(mp.isPlaying, mp.time)) {
                    val newDur = durationMs()
                    if (prevDur > 60_000L && newDur > 60_000L && abs(newDur - prevDur) > maxDurationDiffMs) break
                    if (subtitles.isNotEmpty()) {
                        worker.execute {
                            if (switchGen.get() == gen) {
                                subtitles.forEach { (u, sel) ->
                                    mp.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, Uri.parse(u), sel)
                                }
                            }
                        }
                    }
                    onResult(true)
                    return@execute
                }
                Thread.sleep(40)
            }
            if (switchGen.get() != gen) return@execute
            if (prevUrl != null) worker.execute {
                if (switchGen.get() == gen) {
                    val previous = buildMedia(prevUrl, resumeMs)
                    recordState(PlayerState.Buffering(0), newSource = true)
                    mp.media = previous
                    previous.release()
                    currentUrl = prevUrl
                    mp.play()
                }
            }
            onResult(false)
        }
    }

    private fun warmStream(url: String): Boolean = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            if (!url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
                setRequestProperty("Range", "bytes=0-131071")
            }
        }
        try {
            val code = conn.responseCode
            if (code !in 200..206) return false
            val ct = conn.contentType.orEmpty().lowercase(Locale.US)
            if (ct.startsWith("text/html")) return false
            conn.inputStream.use { inp ->
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (total < 64 * 1024) {
                    val n = inp.read(buf)
                    if (n <= 0) break
                    total += n
                }
                total > 0
            }
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    override fun positionMs(): Long = mp.time.coerceAtLeast(0)
    override fun durationMs(): Long = mp.length.coerceAtLeast(0)
    override fun videoSize(): Pair<Int, Int>? = runCatching { mp.currentVideoTrack?.let { it.width to it.height } }.getOrNull()?.takeIf { it.first > 0 }
    override fun seekTo(ms: Long) {
        switchGen.incrementAndGet()
        fixAudioAt = ms.coerceAtLeast(0)
        worker.execute { mp.time = ms.coerceAtLeast(0) }
    }
    override fun audioTracks(): List<Track> = mp.audioTracks?.filter { it.id >= 0 }?.map { Track(it.id, it.name) } ?: emptyList()
    override fun subtitleTracks(): List<Track> = mp.spuTracks?.map { Track(it.id, it.name) } ?: emptyList()
    override fun selectAudio(id: Int) = worker.execute { mp.audioTrack = id }
    override fun selectSubtitle(id: Int) = worker.execute { mp.spuTrack = id }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    override var pictureSize = com.ziptv.app.PictureSize.Fit
        set(v) {
            field = v
            // Main thread, not [worker]: videoScale re-lays out the video SurfaceView, and touching a view off the
            // UI thread crashed the app (Fire TV, picture size button). It doesn't block, so it's fine here.
            main.post {
                runCatching {
                    mp.videoScale = when (v) {
                        com.ziptv.app.PictureSize.Fit -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
                        com.ziptv.app.PictureSize.Fill -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                        com.ziptv.app.PictureSize.Stretch -> MediaPlayer.ScaleType.SURFACE_FILL
                    }
                }
            }
        }
    override fun audioTrack(): Int = runCatching { mp.audioTrack }.getOrDefault(-1)
    override fun subtitleTrack(): Int = runCatching { mp.spuTrack }.getOrDefault(-1)
    override fun addSubtitle(url: String, select: Boolean) =
        worker.execute { mp.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, Uri.parse(url), select) }

    override fun togglePause() = worker.execute { if (mp.isPlaying) mp.pause() else mp.play() }
    override fun stop() {
        switchGen.incrementAndGet()
        currentUrl = null
        worker.execute { mp.stop() }
    }

    override fun release() {
        switchGen.incrementAndGet()
        switchExec.shutdownNow()
        worker.execute {
            mp.stop(); mp.release(); vlc.release()
        }
    }

    private val layouts = ArrayList<VLCVideoLayout>()

    private fun attach(v: VLCVideoLayout) {
        val live = mp.hasMedia() && _state.value.let { it == PlayerState.Playing || it == PlayerState.Paused || it is PlayerState.Buffering }
        if (mp.vlcVout.areViewsAttached()) {
            if (live) mp.setVideoTrackEnabled(false)
            mp.detachViews()
        }
        // true: the subtitle surface over the video (without it subtitles load but never show). Last: TextureView (Anime4K).
        mp.attachViews(v, null, true, anime4kState.value)
        if (live) v.postDelayed({ if (layouts.lastOrNull() === v) mp.setVideoTrackEnabled(true) }, 150)
    }

    @Composable
    override fun Surface(modifier: Modifier) {
        AndroidView(
            factory = { ctx -> VLCVideoLayout(ctx).also { layouts += it; attach(it) } },
            onRelease = { v ->
                val wasCurrent = layouts.lastOrNull() === v
                layouts.remove(v)
                if (wasCurrent) layouts.lastOrNull()?.let(::attach) ?: mp.detachViews()
            },
            modifier = modifier,
        )
        // Anime4K: (re)fit the effect once the video's size is known and whenever the view or picture size changes.
        if (anime4kState.value && android.os.Build.VERSION.SDK_INT >= 33) androidx.compose.runtime.LaunchedEffect(Unit) {
            while (true) { layouts.lastOrNull()?.let(::applyAnime4k); kotlinx.coroutines.delay(500) }
        }
    }
}
