package javax.crypto

import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.Key
import java.security.NoSuchAlgorithmException
import java.security.md5
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec

// What the scrapers and HLS downloads decrypt with: AES-GCM, AES-CBC (PKCS#5) and HMAC-MD5, in Kotlin
// (WebCrypto is async-only).

class AEADBadTagException(message: String? = null) : GeneralSecurityException(message)
class BadPaddingException(message: String? = null) : GeneralSecurityException(message)
class IllegalBlockSizeException(message: String? = null) : GeneralSecurityException(message)

interface SecretKey : Key

class Cipher private constructor(private val mode: String) {
    private var encrypt = false
    private lateinit var aes: Aes
    private var iv = ByteArray(16)
    private var tagBits = 128

    fun init(opmode: Int, key: Key) = init(opmode, key, null)

    fun init(opmode: Int, key: Key, spec: Any?) {
        encrypt = opmode == ENCRYPT_MODE
        aes = Aes(key.encoded)
        when (spec) {
            is GCMParameterSpec -> { iv = spec.iv; tagBits = spec.tLen }
            is IvParameterSpec -> iv = spec.iv
        }
    }

    fun doFinal(input: ByteArray): ByteArray = doFinal(input, 0, input.size)

    fun doFinal(input: ByteArray, off: Int, len: Int): ByteArray {
        val data = input.copyOfRange(off, off + len)
        return when (mode) {
            "AES/GCM/NOPADDING" -> if (encrypt) gcmEncrypt(data) else gcmDecrypt(data)
            "AES/CBC/PKCS5PADDING", "AES/CBC/PKCS7PADDING" -> if (encrypt) cbcEncrypt(data) else cbcDecrypt(data)
            else -> throw NoSuchAlgorithmException(mode)
        }
    }

    private fun cbcDecrypt(c: ByteArray): ByteArray {
        if (c.isEmpty() || c.size % 16 != 0) throw IllegalBlockSizeException("Input length must be a multiple of 16")
        val out = ByteArray(c.size)
        var prev = iv
        for (i in c.indices step 16) {
            val block = c.copyOfRange(i, i + 16)
            val p = aes.decryptBlock(block)
            for (j in 0 until 16) out[i + j] = (p[j].toInt() xor prev[j].toInt()).toByte()
            prev = block
        }
        val pad = out.last().toInt() and 0xff
        if (pad !in 1..16 || (1..pad).any { out[out.size - it].toInt() and 0xff != pad }) throw BadPaddingException("Bad padding")
        return out.copyOf(out.size - pad)
    }

    private fun cbcEncrypt(p: ByteArray): ByteArray {
        val pad = 16 - p.size % 16
        val data = p + ByteArray(pad) { pad.toByte() }
        val out = ByteArray(data.size)
        var prev = iv
        for (i in data.indices step 16) {
            val x = ByteArray(16) { (data[i + it].toInt() xor prev[it].toInt()).toByte() }
            prev = aes.encryptBlock(x)
            prev.copyInto(out, i)
        }
        return out
    }

    private fun j0(h: ByteArray): ByteArray =
        if (iv.size == 12) iv + byteArrayOf(0, 0, 0, 1)
        else ghash(h, ByteArray(0), iv)

    private fun ctr(j0: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        val counter = j0.copyOf()
        for (i in data.indices step 16) {
            inc32(counter)
            val k = aes.encryptBlock(counter)
            for (j in 0 until minOf(16, data.size - i)) out[i + j] = (data[i + j].toInt() xor k[j].toInt()).toByte()
        }
        return out
    }

    private fun tag(h: ByteArray, j0: ByteArray, c: ByteArray): ByteArray {
        val s = ghash(h, ByteArray(0), c)
        val e = aes.encryptBlock(j0)
        return ByteArray(tagBits / 8) { (s[it].toInt() xor e[it].toInt()).toByte() }
    }

    private fun gcmEncrypt(p: ByteArray): ByteArray {
        val h = aes.encryptBlock(ByteArray(16)); val j = j0(h)
        val c = ctr(j, p)
        return c + tag(h, j, c)
    }

    private fun gcmDecrypt(data: ByteArray): ByteArray {
        val t = tagBits / 8
        if (data.size < t) throw AEADBadTagException("Input too short")
        val c = data.copyOf(data.size - t)
        val h = aes.encryptBlock(ByteArray(16)); val j = j0(h)
        val want = tag(h, j, c)
        var diff = 0
        for (i in 0 until t) diff = diff or (want[i].toInt() xor data[c.size + i].toInt())
        if (diff != 0) throw AEADBadTagException("Tag mismatch")
        return ctr(j, c)
    }

