@file:OptIn(ExperimentalWasmJsInterop::class)

package ziptv.compat

import java.nio.charset.Charset
import kotlin.math.abs as kabs
import kotlin.math.pow

// What the shared code gets from java.lang / kotlin-jvm on the apps. The names are re-exported per package by
// the generated Compat.kt (build.gradle.kts: compatSources), because Kotlin has no default imports to extend.

// ---- bytes <-> JS: one char per byte (host.js) ----
fun latin1(s: String): ByteArray = ByteArray(s.length) { s[it].code.toByte() }
fun ByteArray.latin1(offset: Int = 0, length: Int = size - offset): String =
    CharArray(length) { (this[offset + it].toInt() and 0xff).toChar() }.concatToString()

private fun jsNow(): Double = js("Date.now()")
private fun jsPerf(): Double = js("performance.now()")
private fun jsUserAgent(): String = js("navigator.userAgent")

object System {
    private val props = HashMap<String, String>()
    fun currentTimeMillis(): Long = jsNow().toLong()
    fun nanoTime(): Long = (jsPerf() * 1_000_000).toLong()
    /** Non-null like Java's platform type reads in Kotlin; unknown keys are "". */
    fun getProperty(key: String): String = props[key] ?: when (key) {
        "os.name" -> "Tizen"
        "os.arch" -> "wasm"
        "java.io.tmpdir" -> "/tmp"
        "user.home" -> "/"
        "http.agent" -> jsUserAgent()
        "line.separator" -> "\n"
        else -> ""
    }
    fun getProperty(key: String, def: String): String = getProperty(key).ifEmpty { def }
    fun setProperty(key: String, value: String): String? = props.put(key, value)
    fun getenv(@Suppress("UNUSED_PARAMETER") key: String): String? = null
    fun lineSeparator() = "\n"
    fun arraycopy(src: Any, srcPos: Int, dest: Any, destPos: Int, length: Int) {
        when (src) {
            is ByteArray -> src.copyInto(dest as ByteArray, destPos, srcPos, srcPos + length)
            is IntArray -> src.copyInto(dest as IntArray, destPos, srcPos, srcPos + length)
            is CharArray -> src.copyInto(dest as CharArray, destPos, srcPos, srcPos + length)
            is LongArray -> src.copyInto(dest as LongArray, destPos, srcPos, srcPos + length)
            is Array<*> -> @Suppress("UNCHECKED_CAST") (src as Array<Any?>).copyInto(dest as Array<Any?>, destPos, srcPos, srcPos + length)
            else -> error("arraycopy: ${src::class}")
        }
    }
}

object Math {
    fun abs(v: Int) = kabs(v)
    fun abs(v: Long) = kabs(v)
    fun abs(v: Double) = kabs(v)
    fun abs(v: Float) = kabs(v)
    fun min(a: Int, b: Int) = minOf(a, b)
    fun min(a: Long, b: Long) = minOf(a, b)
    fun min(a: Double, b: Double) = minOf(a, b)
    fun min(a: Float, b: Float) = minOf(a, b)
    fun max(a: Int, b: Int) = maxOf(a, b)
    fun max(a: Long, b: Long) = maxOf(a, b)
    fun max(a: Double, b: Double) = maxOf(a, b)
    fun max(a: Float, b: Float) = maxOf(a, b)
    fun floor(v: Double) = kotlin.math.floor(v)
    fun ceil(v: Double) = kotlin.math.ceil(v)
    fun round(v: Double): Long = kotlin.math.floor(v + 0.5).toLong()
    fun round(v: Float): Int = kotlin.math.floor(v + 0.5f).toInt()
    fun pow(a: Double, b: Double) = a.pow(b)
    fun sqrt(v: Double) = kotlin.math.sqrt(v)
    fun log10(v: Double) = kotlin.math.log10(v)
    fun random() = kotlin.random.Random.nextDouble()
}


object Integer {
    const val MAX_VALUE = Int.MAX_VALUE
    const val MIN_VALUE = Int.MIN_VALUE
    fun rotateLeft(i: Int, d: Int) = i.rotateLeft(d)
    fun rotateRight(i: Int, d: Int) = i.rotateRight(d)
    fun remainderUnsigned(a: Int, b: Int) = (a.toUInt() % b.toUInt()).toInt()
    fun divideUnsigned(a: Int, b: Int) = (a.toUInt() / b.toUInt()).toInt()
    fun parseInt(s: String) = s.toInt()
    fun parseInt(s: String, radix: Int) = s.toInt(radix)
    fun valueOf(i: Int) = i
    fun toHexString(i: Int) = i.toUInt().toString(16)
    fun toString(i: Int) = i.toString()
}

