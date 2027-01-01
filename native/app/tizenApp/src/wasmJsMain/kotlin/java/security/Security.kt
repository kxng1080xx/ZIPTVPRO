package java.security

// WebCrypto is async-only, so the digests the scrapers need are done here in Kotlin.

open class GeneralSecurityException(message: String? = null) : Exception(message)
class NoSuchAlgorithmException(message: String? = null) : GeneralSecurityException(message)
class InvalidKeyException(message: String? = null) : GeneralSecurityException(message)

interface Key {
    val algorithm: String
    val encoded: ByteArray
}

abstract class MessageDigest(val algorithm: String) {
    private val buf = java.io.ByteArrayOutputStream()
    fun update(b: ByteArray) = buf.write(b, 0, b.size)
    fun update(b: ByteArray, off: Int, len: Int) = buf.write(b, off, len)
    fun update(b: Byte) = buf.write(b.toInt())
    fun digest(): ByteArray = hash(buf.toByteArray()).also { buf.reset() }
    fun digest(b: ByteArray): ByteArray { update(b); return digest() }
    fun reset() = buf.reset()
    protected abstract fun hash(data: ByteArray): ByteArray

    companion object {
        // ponytail: MD5 is the only digest the shared code asks for; add others here when a caller needs one.
        fun getInstance(algorithm: String): MessageDigest = when (algorithm.uppercase().replace("-", "")) {
            "MD5" -> object : MessageDigest("MD5") { override fun hash(data: ByteArray) = md5(data) }
            else -> throw NoSuchAlgorithmException(algorithm)
        }
    }
}

private val MD5_S = intArrayOf(7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
    4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21)
private val MD5_K = IntArray(64) { (kotlin.math.abs(kotlin.math.sin(it + 1.0)) * 4294967296.0).toLong().toInt() }

fun md5(msg: ByteArray): ByteArray {
    val padLen = ((msg.size + 8) / 64 + 1) * 64
    val p = msg.copyOf(padLen)
    p[msg.size] = 0x80.toByte()
    val bits = msg.size.toLong() * 8
    for (i in 0 until 8) p[padLen - 8 + i] = (bits ushr (8 * i)).toByte()
    var a0 = 0x67452301; var b0 = 0xefcdab89.toInt(); var c0 = 0x98badcfe.toInt(); var d0 = 0x10325476
    val m = IntArray(16)
    for (chunk in 0 until padLen step 64) {
        for (i in 0 until 16) m[i] = (p[chunk + i * 4].toInt() and 0xff) or ((p[chunk + i * 4 + 1].toInt() and 0xff) shl 8) or
            ((p[chunk + i * 4 + 2].toInt() and 0xff) shl 16) or ((p[chunk + i * 4 + 3].toInt() and 0xff) shl 24)
        var a = a0; var b = b0; var c = c0; var d = d0
        for (i in 0 until 64) {
            var f: Int; val g: Int
            when (i / 16) {
                0 -> { f = (b and c) or (b.inv() and d); g = i }
                1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
            }
            f += a + MD5_K[i] + m[g]
            a = d; d = c; c = b
            b += f.rotateLeft(MD5_S[i])
        }
        a0 += a; b0 += b; c0 += c; d0 += d
    }
    val out = ByteArray(16)
    intArrayOf(a0, b0, c0, d0).forEachIndexed { i, v -> for (j in 0 until 4) out[i * 4 + j] = (v ushr (8 * j)).toByte() }
    return out
}

class SecureRandom {
    fun nextBytes(b: ByteArray) { kotlin.random.Random.nextBytes(b) }
    fun nextInt(bound: Int) = kotlin.random.Random.nextInt(bound)
}