    companion object {
        const val ENCRYPT_MODE = 1
        const val DECRYPT_MODE = 2
        fun getInstance(transformation: String): Cipher = transformation.uppercase().let {
            if (it == "AES/GCM/NOPADDING" || it.startsWith("AES/CBC/")) Cipher(it) else throw NoSuchAlgorithmException(transformation)
        }
    }
}

private fun inc32(b: ByteArray) {
    for (i in 15 downTo 12) { b[i] = (b[i] + 1).toByte(); if (b[i].toInt() != 0) break }
}

/** GHASH over A and C, then the 128-bit lengths block. */
private fun ghash(h: ByteArray, a: ByteArray, c: ByteArray): ByteArray {
    var y = ByteArray(16)
    fun absorb(data: ByteArray) {
        for (i in data.indices step 16) {
            for (j in 0 until minOf(16, data.size - i)) y[j] = (y[j].toInt() xor data[i + j].toInt()).toByte()
            y = gfMul(y, h)
        }
    }
    absorb(a); absorb(c)
    val len = ByteArray(16)
    val ab = a.size.toLong() * 8; val cb = c.size.toLong() * 8
    for (i in 0 until 8) { len[7 - i] = (ab ushr (8 * i)).toByte(); len[15 - i] = (cb ushr (8 * i)).toByte() }
    absorb(len)
    return y
}

private fun gfMul(x: ByteArray, y: ByteArray): ByteArray {
    val z = ByteArray(16)
    val v = y.copyOf()
    for (i in 0 until 128) {
        if ((x[i / 8].toInt() shr (7 - i % 8)) and 1 == 1) for (j in 0 until 16) z[j] = (z[j].toInt() xor v[j].toInt()).toByte()
        val lsb = v[15].toInt() and 1
        for (j in 15 downTo 1) v[j] = (((v[j].toInt() and 0xff) ushr 1) or ((v[j - 1].toInt() and 1) shl 7)).toByte()
        v[0] = ((v[0].toInt() and 0xff) ushr 1).toByte()
        if (lsb == 1) v[0] = (v[0].toInt() xor 0xe1).toByte()
    }
    return z
}

/** AES-128/192/256 block cipher (FIPS-197), table-free. */
private class Aes(key: ByteArray) {
    private val nr: Int
    private val w: IntArray

    init {
        if (key.size != 16 && key.size != 24 && key.size != 32) throw InvalidKeyException("Invalid AES key length: ${key.size}")
        val nk = key.size / 4
        nr = nk + 6
        w = IntArray(4 * (nr + 1))
        for (i in 0 until nk) w[i] = ((key[4 * i].toInt() and 0xff) shl 24) or ((key[4 * i + 1].toInt() and 0xff) shl 16) or
            ((key[4 * i + 2].toInt() and 0xff) shl 8) or (key[4 * i + 3].toInt() and 0xff)
        var rcon = 1
        for (i in nk until w.size) {
            var t = w[i - 1]
            if (i % nk == 0) {
                t = subWord(t.rotateLeft(8)) xor (rcon shl 24)
                rcon = xtime(rcon)
            } else if (nk > 6 && i % nk == 4) t = subWord(t)
            w[i] = w[i - nk] xor t
        }
    }

    private fun subWord(x: Int) = (SBOX[(x ushr 24) and 0xff] shl 24) or (SBOX[(x ushr 16) and 0xff] shl 16) or
        (SBOX[(x ushr 8) and 0xff] shl 8) or SBOX[x and 0xff]

    private fun addRoundKey(s: IntArray, round: Int) {
        for (c in 0 until 4) {
            val k = w[round * 4 + c]
            s[c * 4] = s[c * 4] xor ((k ushr 24) and 0xff); s[c * 4 + 1] = s[c * 4 + 1] xor ((k ushr 16) and 0xff)
            s[c * 4 + 2] = s[c * 4 + 2] xor ((k ushr 8) and 0xff); s[c * 4 + 3] = s[c * 4 + 3] xor (k and 0xff)
        }
    }

    fun encryptBlock(input: ByteArray): ByteArray {
        val s = IntArray(16) { input[it].toInt() and 0xff }
        addRoundKey(s, 0)
        for (round in 1..nr) {
            for (i in 0 until 16) s[i] = SBOX[s[i]]
            shiftRows(s)
            if (round != nr) mixColumns(s)
            addRoundKey(s, round)
        }
        return ByteArray(16) { s[it].toByte() }
    }

    fun decryptBlock(input: ByteArray): ByteArray {
        val s = IntArray(16) { input[it].toInt() and 0xff }
        addRoundKey(s, nr)
        for (round in nr - 1 downTo 0) {
            invShiftRows(s)
            for (i in 0 until 16) s[i] = INV_SBOX[s[i]]
            addRoundKey(s, round)
            if (round != 0) invMixColumns(s)
        }
        return ByteArray(16) { s[it].toByte() }
    }