/** The browser runs one thread: work "on" another thread runs inline, sleeps return at once. */
class Thread(private val task: () -> Unit = {}) {
    constructor(task: () -> Unit, name: String) : this(task) { this.name = name }
    var name: String = "main"
    var isDaemon = false
    var priority = 5
    fun start() = task()
    fun interrupt() = Unit
    val isAlive get() = false
    fun join(@Suppress("UNUSED_PARAMETER") ms: Long = 0) = Unit
    fun interface UncaughtExceptionHandler { fun uncaughtException(t: Thread, e: Throwable) }
    companion object {
        private val main = Thread()
        private var handler: UncaughtExceptionHandler? = null
        // ponytail: no blocking sleep in a browser; callers here only pace retries, so they just retry sooner.
        fun sleep(@Suppress("UNUSED_PARAMETER") ms: Long) = Unit
        fun currentThread() = main
        fun getDefaultUncaughtExceptionHandler() = handler
        fun setDefaultUncaughtExceptionHandler(h: UncaughtExceptionHandler?) { handler = h }
    }
}

@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY)
annotation class Volatile

@Target(AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.PROPERTY_SETTER)
annotation class Synchronized

object Charsets {
    val UTF_8 = Charset("UTF-8")
    val ISO_8859_1 = Charset("ISO-8859-1")
    val US_ASCII = Charset("US-ASCII")
    val UTF_16 = Charset("UTF-16")
}

fun decode(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String =
    if (charset.latin) bytes.latin1(offset, length) else bytes.decodeToString(offset, offset + length)

fun encode(s: String, charset: Charset): ByteArray = if (charset.latin) latin1(s) else s.encodeToByteArray()

/** java.util.Formatter, the parts the app uses: %s %d %x %f %e with flags, width and precision, plus %n and %%. */
fun format(fmt: String, args: Array<out Any?>): String {
    val out = StringBuilder()
    var i = 0
    var next = 0
    while (i < fmt.length) {
        val c = fmt[i]
        if (c != '%') { out.append(c); i++; continue }
        val m = SPEC.matchAt(fmt, i) ?: throw IllegalArgumentException("Bad format at $i: $fmt")
        i = m.range.last + 1
        val (index, flags, widthS, precS, conv) = m.destructured
        when (conv) {
            "%" -> { out.append('%'); continue }
            "n" -> { out.append('\n'); continue }
        }
        val arg = if (index.isNotEmpty()) args[index.dropLast(1).toInt() - 1] else args[next++]
        val prec = precS.drop(1).toIntOrNull()
        var s = when (conv) {
            "s", "S" -> arg.toString().let { if (prec != null) it.take(prec) else it }
            "d" -> (arg as Number).toLong().let { v -> if (',' in flags) grouped(v) else v.toString() }
            "x", "X" -> when (arg) {
                is Byte -> (arg.toInt() and 0xff).toString(16)
                is Short -> (arg.toInt() and 0xffff).toString(16)
                is Int -> arg.toUInt().toString(16)
                else -> (arg as Number).toLong().toULong().toString(16)
            }
            "f" -> fixed((arg as Number).toDouble(), prec ?: 6)
            "e" -> (arg as Number).toDouble().let { v -> sci(v, prec ?: 6) }
            "c" -> arg.toString()
            "b" -> (arg != null && arg != false).toString()
            else -> throw IllegalArgumentException("Unsupported %$conv")
        }
        if (conv == "S" || conv == "X") s = s.uppercase()
        if ('+' in flags && conv in "df" && !s.startsWith("-")) s = "+$s"
        val width = widthS.toIntOrNull() ?: 0
        s = when {
            s.length >= width -> s
            '-' in flags -> s.padEnd(width)
            '0' in flags -> { val neg = s.startsWith("-") || s.startsWith("+"); if (neg) s[0] + s.drop(1).padStart(width - 1, '0') else s.padStart(width, '0') }
            else -> s.padStart(width)
        }
        out.append(s)
    }
    return out.toString()
}

private val SPEC = Regex("""%(\d+\$)?([-+0, #]*)(\d+)?(\.\d+)?([sSdxXfecbn%])""")

private fun grouped(v: Long): String {
    val d = kabs(v).toString().reversed().chunked(3).joinToString(",").reversed()
    return if (v < 0) "-$d" else d
}

/** Half-up fixed notation, like Java's %.nf. */
fun fixed(v: Double, prec: Int): String {
    if (v.isNaN()) return "NaN"
    if (v.isInfinite()) return if (v > 0) "Infinity" else "-Infinity"
    return jsFixed(v, prec)
}

private fun jsFixed(v: Double, p: Int): String = js("v.toFixed(p)")
private fun jsExp(v: Double, p: Int): String = js("v.toExponential(p)")
private fun sci(v: Double, p: Int): String = jsExp(v, p).replace(Regex("e([+-])(\\d)$"), "e$10$2")
