package com.ziptv.app

import com.ziptv.sources.SourceLink
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.URL
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DownloadsTest {
    private val key = ByteArray(16) { it.toByte() }
    private fun aes(s: String, iv: ByteArray) = Cipher.getInstance("AES/CBC/PKCS5Padding").run {
        init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv)); doFinal(s.toByteArray())
    }

    @Test fun hlsBecomesLocalFiles() = runBlocking {
        val web = mapOf(
            "/v/1080.m3u8" to """#EXTM3U
#EXT-X-TARGETDURATION:4
#EXT-X-MEDIA-SEQUENCE:7
#EXT-X-KEY:METHOD=AES-128,URI="/key"
#EXTINF:4,
s0.ts?t=1
#EXT-X-KEY:METHOD=AES-128,URI="/key",IV=0x00000000000000000000000000000001
#EXTINF:4,
s1.ts
#EXT-X-KEY:METHOD=NONE
#EXTINF:4,
s2.ts
#EXT-X-ENDLIST""".toByteArray(),
            "/a/en.m3u8" to "#EXTM3U\n#EXTINF:4,\nx.ts\n#EXT-X-ENDLIST".toByteArray(),
            "/key" to key,
            "/v/s0.ts?t=1" to aes("zero", ByteArray(16).also { it[15] = 7 }), // no IV given: the segment's number
            "/v/s1.ts" to aes("one", ByteArray(16).also { it[15] = 1 }),
            "/v/s2.ts" to "two".toByteArray(), "/a/x.ts" to "sound".toByteArray(),
        )
        val master = """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",URI="/a/en.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=9000,RESOLUTION=3840x2160,AUDIO="a"
/v/2160.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=5000,RESOLUTION=1920x1080,AUDIO="a",SUBTITLES="s"
/v/1080.m3u8"""
        val dir = createTempDirectory().toFile()
        val name = Hls(dir, URL("http://h/m.m3u8"), { u -> web[u.removePrefix("http://h")] ?: throw IOException("404 $u") }).save(master)
        val index = dir.resolve(name).readText()
        assertTrue("URI=\"a0.m3u8\"" in index && index.trim().endsWith("v.m3u8")); assertFalse("2160" in index || "SUBTITLES" in index)
        val v = dir.resolve("v.m3u8").readText()
        assertFalse("KEY" in v || "http" in v)
        assertEquals(listOf("zero", "one", "two"), v.lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { dir.resolve(it).readText() })
        assertEquals("sound", dir.resolve("a00.ts").readText())
    }

    @Test fun refusesWhatCantBeKept() {
        fun save(text: String) = runBlocking { Hls(createTempDirectory().toFile(), URL("http://h/m.m3u8"), { ByteArray(1) }).save(text) }
        assertFailsWith<IOException> { save("#EXTM3U\n#EXTINF:4,\na.ts") } // live
        assertFailsWith<IOException> { save("#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"k\"\n#EXTINF:4,\na.ts\n#EXT-X-ENDLIST") }
    }

    @Test fun picksUpTo1080() {
        fun l(h: Int, state: Int = 0) = SourceLink("u$h$state", emptyMap(), h, "x", probeState = state)
        assertEquals(listOf(1080, 720, 1440, 2160), Downloads.choose(listOf(l(2160), l(1080), l(1440), l(1080, -1), l(720))).map { it.height })
        // Settings > Download quality 720p: 720 first, then the smallest of the bigger ones
        assertEquals(listOf(720, 1080, 1440, 2160), Downloads.choose(listOf(l(2160), l(1080), l(1440), l(720)), 720).map { it.height })
    }

    @Test fun hlsVariantFollowsTheQualitySetting() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=5000000,RESOLUTION=1920x1080\nhi.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=2500000,RESOLUTION=1280x720\nmid.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=854x480\nlo.m3u8\n"
        fun picked(max: Int): String {
            val asked = mutableListOf<String>()
            val media = "#EXTM3U\n#EXT-X-TARGETDURATION:4\n#EXTINF:4,\ns.ts\n#EXT-X-ENDLIST\n"
            runBlocking { Hls(createTempDirectory().toFile(), URL("http://h/m.m3u8"), { u -> asked += u; if (u.endsWith(".m3u8")) media.toByteArray() else ByteArray(4) }, max = max).save(master) }
            return asked.first { it.endsWith(".m3u8") }.substringAfterLast('/')
        }
        assertEquals("hi.m3u8", picked(1080))
        assertEquals("mid.m3u8", picked(720))
        assertEquals("lo.m3u8", picked(480))
        assertEquals("lo.m3u8", picked(360)) // none that small: the smallest
    }

    @Test fun seenEpisodeGoesOnceTheNextIsHere() {
        fun d(id: String, state: Download.State, watched: Boolean = false, next: String? = null) =
            Download(Playable("Show", "", "u", PlayKind.Episode, id, null, null, "s"), "me", id, state, watched = watched, next = next)
        val seen = d("1", Download.State.Done, true, "episode:2")
        assertEquals(emptyList(), Downloads.replaced(listOf(seen, d("2", Download.State.Running))))
        assertEquals(listOf("1"), Downloads.replaced(listOf(seen, d("2", Download.State.Done))).map { it.folder })
        assertEquals(emptyList(), Downloads.replaced(listOf(d("1", Download.State.Done, true, ""), d("2", Download.State.Done)))) // the last episode stays
    }
}
