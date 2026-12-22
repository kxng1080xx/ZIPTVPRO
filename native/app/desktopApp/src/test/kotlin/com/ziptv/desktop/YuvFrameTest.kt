package com.ziptv.desktop

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** VlcjPlayer's frames: right colours, and a reused frame shows its new picture. */
class YuvFrameTest {
    private fun YuvFrame.fillWith(y: Int, u: Int, v: Int, bytes: Int = 1) {
        for ((i, value) in listOf(y, u, v).withIndex()) for (at in 0L until pitches[i].toLong() * lines[i] step bytes.toLong())
            if (bytes == 2) memory[i].setShort(at, value.toShort()) else memory[i].setByte(at, value.toByte())
        written()
    }

    private fun assertDraws(f: YuvFrame, r: Int, g: Int, b: Int, anime4k: Boolean = false, cubic: Boolean = false) {
        val s = Surface.makeRasterN32Premul(64, 36)
        f.draw(s.canvas, 0, 0, 64, 36, cubic, anime4k)
        val c = Bitmap.makeFromImage(s.makeImageSnapshot()).getColor(30, 20)
        val got = listOf(Color.getR(c), Color.getG(c), Color.getB(c))
        assertTrue(got.zip(listOf(r, g, b)).all { (x, y) -> abs(x - y) <= 3 }, "wanted ${listOf(r, g, b)}, got $got")
    }

    @Test fun coloursAndReuse() {
        val hd = YuvFrame(1281, 721, tenBit = false) // odd size: colour planes round up
        hd.fillWith(63, 102, 240); assertDraws(hd, 255, 0, 0) // BT.709 red
        hd.fillWith(32, 240, 118); assertDraws(hd, 0, 0, 255) // blue, into the same frame
        hd.fillWith(235, 128, 128); assertDraws(hd, 255, 255, 255, anime4k = true)
        hd.fillWith(16, 128, 128); assertDraws(hd, 0, 0, 0, cubic = true)
        val sd = YuvFrame(720, 480, tenBit = false)
        sd.fillWith(81, 90, 240); assertDraws(sd, 255, 0, 0) // BT.601 red
        val ten = YuvFrame(1281, 721, tenBit = true)
        ten.fillWith(250, 409, 960, bytes = 2); assertDraws(ten, 255, 0, 0)
        ten.fillWith(502, 512, 512, bytes = 2); assertDraws(ten, 128, 128, 128, cubic = true)
        ten.fillWith(502, 512, 512, bytes = 2); assertDraws(ten, 128, 128, 128, anime4k = true)
    }

    @Test fun paddingIsCropped() {
        val f = YuvFrame(1920, 1088, tenBit = false)
        f.crop(1280, 720); assertEquals(1088, f.height) // another video's size: not padding
        f.crop(1920, 1080); assertEquals(1920 to 1080, f.width to f.height)
        f.fillWith(235, 128, 128)
        for (row in 1080L until 1088L) f.memory[0].setMemory(row * f.pitches[0], f.pitches[0].toLong(), 0)
        for (i in 1..2) for (row in 540L until 544L) f.memory[i].setMemory(row * f.pitches[i], f.pitches[i].toLong(), 0)
        val s = Surface.makeRasterN32Premul(1920, 1080)
        f.draw(s.canvas, 0, 0, 1920, 1080, false, false)
        assertEquals(-1, Bitmap.makeFromImage(s.makeImageSnapshot()).getColor(900, 1079))
    }

    /** The GPU caches uploads by generation id, which the raster test above can't see. */
    @Test fun rewrittenImmutableBitmapIsANewFrame() {
        val bmp = Bitmap().apply { allocPixels(ImageInfo(2, 2, ColorType.GRAY_8, ColorAlphaType.OPAQUE)); setImmutable() }
        val image = Image.makeFromBitmap(bmp)
        val gen = bmp.generationId
        pixelMemory(bmp).setByte(0, 200.toByte())
        bmp.notifyPixelsChanged()
        assertNotEquals(gen, bmp.generationId, "same generation id: the GPU would keep showing the old frame")
        val back = Bitmap().apply { allocPixels(bmp.imageInfo) }
        image.readPixels(back)
        assertTrue(Color.getR(back.getColor(0, 0)) == 200, "the image copied the pixels instead of sharing them")
    }
}
