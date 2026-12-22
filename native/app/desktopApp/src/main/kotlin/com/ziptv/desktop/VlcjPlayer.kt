package com.ziptv.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.ziptv.app.PlayerState
import com.ziptv.app.Track
import com.ziptv.app.VideoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uk.co.caprica.vlcj.binding.internal.libvlc_display_callback_t
import uk.co.caprica.vlcj.binding.internal.libvlc_lock_callback_t
import uk.co.caprica.vlcj.binding.internal.libvlc_unlock_callback_t
import uk.co.caprica.vlcj.binding.internal.libvlc_video_cleanup_cb
import uk.co.caprica.vlcj.binding.internal.libvlc_video_format_cb
import uk.co.caprica.vlcj.binding.lib.LibVlc
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.MediaSlaveType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurface
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * VLC 3 via vlcj, drawn by Compose ([YuvFrame], not a heavyweight AWT
 * canvas) so the player controls can draw on top of the video.
 * Supports dual-decoder standby pre-buffering ("park-ahead & rendezvous") so adaptive quality switches
 * across separate hosts/files cross-cut on an exact decoded frame with zero black flash.
 */
class VlcjPlayer : VideoPlayer {
    private val factory = run {
        // Bundled VLC: Windows vlc/libvlc.dll (+ vlc/plugins); Mac vlc/lib/libvlc.dylib (+ vlc/plugins, vlcj looks in lib/../plugins).
        if (System.getenv("ZIPTV_SYSTEM_VLC") == null) System.getProperty("compose.application.resources.dir")?.let { java.io.File(it, "vlc") }
            ?.let { listOf(it, java.io.File(it, "lib")).firstOrNull { d -> java.io.File(d, "libvlc.dll").exists() || java.io.File(d, "libvlc.dylib").exists() } }
            ?.let { System.setProperty("jna.library.path", it.absolutePath) }
        val discovery = uk.co.caprica.vlcj.factory.discovery.NativeDiscovery()
        val found = discovery.discover()
        runCatching {
            java.io.File(System.getProperty("user.home"), ".ziptv10").apply { mkdirs() }
                .resolve("vlc.log").writeText("found=$found path=${discovery.discoveredPath()}")
        }
        val marker = java.io.File(System.getProperty("user.home"), ".ziptv10/vlc-cache-" + (System.getProperty("jpackage.app-version") ?: "dev"))
        val args = listOfNotNull(
            "--network-caching=3000",
            "--adaptive-logic=highest",
            "--http-reconnect",
            "--no-video-title-show",
            "--reset-plugins-cache".takeIf { !marker.exists() },
        )
        MediaPlayerFactory(discovery, *args.toTypedArray()).also { runCatching { marker.writeText("") } }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val switchExec = Executors.newSingleThreadExecutor()
    private val switchGen = AtomicInteger(0)
    private val _state = MutableStateFlow<PlayerState>(PlayerState.Idle)
    override val state: StateFlow<PlayerState> = _state

    // Compose can retain a frame after VLC delivers the next one.
    @Volatile private var front: YuvFrame? = null
    /** The frame the UI is drawing (and the GPU may still be uploading): VLC mustn't write into it. */
    @Volatile private var drawing: YuvFrame? = null
    private val frame = mutableIntStateOf(0)

    private inner class Slot(@Volatile var isActive: Boolean) {
        val mp: EmbeddedMediaPlayer = factory.mediaPlayers().newEmbeddedMediaPlayer()
        @Volatile var slotFront: YuvFrame? = null
        @Volatile var position = 0L
        @Volatile var duration = 0L
        @Volatile var slotState: PlayerState = PlayerState.Idle
        /**
         * Frames allocated once per video size, used in turn. Never written: the one on screen ([front]), the one being
         * drawn ([drawing]), this slot's newest. So 4: one is always free.
         */
        private var ring = emptyList<YuvFrame>()
        /** Playing without the Mac's GPU decoder ([drawableSubtitles]). */
        @Volatile var soft = false
        /** Frames come from the Mac's GPU decoder: VLC can't draw subtitles on those. */
        @Volatile var gpuFrames = false
        @Volatile var url = ""
        /** Subtitle files added to [url]. Worker thread only, like the next two. */
        val subtitleFiles = ArrayList<String>()
        /** After a reload: files to add again, then the track to turn back on, once it plays (VLC drops earlier ones). */
        var filesToAdd = emptyList<Pair<String, Boolean>>()
        var trackToSelect = -1
        private var lastCheck = 0L

        fun opened(url: String, soft: Boolean) {
            this.url = url; this.soft = soft; gpuFrames = false
            subtitleFiles.clear(); filesToAdd = emptyList(); trackToSelect = -1
        }
        private var turn = 0
        private var writing: YuvFrame? = null

        init {
            // libVLC's own callbacks, not vlcj's: those hide the source's format (needed to take 10-bit frames as they
            // are; VLC converts them on the CPU, twice) and copy every frame once more. VLC calls all of these in turn on
            // its video thread. The surface holds them, so the GC can't take them from under VLC.
            mp.videoSurface().set(object : VideoSurface(null) {
                val setup = libvlc_video_format_cb { _, chroma, width, height, pitches, lines ->
                    runCatching {
                        val source = String(chroma.pointer.getByteArray(0, 4), Charsets.ISO_8859_1)
                        val tenBit = YuvFrame.isTenBit(source)
                        gpuFrames = source.startsWith("CVP")
                        // Old frames aren't closed: the screen may still hold one; the GC frees them.
                        ring = List(4) { YuvFrame(width.value, height.value, tenBit) }
                        slotFront = null
                        // VLC only gives the padded size here. Not asked on this thread: VLC may be holding its lock.
                        val frames = ring
                        runCatching { worker.execute { if (!closed) mp.video().videoDimension()?.let { d -> frames.forEach { it.crop(d.width, d.height) } } } }
                        chroma.pointer.write(0, YuvFrame.chroma(tenBit).toByteArray(), 0, 4)
                        pitches.pointer.write(0, ring[0].pitches, 0, 3)
                        lines.pointer.write(0, ring[0].lines, 0, 3)
                        1
                    }.getOrDefault(0) // 0 = no video
                }
                val cleanup = libvlc_video_cleanup_cb { }
                val lock = libvlc_lock_callback_t { _, planes ->
                    var next: YuvFrame
                    do next = ring[turn++ % ring.size] while (next === slotFront || next === front || next === drawing)
                    writing = next
                    next.memory.forEachIndexed { i, m -> planes.pointer.setPointer(i.toLong() * com.sun.jna.Native.POINTER_SIZE, m) }
                    null
                }
                val unlock = libvlc_unlock_callback_t { _, _, _ -> }
                val display = libvlc_display_callback_t { _, _ ->
                    writing?.let {
                        it.written()
                        slotFront = it
                        if (isActive) {
                            front = it
                            frame.intValue++
                        }
                    }
                }
                override fun attach(mediaPlayer: MediaPlayer) {
                    LibVlc.libvlc_video_set_format_callbacks(mediaPlayer.mediaPlayerInstance(), setup, cleanup)
                    LibVlc.libvlc_video_set_callbacks(mediaPlayer.mediaPlayerInstance(), lock, unlock, display, null)
                }
            })
            mp.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun timeChanged(mediaPlayer: MediaPlayer, newTime: Long) {
                    position = newTime.coerceAtLeast(0)
                    val at = fixAudioAt
                    if (isActive && at >= 0 && newTime in at + 500..at + 5_000) { fixAudioAt = -1; runCatching { worker.execute { reapplyAudio() } } }
                    val now = System.currentTimeMillis()
                    if (isActive && (gpuFrames || soft) && now - lastCheck >= 700) { lastCheck = now; runCatching { worker.execute { drawableSubtitles(this@Slot) } } }
                }
                override fun lengthChanged(mediaPlayer: MediaPlayer, newLength: Long) { if (newLength > 0) duration = newLength }
                override fun buffering(mediaPlayer: MediaPlayer, newCache: Float) {
                    val s = if (newCache < 100f) PlayerState.Buffering(newCache.toInt()) else PlayerState.Playing
                    slotState = s
                    if (isActive) _state.value = s
                }
                override fun playing(mediaPlayer: MediaPlayer) {
                    slotState = PlayerState.Playing
                    if (isActive) {
                        _state.value = PlayerState.Playing
                        mp.audio().isMute = muted
                        mp.audio().setVolume(volume)
                    } else {
                        mp.audio().isMute = true
                        mp.audio().setVolume(0)
                    }
                }
                override fun paused(mediaPlayer: MediaPlayer) {
                    slotState = PlayerState.Paused
                    if (isActive) _state.value = PlayerState.Paused
                }
                override fun error(mediaPlayer: MediaPlayer) {
                    val f = PlayerState.Failed("The provider refused or dropped the stream.")
                    slotState = f
                    if (isActive) _state.value = f
                }
                override fun finished(mediaPlayer: MediaPlayer) {
                    slotState = PlayerState.Ended
                    if (isActive) _state.value = PlayerState.Ended
                }
                override fun stopped(mediaPlayer: MediaPlayer) {
                    if (slotState !is PlayerState.Failed && slotState != PlayerState.Ended) {
                        slotState = PlayerState.Idle
                        if (isActive) _state.value = PlayerState.Idle
                    }
                }
            })
        }

