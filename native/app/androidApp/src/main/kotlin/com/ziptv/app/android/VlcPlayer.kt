package com.ziptv.app.android

import android.content.Context
import android.net.Uri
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
        arrayListOf("--network-caching=3000", "--adaptive-logic=highest", "--http-reconnect"),
    )
    private val mp = MediaPlayer(vlc)
    private val worker = Executors.newSingleThreadExecutor()
    private val switchExec = Executors.newSingleThreadExecutor()
    private val switchGen = AtomicInteger(0)
    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state
    @Volatile private var currentUrl: String? = null

    init {
        mp.setEventListener { e ->
            when (e.type) {
                MediaPlayer.Event.Buffering -> if (e.buffering < 100f) _state.value = PlayerState.Buffering(e.buffering.toInt())
                    else if (mp.isPlaying) _state.value = PlayerState.Playing
                MediaPlayer.Event.Playing -> _state.value = PlayerState.Playing
                MediaPlayer.Event.Paused -> _state.value = PlayerState.Paused
                MediaPlayer.Event.EncounteredError -> _state.value = PlayerState.Failed("The provider refused or dropped the stream.")
                MediaPlayer.Event.EndReached -> _state.value = PlayerState.Ended
                MediaPlayer.Event.Stopped -> if (_state.value !is PlayerState.Failed && _state.value != PlayerState.Ended) _state.value = PlayerState.Idle
            }
        }
    }

    override var deinterlace = false
    override var upscale = false
    override var audioLanguage = "en"
    private var lastVolume = 100
    override var volume: Int
        get() = mp.volume.coerceIn(0, 100)
        set(v) { mp.volume = v.coerceIn(0, 100); if (v > 0) lastVolume = v }
    override var muted: Boolean
        get() = mp.volume == 0
        set(m) { mp.volume = if (m) 0 else lastVolume }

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
        _state.value = PlayerState.Buffering(0)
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
        switchExec.execute {
            // Pre-warm the target stream before touching Android's single hardware SurfaceView / MediaCodec:
            // if the candidate CDN is unreachable or returns HTML, active playback never blinks.
            if (url.startsWith("http") && !warmStream(url)) {
                if (switchGen.get() == gen) onResult(false)
                return@execute
            }
            if (switchGen.get() != gen) return@execute
            val resumeMs = positionMs().coerceAtLeast(0L)
            currentUrl = url
            worker.execute {
                if (switchGen.get() != gen) return@execute
                val media = buildMedia(url, resumeMs)
                mp.media = media
                media.release()
                mp.play()
            }
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                if (switchGen.get() != gen) return@execute
                val s = _state.value
                if (s is PlayerState.Failed) {
                    onResult(false)
                    return@execute
                }
                if (s == PlayerState.Playing) {
                    val newDur = durationMs()
                    if (prevDur > 60_000L && newDur > 60_000L && abs(newDur - prevDur) > maxDurationDiffMs) {
                        // Different cut: roll back to the previous stream at the current timestamp.
                        if (prevUrl != null && switchGen.get() == gen) {
                            val backMs = positionMs().coerceAtLeast(resumeMs)
                            currentUrl = prevUrl
                            worker.execute {
                                val m = buildMedia(prevUrl, backMs)
                                mp.media = m
                                m.release()
                                mp.play()
                            }
                        }
                        onResult(false)
                        return@execute
                    }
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
            if (switchGen.get() == gen) onResult(_state.value == PlayerState.Playing)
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
        worker.execute { mp.time = ms.coerceAtLeast(0) }
    }
    override fun audioTracks(): List<Track> = mp.audioTracks?.filter { it.id >= 0 }?.map { Track(it.id, it.name) } ?: emptyList()
    override fun subtitleTracks(): List<Track> = mp.spuTracks?.map { Track(it.id, it.name) } ?: emptyList()
    override fun selectAudio(id: Int) = worker.execute { mp.audioTrack = id }
    override fun selectSubtitle(id: Int) = worker.execute { mp.spuTrack = id }
    override var pictureSize = com.ziptv.app.PictureSize.Fit
        set(v) {
            field = v
            worker.execute {
                mp.videoScale = when (v) {
                    com.ziptv.app.PictureSize.Fit -> MediaPlayer.ScaleType.SURFACE_BEST_FIT
                    com.ziptv.app.PictureSize.Fill -> MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                    com.ziptv.app.PictureSize.Stretch -> MediaPlayer.ScaleType.SURFACE_FILL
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
        mp.attachViews(v, null, false, false)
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
    }
}
