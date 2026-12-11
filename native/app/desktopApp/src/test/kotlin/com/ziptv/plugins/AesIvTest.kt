package com.ziptv.plugins

import kotlin.test.Test
import kotlin.test.assertContentEquals

class AesIvTest {
    /** CryptoJS CBC reads only the first 16 IV bytes: MegaPlay/Anikoto pass "W0;27ToaUpl_P%'c" + "'c" (18). */
    @Test fun cbcUsesFirst16IvBytes() {
        val key = ByteArray(32) { it.toByte() }
        val iv = "W0;27ToaUpl_P%'c".encodeToByteArray()
        val enc = pluginAesEncrypt("AES-CBC", key, iv, "hello".encodeToByteArray())
        assertContentEquals("hello".encodeToByteArray(), pluginAesDecrypt("AES-CBC", key, iv + "'c".encodeToByteArray(), enc))
    }
}
