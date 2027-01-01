@file:OptIn(ExperimentalWasmJsInterop::class)

package com.ziptv.tv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ziptv.app.PictureSize
import com.ziptv.app.PlayerState
import com.ziptv.app.Track
import com.ziptv.app.VideoPlayer
import com.ziptv.app.preferredAudioTrack
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// The picture comes from player.js: Samsung's AVPlay on the TV (a hardware plane under the page), an HTML
// <video> in a PC browser. Either way it sits under the Compose canvas, and Surface clears a hole over it.

private fun jsListen(f: (String, String) -> Unit): Unit = js("ZiptvPlayer.listen(f)")
private fun jsOpen(url: String, startMs: Double): Unit = js("ZiptvPlayer.open(url, startMs)")
private fun jsToggle(): Unit = js("ZiptvPlayer.toggle()")
private fun jsStop(): Unit = js("ZiptvPlayer.stop()")
private fun jsSeek(ms: Double): Unit = js("ZiptvPlayer.seek(ms)")
private fun jsPosition(): Double = js("ZiptvPlayer.position()")
private fun jsDuration(): Double = js("ZiptvPlayer.duration()")
private fun jsRect(x: Double, y: Double, w: Double, h: Double): Unit = js("ZiptvPlayer.rect(x, y, w, h)")
private fun jsFit(mode: String): Unit = js("ZiptvPlayer.fit(mode)")
private fun jsTracks(type: String): String = js("ZiptvPlayer.tracks(type)")
private fun jsSelect(type: String, id: Int): Unit = js("ZiptvPlayer.select(type, id)")
private fun jsCurrent(type: String): Int = js("ZiptvPlayer.current(type)")
private fun jsVolume(v: Int): Unit = js("ZiptvPlayer.volume(v)")
private fun jsMute(on: Boolean): Unit = js("ZiptvPlayer.mute(on)")
private fun jsVideoSize(): String = js("ZiptvPlayer.videoSize()")
private fun jsDpr(): Double = js("window.devicePixelRatio || 1")

private const val FILE_SUBS = 10_000

class TvPlayer : VideoPlayer {
    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state
    private val subtitle = MutableStateFlow("")
    private var audioPicked = false
    /** Subtitle files added from outside the stream: track ids from [FILE_SUBS] up. */
    private val files = mutableListOf<Pair<String, List<Cue>>>()
    private val fileOn = mutableStateOf(-1)
    private val scope = MainScope()
    private var loading: Job? = null

    override var deinterlace = false
    override var upscale = false
    override var audioLanguage = "en"
    override val filters = false
    override val engine get() = "AVPlay"
    override var pictureSize = PictureSize.Fit
        set(v) { field = v; jsFit(v.name.lowercase()) }
    override var volume = 100
        set(v) { field = v.coerceIn(0, 100); jsVolume(field) }
    override var muted = false
        set(v) { field = v; jsMute(v) }

    init {
        jsListen { what, arg ->
            when (what) {
                "buffering" -> _state.value = PlayerState.Buffering(arg.toIntOrNull() ?: 0)
                "playing" -> { _state.value = PlayerState.Playing; pickAudio() }
                "paused" -> _state.value = PlayerState.Paused
                "ended" -> _state.value = PlayerState.Ended
                "error" -> _state.value = PlayerState.Failed(arg.ifBlank { "This stream won't play" })
                "idle" -> _state.value = PlayerState.Idle
                "sub" -> subtitle.value = arg
            }
        }
    }

    /** Dual-audio files: the track in the preferred language once the tracks are known (see preferredAudioTrack). */
    private fun pickAudio() {
        if (audioPicked) return
        audioPicked = true
        preferredAudioTrack(audioTracks(), audioTrack(), audioLanguage)?.let(::selectAudio)
    }

    override fun play(url: String, startMs: Long) {
        audioPicked = false
        subtitle.value = ""
        loading?.cancel(); files.clear(); fileOn.value = -1
        _state.value = PlayerState.Buffering(0)
        jsOpen(url, startMs.toDouble())
        jsFit(pictureSize.name.lowercase())
    }

    override fun togglePause() = jsToggle()
    override fun stop() { jsStop(); subtitle.value = ""; _state.value = PlayerState.Idle }
    override fun release() = stop()
    override fun positionMs() = jsPosition().toLong()
    override fun durationMs() = jsDuration().toLong()
    override fun seekTo(ms: Long) = jsSeek(ms.toDouble())
    override fun videoSize(): Pair<Int, Int>? = jsVideoSize().split(',').takeIf { it.size == 2 }
        ?.let { (w, h) -> (w.toIntOrNull() ?: 0) to (h.toIntOrNull() ?: 0) }?.takeIf { it.first > 0 && it.second > 0 }

    private fun tracks(type: String): List<Track> = jsTracks(type).lines().mapNotNull { l ->
        val id = l.substringBefore('\t').toIntOrNull() ?: return@mapNotNull null
        Track(id, l.substringAfter('\t'))
    }

    override fun audioTracks() = tracks("AUDIO")
    override fun subtitleTracks() = (tracks("TEXT") + files.mapIndexed { i, f -> Track(FILE_SUBS + i, f.first) }).let { if (it.isEmpty()) it else listOf(Track(-1, "Off")) + it }
    override fun selectAudio(id: Int) = jsSelect("AUDIO", id)
    override fun selectSubtitle(id: Int) {
        subtitle.value = ""
        fileOn.value = id - FILE_SUBS
        jsSelect("TEXT", if (id >= FILE_SUBS) -1 else id)
    }

    override fun addSubtitle(url: String, select: Boolean) {
        val before = loading
        loading = scope.launch {
            before?.join() // in the order they were added
            val text = runCatching {
                if (url.startsWith("file:")) java.io.File("/" + url.removePrefix("file:").trimStart('/')).readText()
                else ziptv.compat.fetch(url, maxBytes = 4_000_000).body.decodeToString()
            }.getOrNull() ?: return@launch
            val cues = parseCues(text).ifEmpty { return@launch }
            files += "Subtitle file ${files.size + 1}" to cues
            if (select) selectSubtitle(FILE_SUBS + files.lastIndex)
        }
    }
    override fun audioTrack() = jsCurrent("AUDIO")
    override fun subtitleTrack() = if (fileOn.value >= 0) FILE_SUBS + fileOn.value else jsCurrent("TEXT")

    @Composable
    override fun Surface(modifier: Modifier) {
        DisposableEffect(Unit) { onDispose { jsRect(0.0, 0.0, 0.0, 0.0) } }
        val embedded by subtitle.collectAsState()
        val fromFile by produceState("", fileOn.value) {
            val cues = files.getOrNull(fileOn.value)?.second ?: return@produceState
            while (true) { value = cueAt(cues, positionMs()); delay(150) }
        }
        val text = if (fileOn.value >= 0) fromFile else embedded
        Box(
            modifier
                .onGloballyPositioned { c ->
                    val r = c.boundsInWindow(); val k = jsDpr()
                    jsRect(r.left / k, r.top / k, r.width / k, r.height / k)
                }
                // A see-through hole in the canvas: the video plane shows beneath it.
                .drawBehind { drawRect(Color.Black, blendMode = BlendMode.Clear) },
        ) {
            if (text.isNotBlank()) Text(
                text, Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp, start = 64.dp, end = 64.dp),
                style = TextStyle(color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                    shadow = Shadow(Color.Black, blurRadius = 6f)),
            )
        }
    }
}
