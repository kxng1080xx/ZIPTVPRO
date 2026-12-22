package com.ziptv.app.android

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.ziptv.app.DebugLog
import com.ziptv.app.PictureSize
import com.ziptv.app.PlayerState
import com.ziptv.app.VideoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Two engines behind one player. 4K / HDR / Dolby Vision ([hardContent]) opens in ExoPlayer, everything else in VLC.
 * A stream the engine can't play (not a network failure) gets one try in the other engine, where it was, before the
 * app moves on to another link.
 */
class HybridPlayer(context: Context) : VideoPlayer {
    private val vlc = VlcPlayer(context)
    private val exo = Media3Player(context)
    private var active by mutableStateOf<VideoPlayer>(vlc) // state: the Surface follows it
    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var url: String? = null
    private var triedOther = false
    private val subtitles = ArrayList<Pair<String, Boolean>>()

    override var hardContent = false
    override val engine: String get() = name(active)
    private fun name(e: VideoPlayer) = if (e === exo) "ExoPlayer" else "VLC"

    init {
        for (e in listOf(vlc, exo)) scope.launch { e.state.collect { s -> if (e === active) onState(e, s) } }
    }

    private fun onState(e: VideoPlayer, s: PlayerState) {
        val u = url
        if (s is PlayerState.Failed && u != null && !triedOther && !(e === exo && exo.networkError)) {
            triedOther = true
            val other = if (e === exo) vlc else exo
            DebugLog.add("  ${name(e)} couldn't play it (${s.message}): trying ${name(other)}")
            val at = e.positionMs()
            e.stop()
            active = other
            other.play(u, at)
            subtitles.forEach { (su, sel) -> other.addSubtitle(su, sel) }
            return
        }
        _state.value = s
    }

    override fun play(url: String, startMs: Long) {
        this.url = url; triedOther = false; subtitles.clear()
        val want = if (hardContent) exo else vlc
        if (want !== active) { active.stop(); active = want }
        DebugLog.add("  engine: ${name(want)}")
        want.play(url, startMs)
    }

    override fun switchSeamless(
        url: String,
        subtitles: List<Pair<String, Boolean>>,
        maxDurationDiffMs: Long,
        urgent: Boolean,
        onResult: (Boolean) -> Unit,
    ) {
        val want = if (hardContent) exo else vlc
        if (want === active) {
            this.url = url; triedOther = false
            this.subtitles.clear(); this.subtitles += subtitles
            active.switchSeamless(url, subtitles, maxDurationDiffMs, urgent, onResult)
            return
        }
        // Across engines there is no standby decoder to cut over to: a plain cut where it is.
        play(url, active.positionMs())
        subtitles.forEach { (u, sel) -> addSubtitle(u, sel) }
        onResult(true)
    }

    override fun addSubtitle(url: String, select: Boolean) { subtitles += url to select; active.addSubtitle(url, select) }
    override fun togglePause() = active.togglePause()
    override fun stop() { url = null; active.stop() }
    override fun release() { scope.cancel(); vlc.release(); exo.release() }
    override fun positionMs() = active.positionMs()
    override fun durationMs() = active.durationMs()
    override fun videoSize() = active.videoSize()
    override fun diagnostics() = active.diagnostics()
    override fun seekTo(ms: Long) = active.seekTo(ms)
    override fun audioTracks() = active.audioTracks()
    override fun subtitleTracks() = active.subtitleTracks()
    override fun selectAudio(id: Int) = active.selectAudio(id)
    override fun selectSubtitle(id: Int) = active.selectSubtitle(id)
    override fun audioTrack() = active.audioTrack()
    override fun subtitleTrack() = active.subtitleTrack()

    // Settings go to both engines, so a switch keeps them.
    override var deinterlace: Boolean
        get() = vlc.deinterlace
        set(v) { vlc.deinterlace = v; exo.deinterlace = v }
    override var upscale: Boolean
        get() = vlc.upscale
        set(v) { vlc.upscale = v; exo.upscale = v }
    override val anime4kSupported get() = vlc.anime4kSupported
    override var anime4k: Boolean
        get() = vlc.anime4k
        set(v) { vlc.anime4k = v }
    override var pictureSize: PictureSize
        get() = vlc.pictureSize
        set(v) { vlc.pictureSize = v; exo.pictureSize = v }
    override var audioLanguage: String
        get() = vlc.audioLanguage
        set(v) { vlc.audioLanguage = v; exo.audioLanguage = v }
    override var volume: Int
        get() = vlc.volume
        set(v) { vlc.volume = v; exo.volume = v }
    override var muted: Boolean
        get() = vlc.muted
        set(v) { vlc.muted = v; exo.muted = v }

    @Composable
    override fun Surface(modifier: Modifier) = active.Surface(modifier)
}
