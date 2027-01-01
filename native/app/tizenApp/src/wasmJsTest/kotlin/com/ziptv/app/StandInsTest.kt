package com.ziptv.app

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** The TV's java.* stand-ins against known answers (the crypto ones come from OpenSSL). */
class StandInsTest {
    private val text = "ZIPTV secret message, 37 bytes long!!"
    private val k16 = "0123456789abcdef".encodeToByteArray()
    private val k32 = k16 + k16
    private val iv = "abcdef9876543210".encodeToByteArray()
    private val nonce = "abcdefghijkl".encodeToByteArray()
    private fun hex(b: ByteArray) = b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    private fun roundTrip(mode: String, key: ByteArray, spec: Any, want: String) {
        fun run(op: Int, b: ByteArray) = Cipher.getInstance(mode).run { init(op, SecretKeySpec(key, "AES"), spec); doFinal(b) }
        val sealed = run(Cipher.ENCRYPT_MODE, text.encodeToByteArray())
        assertEquals(want, hex(sealed))
        assertEquals(text, run(Cipher.DECRYPT_MODE, sealed).decodeToString())
    }

    @Test fun cbc() {
        roundTrip("AES/CBC/PKCS5Padding", k16, IvParameterSpec(iv), "b4f2f447d41c98bba17286576cbe5ad93260b393130fe632ce0adb997c9ea3adf3c3d3483178902b475daacf2de73aa4")
        roundTrip("AES/CBC/PKCS5Padding", k32, IvParameterSpec(iv), "763b22cdf7a4db974ca9c097dd4280e584a7f4e0306c75321b710e546c4493ab3a945fd0b840d8a85b06fc6f08a4fe26")
    }

    @Test fun gcm() {
        roundTrip("AES/GCM/NoPadding", k16, GCMParameterSpec(128, nonce), "bf9b2ce105852ac03a42d14ed653ba7a79748b8214db0065a49eb40c372468dd737038b01ff04318875e6bb54fe3afbd67d684dfe4")
        roundTrip("AES/GCM/NoPadding", k32, GCMParameterSpec(128, nonce), "338599eb9dc51eb6006e97652af43d4c2f50dc7a95a05c6c3edc47e8b72fee8603a6c7dd0f4e6d4b8a92bf8bddf1b882dc3cf5c9eb")
        assertFails { Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, SecretKeySpec(k16, "AES"), GCMParameterSpec(128, nonce)); doFinal(ByteArray(40)) } }
    }

    @Test fun hashes() {
        assertEquals("7972afc02293d5d845b9e3f62a29e0fa", hex(Mac.getInstance("HmacMD5").run { init(SecretKeySpec("key".encodeToByteArray(), "HmacMD5")); doFinal(text.encodeToByteArray()) }))
        assertEquals("2ae171bf939146a7587ad86162c17f7d", hex(java.security.MessageDigest.getInstance("MD5").digest(text.encodeToByteArray())))
    }

    @Test fun dates() {
        val d = Date(1_798_765_200_000) // 2027-01-01T01:00:00Z
        fun f(p: String, z: String) = SimpleDateFormat(p, Locale.US).apply { timeZone = TimeZone.getTimeZone(z) }.format(d)
        assertEquals("2027-01-01T01:00:00Z", f("yyyy-MM-dd'T'HH:mm:ss'Z'", "UTC"))
        assertEquals("20261231", f("yyyyMMdd", "America/New_York"))
        assertEquals("8:00 PM · Thu, Dec 31", f("h:mm a · EEE, MMM d", "America/New_York"))
        assertEquals("Friday, January 1, 2027", f("EEEE, MMMM d, yyyy", "UTC"))
        assertEquals(d.time, SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse("2027-01-01T01:00:00Z")!!.time)
    }

    @Test fun format() {
        assertEquals("1.3 GB", String.format(Locale.US, "%.1f GB", 1.26))
        assertEquals("12 MB", String.format(Locale.US, "%d MB", 12L))
        assertEquals("0a", "%02x".format(10))
        assertEquals("S01E07", "S%02dE%02d".format(1, 7))
    }

    @Test fun subtitles() {
        val srt = "\uFEFF1\r\n00:00:01,500 --> 00:00:03,000\r\n<i>Hello</i>\r\nthere\r\n\r\n2\r\n00:00:02,500 --> 00:00:04,000\r\nTom &amp; Ann\r\n"
        val cues = com.ziptv.tv.parseCues(srt)
        fun at(ms: Long) = com.ziptv.tv.cueAt(cues, ms)
        assertEquals("", at(1_000)); assertEquals("Hello\nthere", at(1_500)); assertEquals("Hello\nthere\nTom & Ann", at(2_700))
        assertEquals("Tom & Ann", at(3_500)); assertEquals("", at(4_000))
        assertEquals("Hi", com.ziptv.tv.cueAt(com.ziptv.tv.parseCues("WEBVTT\n\n00:01.000 --> 00:02.000 line:90%\nHi"), 1_200))
    }
}
