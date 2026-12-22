package com.ziptv.app.android

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.ziptv.app.PictureSize
import com.ziptv.app.PlaybackDiagnostics
import com.ziptv.app.PlayerState
import com.ziptv.app.Track
import com.ziptv.app.VideoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Media3 ExoPlayer: the TV's own MediaCodec pipeline, for 4K / HDR / Dolby Vision (HDR reaches the screen as HDR,
 * Dolby Vision profile 7/8 falls back to its HDR10 base layer) and audio passthrough of AC3/E-AC3/TrueHD/DTS where
 * the TV or receiver takes it, FFmpeg decoding them where it doesn't. [HybridPlayer] picks it per stream.
 * ExoPlayer only lives on the main thread: commands are posted there, getters read values cached from it.
 */
@OptIn(UnstableApi::class)
class Media3Player(context: Context) : VideoPlayer {
    private val main = Handler(Looper.getMainLooper())
    private val trackSelector = DefaultTrackSelector(context)
    private val exo: ExoPlayer = ExoPlayer.Builder(
        context,
        DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON) // FFmpeg after the platform's
            .setEnableDecoderFallback(true),
    ).setTrackSelector(trackSelector).build()

    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state
    /** The last failure was the network or the server, not the file: another engine won't do better. */
    @Volatile var networkError = false
        private set

    @Volatile private var pos = 0L
    @Volatile private var dur = 0L
    @Volatile private var size: Pair<Int, Int>? = null
    @Volatile private var audio: List<Track> = emptyList()
    @Volatile private var subs: List<Track> = emptyList()
    @Volatile private var audioOn = -1
    @Volatile private var subOn = -1
    private var bufferedMs = 0L
    private var bufferingSince = 0L

    private var url: String? = null
    private val subtitleFiles = ArrayList<MediaItem.SubtitleConfiguration>()

    private fun onMain(block: () -> Unit) { if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block) }

    private fun publish(s: PlayerState) {
        val now = SystemClock.elapsedRealtime()
        if (s is PlayerState.Buffering) { if (bufferingSince == 0L) bufferingSince = now }
        else if (bufferingSince != 0L) { bufferedMs += now - bufferingSince; bufferingSince = 0L }
        _state.value = s
    }

    private fun refresh() {
        pos = exo.currentPosition.coerceAtLeast(0)
        dur = exo.duration.takeIf { it != C.TIME_UNSET }?.coerceAtLeast(0) ?: 0L
        val err = exo.playerError
        publish(when {
            err != null -> PlayerState.Failed(err.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' '))
            exo.playbackState == Player.STATE_BUFFERING -> PlayerState.Buffering(exo.bufferedPercentage)
            exo.playbackState == Player.STATE_READY -> if (exo.playWhenReady) PlayerState.Playing else PlayerState.Paused
            exo.playbackState == Player.STATE_ENDED -> PlayerState.Ended
            else -> _state.value.takeIf { it is PlayerState.Buffering } ?: PlayerState.Idle // IDLE right after play() = opening
        })
    }

    private val ticker = object : Runnable {
        override fun run() {
            pos = exo.currentPosition.coerceAtLeast(0)
            if (exo.playbackState == Player.STATE_BUFFERING) _state.value = PlayerState.Buffering(exo.bufferedPercentage)
            main.postDelayed(this, 250)
        }
    }

    init {
        exo.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) = refresh()
            override fun onPlayerError(error: PlaybackException) {
                networkError = error.errorCode in 2000..2999 // ERROR_CODE_IO_*: unreachable, refused, HTTP errors
                refresh()
            }
            override fun onVideoSizeChanged(v: androidx.media3.common.VideoSize) {
                size = (v.width to v.height).takeIf { v.width > 0 }
            }
            override fun onTracksChanged(t: Tracks) = readTracks(t)
        })
        main.post(ticker)
    }

    /** Track ids: group index * 1000 + track index, so a pick finds its group again. */
    private fun readTracks(t: Tracks) {
        val a = ArrayList<Track>(); val s = ArrayList<Track>()
        var aOn = -1; var sOn = -1
        t.groups.forEachIndexed { g, group ->
            for (i in 0 until group.length) {
                val id = g * 1000 + i
                val f = group.getTrackFormat(i)
                val lang = f.language?.takeIf { it != C.LANGUAGE_UNDETERMINED }?.let { Locale.forLanguageTag(it).displayLanguage }
                val name = listOfNotNull(f.label ?: lang, f.codecs ?: f.sampleMimeType?.substringAfter('/'),
                    f.channelCount.takeIf { it > 0 }?.let { "${it}ch" }).joinToString(" · ").ifBlank { "Track ${i + 1}" }
                when (group.type) {
                    C.TRACK_TYPE_AUDIO -> { a += Track(id, name); if (group.isTrackSelected(i)) aOn = id }
                    C.TRACK_TYPE_TEXT -> { s += Track(id, name); if (group.isTrackSelected(i)) sOn = id }
                }
            }
        }
        audio = a; subs = if (s.isEmpty()) s else listOf(Track(-1, "Off")) + s
        audioOn = aOn; subOn = sOn
    }

    private fun mediaItem(u: String): MediaItem {
        // Behind the app's proxy the path says nothing: the real URL is in ?u=. HLS needs saying so.
        val real = runCatching { Uri.parse(u).getQueryParameter("u") }.getOrNull() ?: u
        val mime = if (real.substringBefore('?').lowercase(Locale.US).let { it.endsWith(".m3u8") || it.contains("/hls") })
            MimeTypes.APPLICATION_M3U8 else null
        return MediaItem.Builder().setUri(u).setMimeType(mime).setSubtitleConfigurations(subtitleFiles.toList()).build()
    }

    override fun play(url: String, startMs: Long) {
        publish(PlayerState.Buffering(0))
        onMain {
            this.url = url; networkError = false
            subtitleFiles.clear(); size = null; bufferedMs = 0L; bufferingSince = 0L
            trackSelector.parameters = trackSelector.buildUponParameters().clearOverrides()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setPreferredAudioLanguage(audioLanguage).build()
            exo.setMediaItem(mediaItem(url), startMs.coerceAtLeast(0))
            exo.playWhenReady = true
            exo.prepare()
        }
    }

    override fun addSubtitle(url: String, select: Boolean) = onMain {
        val cur = this.url ?: return@onMain
        val p = url.substringBefore('?').lowercase(Locale.US)
        subtitleFiles += MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
            .setMimeType(when { p.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP; p.endsWith(".ass") || p.endsWith(".ssa") -> MimeTypes.TEXT_SSA; else -> MimeTypes.TEXT_VTT })
            .setSelectionFlags(if (select) C.SELECTION_FLAG_DEFAULT else 0).build()
        // ponytail: a subtitle file joins by re-preparing the item where it is (a short rebuffer), as ExoPlayer wants it.
        exo.setMediaItem(mediaItem(cur), false)
        exo.prepare()
    }

    override fun togglePause() = onMain { exo.playWhenReady = !exo.playWhenReady }
    override fun stop() = onMain { url = null; exo.stop(); exo.clearMediaItems(); publish(PlayerState.Idle) }
    override fun release() = onMain { main.removeCallbacks(ticker); exo.release() }
    override fun positionMs(): Long = pos
    override fun durationMs(): Long = dur
    override fun videoSize(): Pair<Int, Int>? = size
    override fun diagnostics() = PlaybackDiagnostics(bufferedMs + (bufferingSince.takeIf { it > 0 }?.let { SystemClock.elapsedRealtime() - it } ?: 0L), null)
    override fun seekTo(ms: Long) { pos = ms.coerceAtLeast(0); onMain { exo.seekTo(ms.coerceAtLeast(0)) } }
    override fun audioTracks(): List<Track> = audio
    override fun subtitleTracks(): List<Track> = subs
    override fun audioTrack(): Int = audioOn
    override fun subtitleTrack(): Int = subOn
    override fun selectAudio(id: Int) = select(C.TRACK_TYPE_AUDIO, id)
    override fun selectSubtitle(id: Int) = select(C.TRACK_TYPE_TEXT, id)

    private fun select(type: Int, id: Int) = onMain {
        val b = trackSelector.buildUponParameters()
        if (id < 0) b.setTrackTypeDisabled(type, true)
        else exo.currentTracks.groups.getOrNull(id / 1000)?.let { g ->
            b.setTrackTypeDisabled(type, false).setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, id % 1000))
        }
        trackSelector.parameters = b.build()
    }

    override var deinterlace = false // ponytail: ExoPlayer has no deinterlacer; interlaced TV stays on VLC
    override var upscale = false
    override var audioLanguage = "en"
    private val views = ArrayList<PlayerView>()
    override var pictureSize = PictureSize.Fit
        set(v) { field = v; onMain { views.forEach { it.resizeMode = resize(v) } } }
    private fun resize(p: PictureSize) = when (p) {
        PictureSize.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        PictureSize.Fill -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        PictureSize.Stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    }
    private var lastVolume = 100
    override var volume: Int
        get() = lastVolume
        set(v) { lastVolume = v.coerceIn(0, 100); onMain { if (!muted) exo.volume = lastVolume / 100f } }
    private val mutedState = androidx.compose.runtime.mutableStateOf(false)
    override var muted: Boolean
        get() = mutedState.value
        set(m) { mutedState.value = m; onMain { exo.volume = if (m) 0f else lastVolume / 100f } }

    @Composable
    override fun Surface(modifier: Modifier) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    useController = false
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                    setKeepContentOnPlayerReset(true)
                    resizeMode = resize(pictureSize)
                    isFocusable = false
                    views += this
                    player = exo
                }
            },
            onRelease = { v -> views.remove(v); v.player = null; views.lastOrNull()?.player = exo },
            modifier = modifier,
        )
    }
}
