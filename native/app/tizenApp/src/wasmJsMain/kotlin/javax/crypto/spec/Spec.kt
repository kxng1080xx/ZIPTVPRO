package javax.crypto.spec

import javax.crypto.SecretKey

class SecretKeySpec(key: ByteArray, override val algorithm: String) : SecretKey {
    constructor(key: ByteArray, offset: Int, len: Int, algorithm: String) : this(key.copyOfRange(offset, offset + len), algorithm)
    override val encoded: ByteArray = key.copyOf()
}

class IvParameterSpec(iv: ByteArray) {
    constructor(iv: ByteArray, offset: Int, len: Int) : this(iv.copyOfRange(offset, offset + len))
    val iv: ByteArray = iv.copyOf()
}

class GCMParameterSpec(val tLen: Int, iv: ByteArray) {
    constructor(tLen: Int, iv: ByteArray, offset: Int, len: Int) : this(tLen, iv.copyOfRange(offset, offset + len))
    val iv: ByteArray = iv.copyOf()
}
