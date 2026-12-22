package com.ziptv.desktop

import com.ziptv.app.ANIME4K_SHARP
import com.ziptv.app.ANIME4K_SKSL
import com.sun.jna.Pointer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.CubicResampler
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Matrix33
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

/** A bitmap's pixel memory, for VLC to write into. Valid while the bitmap lives. */
internal fun pixelMemory(bmp: Bitmap): Pointer {
    val pm = bmp.peekPixels() ?: error("bitmap has no pixels")
    return Pointer(pm.addr).also { pm.close() }
}

/**
 * Limited-range YUV to RGB; p is in video pixels. Colour planes are half size, and their samples sit on the left
 * pixel of each pair (MPEG siting), hence the quarter-pixel shift. 10-bit samples arrive as two 8-bit channels (low
 * byte, high byte): every GPU can filter those, which isn't so for 16-bit ones, and the sum filters just the same.
 */
private const val YUV_SKSL = """
uniform shader yp;
uniform shader up;
uniform shader vp;
uniform float2 size; // the video's; the planes are padded beyond it
uniform float2 bytes; // weight of the first and second channel
uniform float4 k; // V to red, U to green, V to green, U to blue

half4 main(float2 p) {
    p = clamp(p, float2(0.5), size - 0.5);
    float2 q = min(p * 0.5 + float2(0.25, 0.0), ceil(size * 0.5) - 0.5);
    float y = (dot(float2(yp.eval(p).rg), bytes) - 16.0 / 255.0) * (255.0 / 219.0);
    float u = dot(float2(up.eval(q).rg), bytes) - 128.0 / 255.0;
    float v = dot(float2(vp.eval(q).rg), bytes) - 128.0 / 255.0;
    float3 c = float3(y + k.x * v, y - k.y * u - k.z * v, y + k.w * u);
    return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
}
"""
private val yuvEffect by lazy { RuntimeEffect.makeForShader(YUV_SKSL) }
/**
 * Red + green, 8 bits each. Skiko 0.150's ColorType is one behind its own Skia from RGBA_F32 on: R8G8_UNORM really
 * asks for a 16-byte format, and this one is Skia's R8G8. YuvFrameTest fails when Skiko puts that right.
 */
private val TWO_BYTES = ColorType.A16_FLOAT
/** null = this Skia can't compile it (the button still toggles, the picture stays plain). */
private val anime4kEffect by lazy { runCatching { RuntimeEffect.makeForShader(ANIME4K_SKSL) }.getOrNull() }

/**
 * One video frame as VLC decodes it (full-size brightness, half-size colour; 8 or 10 bits), turned into RGB by the GPU while
 * drawing. Asking VLC for RGB made the CPU convert every 4K frame, and made each one 33 MB instead of 12.
 * VLC writes straight into the planes ([memory]); [written] must follow.
 * The planes are reused: immutable, so Image.makeFromBitmap shares the pixels instead of copying them;
 * notifyPixelsChanged gives each frame a new generation id, so the GPU uploads it again (YuvFrameTest).
 */
internal class YuvFrame(private val codedWidth: Int, private val codedHeight: Int, private val tenBit: Boolean) {
    /** The part to show ([crop]). */
    @Volatile var width = codedWidth
        private set
    @Volatile var height = codedHeight
        private set

    /** 1080p comes as 1088 rows, the last 8 empty (zeroes, which are green). Anything but such padding is ignored. */
    fun crop(w: Int, h: Int) {
        if (codedWidth - w in 0..63 && codedHeight - h in 0..63) { width = w; height = h }
    }