        /** Worker thread only. A seek's cancelStandby() and the switch thread can both close the standby: a second
         *  stop() on the released player crashed VLC (input_resource_Terminate). */
        var closed = false
            private set
        fun close() {
            if (closed) return
            closed = true
            isActive = false
            runCatching { mp.controls().stop() }
            runCatching { mp.release() }
        }
    }

    @Volatile private var active = Slot(true)
    @Volatile private var standby: Slot? = null

    private fun cancelStandby() {
        switchGen.incrementAndGet()
        val sb = standby ?: return
        standby = null
        worker.execute { sb.close() }
    }

    override var deinterlace = false
    override var hardContent = false
    override var upscale = false
    override val anime4kSupported = true
    override var anime4k by mutableStateOf(false) // state: the next frame drawn picks it up
    override var audioLanguage = "en"
    override var volume: Int = 100
        set(v) { field = v.coerceIn(0, 100); active.mp.audio().setVolume(field) }
    private val mutedState = mutableStateOf(false) // state, so the volume icon follows it
    override var muted: Boolean
        get() = mutedState.value
        set(m) { mutedState.value = m; active.mp.audio().isMute = m }

    /** VLC can restart its audio output after a seek and come back silent (mute + unmute fixed it). So once playback
     *  has run half a second past the seek point, send mute and volume again. -1 = nothing pending. */
    @Volatile private var fixAudioAt = -1L
    private fun reapplyAudio() {
        val a = active.mp.audio()
        a.isMute = !muted; a.isMute = muted
        a.setVolume(volume)
    }

    /**
     * VLC can't draw subtitles on frames from the Mac's GPU decoder ("blending YUVA to CVPN failed"): they were on, but
     * nothing showed. So once one is on, however it got there (menu, download, the file's own default), reload in place
     * with CPU decoding, for this video only: it takes about 3 threads for 10-bit 4K. Worker thread, every second or so.
     */
    private fun drawableSubtitles(slot: Slot) {
        if (slot !== active || slot.closed) return
        val mp = slot.mp
        if (slot.soft) { // reloaded: put its subtitles back
            slot.filesToAdd.forEach { (file, on) -> mp.media().addSlave(MediaSlaveType.SUBTITLE, file, on) }
            slot.filesToAdd = emptyList()
            val id = slot.trackToSelect
            if (id >= 0 && mp.subpictures().trackDescriptions().any { it.id() == id }) { mp.subpictures().setTrack(id); slot.trackToSelect = -1 }
            return
        }
        val subtitle = mp.subpictures().track()
        if (!slot.gpuFrames || subtitle < 0 || standby != null) return // a quality switch is on its way: after that
        com.ziptv.app.DebugLog.add("  subtitles on: reloading with CPU decoding")
        val files = slot.subtitleFiles.toList()
        val at = if (slot.duration > 0) slot.position else 0L // live has no position to go back to
        // On from the start, or the line being spoken is lost: the file's own tracks by id; added files come last in the list.
        val added = mp.subpictures().trackDescriptions().map { it.id() }.filter { it >= 0 }.takeLast(files.size)
        val opts = mediaOpts(at, soft = true) + ":audio-track-id=${mp.audio().track()}" + ":sub-track-id=$subtitle"
        val url = slot.url
        open(slot, url, at, opts, soft = true)
        slot.subtitleFiles += files
        slot.filesToAdd = files.mapIndexed { i, file -> file to (added.getOrNull(i) == subtitle) }
        slot.trackToSelect = subtitle
    }

    private fun mediaOpts(startMs: Long, soft: Boolean = false): Array<String> = buildList {
        if (soft) add(":no-videotoolbox")
        if (startMs > 0) add(":start-time=${"%.2f".format(Locale.US, startMs / 1000.0)}")
        // 4K remuxes run 40-80 Mbps: 3 s of cache (the factory default) runs dry at the first network dip.
        if (hardContent) add(":network-caching=10000")
        // Windows: d3d11va frames never reached the frame callback (black movies), so GPU decoding is off there.
        // Mac is unaffected: VLC's separate videotoolbox decoder still decodes HEVC on the GPU (checked in VLC's log).
        if (System.getenv("ZIPTV_HW_DECODE") == null) add(":avcodec-hw=none")
        if (deinterlace) { add(":deinterlace=1"); add(":deinterlace-mode=yadif2x") }
        if (upscale) { add(":video-filter=sharpen"); add(":sharpen-sigma=0.45") }
        add(":audio-language=$audioLanguage")
    }.toTypedArray()

    override fun play(url: String, startMs: Long) {
        cancelStandby()
        if (startMs <= 0L) { front = null; frame.intValue++ }
        _state.value = PlayerState.Buffering(0)
        val opts = mediaOpts(startMs)
        worker.execute {
            open(active, url, startMs, opts, soft = false)
        }
    }

    /** Worker thread only. */
    private fun open(cur: Slot, url: String, startMs: Long, opts: Array<String>, soft: Boolean) {
        cur.mp.controls().stop()
        cur.opened(url, soft)
        cur.position = startMs
        cur.duration = 0L
        cur.slotFront = null
        cur.slotState = PlayerState.Buffering(0)
        _state.value = PlayerState.Buffering(0)
        if (!cur.mp.media().play(url, *opts)) {
            val f = PlayerState.Failed("The source could not be opened.")
            cur.slotState = f
            _state.value = f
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
        switchExec.execute {
            standby?.let { old -> standby = null; worker.execute { old.close() } }
            if (switchGen.get() != gen) return@execute
            val leadMs = if (urgent) 0L else 4_200L
            val targetMs = (active.position.coerceAtLeast(0L) + leadMs)
            val soft = active.soft || (active.gpuFrames && subtitles.any { it.second }) // see drawableSubtitles
            val opts = mediaOpts(targetMs, soft)
            val sb = Slot(false)
            sb.opened(url, soft)
            standby = sb
            worker.execute {
                if (switchGen.get() != gen) { sb.close(); return@execute }
                sb.position = targetMs
                sb.mp.audio().isMute = true
                sb.mp.audio().setVolume(0)
                if (!sb.mp.media().play(url, *opts)) {
                    sb.slotState = PlayerState.Failed("The source could not be opened.")
                }
            }

            // Wait for the standby decoder to produce its first video frame offscreen.
            val openDeadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < openDeadline) {
                if (switchGen.get() != gen) { worker.execute { sb.close() }; return@execute }
                if (sb.slotState is PlayerState.Failed || sb.slotState == PlayerState.Ended) break
                if (sb.slotFront != null) break
                Thread.sleep(35)
            }
            if (switchGen.get() != gen) { worker.execute { sb.close() }; return@execute }
            if (sb.slotFront == null || sb.slotState is PlayerState.Failed) {
                if (standby === sb) standby = null
                worker.execute { sb.close() }
                onResult(false)
                return@execute
            }

            // Reject mismatched cuts (e.g. Extended / Director's Cut vs Theatrical).
            val aDur = active.duration
            val bDur = sb.duration
            if (aDur > 60_000L && bDur > 60_000L && abs(bDur - aDur) > maxDurationDiffMs) {
                if (standby === sb) standby = null
                worker.execute { sb.close() }
                onResult(false)
                return@execute
            }

            if (subtitles.isNotEmpty()) {
                worker.execute {
                    if (switchGen.get() == gen) {
                        subtitles.forEach { (u, sel) -> sb.subtitleFiles += u; sb.mp.media().addSlave(MediaSlaveType.SUBTITLE, u, sel) }
                    }
                }
            }

            // Park-ahead rendezvous: pause standby on its decoded keyframe and wait for active to reach that exact tick.
            if (!urgent) {
                val parkedAt = sb.position
                if (parkedAt > active.position + 100L) {
                    worker.execute { if (!sb.isActive && !sb.closed) sb.mp.controls().setPause(true) }
                    val syncDeadline = System.currentTimeMillis() + 8_500L
                    while (System.currentTimeMillis() < syncDeadline) {
                        if (switchGen.get() != gen) { worker.execute { sb.close() }; return@execute }
                        val aState = active.slotState
                        if (aState != PlayerState.Playing) break // active stalled or paused: swap immediately
                        if (active.position >= parkedAt - 50L) break
                        Thread.sleep(20)
                    }
                }
            }

            if (switchGen.get() != gen) { worker.execute { sb.close() }; return@execute }
            worker.execute {
                if (switchGen.get() != gen) { sb.close(); return@execute }
                val prev = active
                prev.isActive = false
                sb.isActive = true
                active = sb
                if (standby === sb) standby = null
                sb.mp.controls().setPause(prev.slotState == PlayerState.Paused)
                sb.mp.audio().isMute = muted
                sb.mp.audio().setVolume(if (muted) 0 else volume)
                sb.slotFront?.let { front = it; frame.intValue++ }
                _state.value = if (prev.slotState == PlayerState.Paused) PlayerState.Paused else PlayerState.Playing
                prev.close()
                onResult(true)
            }
        }
    }

    override fun positionMs(): Long = active.position
    override fun durationMs(): Long = active.duration
    override fun videoSize(): Pair<Int, Int>? = runCatching { active.mp.video().videoDimension()?.let { it.width to it.height } }.getOrNull()?.takeIf { it.first > 0 }
    override fun seekTo(ms: Long) {
        cancelStandby()
        val clamped = ms.coerceAtLeast(0)
        active.position = clamped
        fixAudioAt = clamped
        worker.execute { active.mp.controls().setTime(clamped) }
    }
    override fun audioTracks(): List<Track> = active.mp.audio().trackDescriptions().filter { it.id() >= 0 }.map { Track(it.id(), it.description()) }
    override fun audioTrack(): Int = runCatching { active.mp.audio().track() }.getOrDefault(-1)
    override fun subtitleTrack(): Int = runCatching { active.mp.subpictures().track() }.getOrDefault(-1)
    override fun addSubtitle(url: String, select: Boolean) =
        worker.execute { active.subtitleFiles += url; active.mp.media().addSlave(MediaSlaveType.SUBTITLE, url, select) }
    override fun subtitleTracks(): List<Track> = active.mp.subpictures().trackDescriptions().map { Track(it.id(), it.description()) }
    override fun selectAudio(id: Int) = worker.execute { active.mp.audio().setTrack(id) }
    override fun selectSubtitle(id: Int) = worker.execute { active.mp.subpictures().setTrack(id) }

    override fun togglePause() = worker.execute { active.mp.controls().pause() }
    override fun stop() {
        cancelStandby()
        worker.execute {
            active.mp.controls().stop()
            active.position = 0L
            active.duration = 0L
            active.slotFront = null
            front = null
            frame.intValue++
        }
    }

    override fun release() {
        if (worker.isShutdown) return // the window's close button pressed twice
        cancelStandby()
        switchExec.shutdownNow()
        worker.execute {
            standby?.close(); standby = null
            active.close()
            runCatching { factory.release() }
        }
        worker.shutdown()
        worker.awaitTermination(3, TimeUnit.SECONDS)
    }

    override var pictureSize by mutableStateOf(com.ziptv.app.PictureSize.Fit)

    @Composable
    override fun Surface(modifier: Modifier) {
        Canvas(modifier.clipToBounds()) {
            frame.intValue
            val picture = front ?: return@Canvas
            drawing = picture
            val sx = size.width / picture.width; val sy = size.height / picture.height
            val (w, h) = when (pictureSize) {
                com.ziptv.app.PictureSize.Fit -> minOf(sx, sy).let { (picture.width * it).toInt() to (picture.height * it).toInt() }
                com.ziptv.app.PictureSize.Fill -> maxOf(sx, sy).let { (picture.width * it).toInt() to (picture.height * it).toInt() }
                com.ziptv.app.PictureSize.Stretch -> size.width.toInt() to size.height.toInt()
            }
            val x = ((size.width - w) / 2).toInt(); val y = ((size.height - h) / 2).toInt()
            drawIntoCanvas { picture.draw(it.nativeCanvas, x, y, w, h, sharpScaling = upscale, anime4k = anime4k) }
        }
    }
}