    // State is column-major: s[c*4 + r].
    private fun shiftRows(s: IntArray) {
        for (r in 1 until 4) {
            val row = IntArray(4) { s[((it + r) % 4) * 4 + r] }
            for (c in 0 until 4) s[c * 4 + r] = row[c]
        }
    }

    private fun invShiftRows(s: IntArray) {
        for (r in 1 until 4) {
            val row = IntArray(4) { s[((it - r + 4) % 4) * 4 + r] }
            for (c in 0 until 4) s[c * 4 + r] = row[c]
        }
    }

    private fun mixColumns(s: IntArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4]; val a1 = s[c * 4 + 1]; val a2 = s[c * 4 + 2]; val a3 = s[c * 4 + 3]
            s[c * 4] = mul(a0, 2) xor mul(a1, 3) xor a2 xor a3
            s[c * 4 + 1] = a0 xor mul(a1, 2) xor mul(a2, 3) xor a3
            s[c * 4 + 2] = a0 xor a1 xor mul(a2, 2) xor mul(a3, 3)
            s[c * 4 + 3] = mul(a0, 3) xor a1 xor a2 xor mul(a3, 2)
        }
    }

    private fun invMixColumns(s: IntArray) {
        for (c in 0 until 4) {
            val a0 = s[c * 4]; val a1 = s[c * 4 + 1]; val a2 = s[c * 4 + 2]; val a3 = s[c * 4 + 3]
            s[c * 4] = mul(a0, 14) xor mul(a1, 11) xor mul(a2, 13) xor mul(a3, 9)
            s[c * 4 + 1] = mul(a0, 9) xor mul(a1, 14) xor mul(a2, 11) xor mul(a3, 13)
            s[c * 4 + 2] = mul(a0, 13) xor mul(a1, 9) xor mul(a2, 14) xor mul(a3, 11)
            s[c * 4 + 3] = mul(a0, 11) xor mul(a1, 13) xor mul(a2, 9) xor mul(a3, 14)
        }
    }

    companion object {
        fun xtime(x: Int) = ((x shl 1) xor (if (x and 0x80 != 0) 0x1b else 0)) and 0xff
        fun mul(a: Int, b: Int): Int {
            var x = a; var y = b; var r = 0
            while (y != 0) { if (y and 1 != 0) r = r xor x; x = xtime(x); y = y ushr 1 }
            return r
        }

        val SBOX = IntArray(256)
        val INV_SBOX = IntArray(256)

        init {
            // Generate the S-box from the multiplicative inverse in GF(2^8) and the affine map.
            var p = 1; var q = 1
            do {
                p = p xor ((p shl 1) and 0xff) xor (if (p and 0x80 != 0) 0x1b else 0)
                q = q xor (q shl 1); q = q xor (q shl 2); q = q xor (q shl 4); q = q and 0xff
                if (q and 0x80 != 0) q = q xor 0x09
                val x = q xor q.rotl8(1) xor q.rotl8(2) xor q.rotl8(3) xor q.rotl8(4)
                SBOX[p] = (x xor 0x63) and 0xff
            } while (p != 1)
            SBOX[0] = 0x63
            for (i in 0 until 256) INV_SBOX[SBOX[i]] = i
        }

        private fun Int.rotl8(n: Int) = ((this shl n) or (this ushr (8 - n))) and 0xff
    }
}

class Mac private constructor(val algorithm: String, private val hash: (ByteArray) -> ByteArray, private val block: Int) {
    private var key = ByteArray(0)
    private val buf = java.io.ByteArrayOutputStream()

    fun init(k: Key) {
        var raw = k.encoded
        if (raw.size > block) raw = hash(raw)
        key = raw.copyOf(block)
        buf.reset()
    }

    fun update(b: ByteArray) = buf.write(b, 0, b.size)
    fun update(b: ByteArray, off: Int, len: Int) = buf.write(b, off, len)

    fun doFinal(): ByteArray {
        val inner = hash(ByteArray(block) { (key[it].toInt() xor 0x36).toByte() } + buf.toByteArray())
        buf.reset()
        return hash(ByteArray(block) { (key[it].toInt() xor 0x5c).toByte() } + inner)
    }

    fun doFinal(b: ByteArray): ByteArray { update(b); return doFinal() }

    companion object {
        // ponytail: HMAC-MD5 only, as MessageDigest; others join when a caller needs them.
        fun getInstance(algorithm: String): Mac = when (algorithm.uppercase()) {
            "HMACMD5" -> Mac(algorithm, ::md5, 64)
            else -> throw NoSuchAlgorithmException(algorithm)
        }
    }
}