    private val planes = List(3) { i ->
        // As wide as the padded row: Skia doesn't allocate padding after the last row, and VLC may write it.
        val rowPixels = pitch(codedWidth, i, tenBit) / (if (tenBit) 2 else 1)
        val info = ImageInfo(rowPixels, planeHeight(codedHeight, i), if (tenBit) TWO_BYTES else ColorType.GRAY_8, ColorAlphaType.OPAQUE)
        Bitmap().apply { check(allocPixels(info)) { "no memory for a frame" }; setImmutable() }
    }
    val memory: List<Pointer> = planes.map(::pixelMemory)
    val pitches = IntArray(3) { pitch(codedWidth, it, tenBit) }
    val lines = IntArray(3) { planeHeight(codedHeight, it) }

    /** A new picture is in [memory]. */
    fun written() = planes.forEach { it.notifyPixelsChanged() }

    /** Draws into (x, y, w, h). [sharpScaling] = bicubic; [anime4k] runs [ANIME4K_SKSL] over the converted picture. */
    fun draw(canvas: Canvas, x: Int, y: Int, w: Int, h: Int, sharpScaling: Boolean, anime4k: Boolean) {
        if (w <= 0 || h <= 0) return
        val sx = w.toFloat() / width; val sy = h.toFloat() / height
        val a4k = if (anime4k) anime4kEffect else null
        // Anime4K reads the picture 5 times a pixel: bilinear there, bicubic is 16 fetches a read.
        val sampling = if (sharpScaling && a4k == null) CubicResampler(1 / 3f, 1 / 3f) else FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
        val images = planes.map { Image.makeFromBitmap(it) }
        val inputs = images.map { it.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, sampling, null) }
        val yuv = RuntimeShaderBuilder(yuvEffect)
        yuv.child("yp", inputs[0]); yuv.child("up", inputs[1]); yuv.child("vp", inputs[2])
        yuv.uniform("size", width.toFloat(), height.toFloat())
        // 10-bit levels are the 8-bit ones times 4 (16 is 64, 235 is 940): scale to 8-bit's 0..1.
        if (tenBit) yuv.uniform("bytes", 0.25f, 64f) else yuv.uniform("bytes", 1f, 0f)
        // VLC 3 doesn't tell us the colour standard: BT.709 for HD and up, BT.601 below, as players do for untagged video.
        if (width > 1024 || height > 576) yuv.uniform("k", 1.792741f, 0.213249f, 0.532909f, 2.112402f)
        else yuv.uniform("k", 1.596027f, 0.391762f, 0.812968f, 2.017232f)
        val picture = yuv.makeShader(Matrix33.makeTranslate(x.toFloat(), y.toFloat()).makeConcat(Matrix33.makeScale(sx, sy)))
        val sharpen = a4k?.let { RuntimeShaderBuilder(it) }?.apply {
            uniform("px", sx, sy)
            uniform("sharp", ANIME4K_SHARP)
            child("image", picture)
        }
        val shader = sharpen?.makeShader()
        val paint = Paint().apply { this.shader = shader ?: picture }
        canvas.drawRect(Rect.makeXYWH(x.toFloat(), y.toFloat(), w.toFloat(), h.toFloat()), paint)
        paint.close(); shader?.close(); sharpen?.close(); picture.close(); yuv.close()
        inputs.forEach { it.close() }; images.forEach { it.close() }
    }

    companion object {
        private fun planeWidth(w: Int, i: Int) = if (i == 0) w else (w + 1) / 2
        private fun planeHeight(h: Int, i: Int) = if (i == 0) h else (h + 1) / 2
        /** Rows padded to 32 bytes: VLC's fast copies want that. */
        private fun pitch(w: Int, i: Int, tenBit: Boolean) = (planeWidth(w, i) * (if (tenBit) 2 else 1) + 31) / 32 * 32

        /** Decoded formats with 10 bits: software (4:2:0, 4:2:2), VideoToolbox, Direct3D. */
        fun isTenBit(vlcChroma: String) = vlcChroma in setOf("I0AL", "I2AL", "CVPP", "P010")
        /** The VLC format [memory] is laid out for. */
        fun chroma(tenBit: Boolean) = if (tenBit) "I0AL" else "I420"
    }
}
