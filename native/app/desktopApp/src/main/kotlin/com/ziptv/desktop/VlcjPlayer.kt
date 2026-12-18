package com.ziptv.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.ziptv.app.PlayerState
import com.ziptv.app.Track
import com.ziptv.app.VideoPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.media.MediaSlaveType
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * VLC 3 via vlcj, rendered into a Compose bitmap (not a heavyweight AWT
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
    @Volatile private var front: Bitmap? = null
    private val frame = mutableIntStateOf(0)

    private inner class Slot(@Volatile var isActive: Boolean) {
        val mp: EmbeddedMediaPlayer = factory.mediaPlayers().newEmbeddedMediaPlayer()
        @Volatile var slotFront: Bitmap? = null
        @Volatile var position = 0L
        @Volatile var duration = 0L
        @Volatile var slotState: PlayerState = PlayerState.Idle
        private var pixels = ByteArray(0)
        private var width = 0
        private var height = 0

        init {
            val formatCb = object : BufferFormatCallback {
                override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat {
                    width = sourceWidth; height = sourceHeight
                    pixels = ByteArray(width * height * 4)
                    slotFront = null
                    return RV32BufferFormat(sourceWidth, sourceHeight)
                }
                override fun newFormatSize(bufferWidth: Int, bufferHeight: Int, displayWidth: Int, displayHeight: Int) {}
                override fun allocatedBuffers(buffers: Array<out ByteBuffer>) {}
            }
            val renderCb = object : RenderCallback {
                override fun lock(mediaPlayer: MediaPlayer) {}
                override fun display(mediaPlayer: MediaPlayer, nativeBuffers: Array<out ByteBuffer>, bufferFormat: BufferFormat, displayWidth: Int, displayHeight: Int) {
                    val buf = nativeBuffers[0]
                    buf.rewind(); buf.get(pixels, 0, minOf(pixels.size, buf.remaining()))
                    // RV32 is BGRA in memory. Named outright: Skia's N32 is BGRA on Windows but needn't be elsewhere.
                    val bmp = Bitmap()
                    if (!bmp.installPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), pixels, width * 4)) return
                    bmp.setImmutable()
                    slotFront = bmp
                    if (isActive) {
                        front = bmp
                        frame.intValue++
                    }
                }
                override fun unlock(mediaPlayer: MediaPlayer) {}
            }
            mp.videoSurface().set(factory.videoSurfaces().newVideoSurface(formatCb, renderCb, true))
            mp.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun timeChanged(mediaPlayer: MediaPlayer, newTime: Long) {
                    position = newTime.coerceAtLeast(0)
                    val at = fixAudioAt
                    if (isActive && at >= 0 && newTime in at + 500..at + 5_000) { fixAudioAt = -1; runCatching { worker.execute { reapplyAudio() } } }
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
    override var upscale = false
    override val anime4kSupported = true
    override var anime4k by mutableStateOf(false) // state: the next frame drawn picks it up
    /** Compiled once; null = this Skia can't compile it (the button still toggles, the picture stays plain). */
    private val anime4kEffect by lazy { runCatching { org.jetbrains.skia.RuntimeEffect.makeForShader(com.ziptv.app.ANIME4K_SKSL) }.getOrNull() }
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

    private fun mediaOpts(startMs: Long): Array<String> = buildList {
        if (startMs > 0) add(":start-time=${"%.2f".format(Locale.US, startMs / 1000.0)}")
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
            val cur = active
            cur.mp.controls().stop()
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
            val opts = mediaOpts(targetMs)
            val sb = Slot(false)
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
                        subtitles.forEach { (u, sel) -> sb.mp.media().addSlave(MediaSlaveType.SUBTITLE, u, sel) }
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
        worker.execute { active.mp.media().addSlave(MediaSlaveType.SUBTITLE, url, select) }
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
            val bmp = front ?: return@Canvas
            val img = bmp.asComposeImageBitmap()
            val sx = size.width / img.width; val sy = size.height / img.height
            val (w, h) = when (pictureSize) {
                com.ziptv.app.PictureSize.Fit -> minOf(sx, sy).let { (img.width * it).toInt() to (img.height * it).toInt() }
                com.ziptv.app.PictureSize.Fill -> maxOf(sx, sy).let { (img.width * it).toInt() to (img.height * it).toInt() }
                com.ziptv.app.PictureSize.Stretch -> size.width.toInt() to size.height.toInt()
            }
            val x = ((size.width - w) / 2).toInt(); val y = ((size.height - h) / 2).toInt()
            val effect = if (anime4k) anime4kEffect else null
            if (effect != null) drawIntoCanvas { drawAnime4k(it.nativeCanvas, effect, bmp, x, y, w, h) }
            else drawImage(
                img, srcOffset = IntOffset.Zero, srcSize = IntSize(img.width, img.height),
                dstOffset = IntOffset(x, y),
                dstSize = IntSize(w, h),
                filterQuality = if (upscale) androidx.compose.ui.graphics.FilterQuality.High else androidx.compose.ui.graphics.FilterQuality.Low,
            )
        }
    }

    /**
     * The frame scaled into (x, y, w, h), then [com.ziptv.app.ANIME4K_SKSL] over it. Bilinear, not v9's Catmull-Rom: the
     * shader reads the picture ~15 times a pixel and a Catmull-Rom read is 16 texel fetches (~240 a pixel: Anime4K lagged
     * on a Retina screen); bilinear is one hardware fetch. ponytail: Catmull-Rom once into a saveLayer with the shader as
     * its ImageFilter brings the bicubic base back at about this cost, if the softer base shows.
     */
    private fun drawAnime4k(canvas: org.jetbrains.skia.Canvas, effect: org.jetbrains.skia.RuntimeEffect, bmp: Bitmap, x: Int, y: Int, w: Int, h: Int) {
        val (px, py) = com.ziptv.app.anime4kPx(bmp.width, bmp.height, w.toFloat(), h.toFloat(), com.ziptv.app.PictureSize.Stretch)
        val local = org.jetbrains.skia.Matrix33.makeTranslate(x.toFloat(), y.toFloat()).makeConcat(org.jetbrains.skia.Matrix33.makeScale(px, py))
        val image = org.jetbrains.skia.Image.makeFromBitmap(bmp)
        val src = image.makeShader(org.jetbrains.skia.FilterTileMode.CLAMP, org.jetbrains.skia.FilterTileMode.CLAMP,
            org.jetbrains.skia.FilterMipmap(org.jetbrains.skia.FilterMode.LINEAR, org.jetbrains.skia.MipmapMode.NONE), local)
        val builder = org.jetbrains.skia.RuntimeShaderBuilder(effect)
        builder.uniform("px", px, py)
        builder.uniform("sharp", com.ziptv.app.ANIME4K_SHARP)
        builder.child("image", src)
        val shader = builder.makeShader()
        val paint = org.jetbrains.skia.Paint().apply { this.shader = shader }
        canvas.drawRect(org.jetbrains.skia.Rect.makeXYWH(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat()), paint)
        paint.close(); shader.close(); builder.close(); src.close(); image.close()
    }
}
