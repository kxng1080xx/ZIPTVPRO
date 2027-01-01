@file:OptIn(ExperimentalWasmJsInterop::class)

package java.io

import java.nio.charset.Charset
import ziptv.compat.Charsets
import ziptv.compat.latin1

// java.io on the TV: files live in host.js's in-memory store, saved to IndexedDB. Folders are implied by paths.

open class IOException(message: String? = null, cause: Throwable? = null) : Exception(message, cause)
class FileNotFoundException(message: String? = null) : IOException(message)
class EOFException(message: String? = null) : IOException(message)
class UncheckedIOException(message: String?, cause: IOException) : RuntimeException(message, cause)

private fun vfsReadText(p: String): String? = js("ZiptvHost.vfsReadText(p)")
private fun vfsWriteText(p: String, s: String): Unit = js("ZiptvHost.vfsWriteText(p, s)")
private fun vfsRemove(p: String): Unit = js("ZiptvHost.vfsRemove(p)")
private fun vfsExists(p: String): Boolean = js("ZiptvHost.vfsExists(p)")
private fun vfsIsFile(p: String): Boolean = js("ZiptvHost.vfsIsFile(p)")
private fun vfsSize(p: String): Int = js("ZiptvHost.vfsSize(p)")
private fun vfsTime(p: String): Double = js("ZiptvHost.vfsTime(p)")
private fun vfsList(p: String): String = js("ZiptvHost.vfsList(p)")
private fun vfsRename(a: String, b: String): Boolean = js("ZiptvHost.vfsRename(a, b)")

internal fun readAll(path: String): ByteArray? = vfsReadText(path)?.let(::latin1)
internal fun writeAll(path: String, bytes: ByteArray) = vfsWriteText(path, bytes.latin1())

fun interface FileFilter { fun accept(f: File): Boolean }
fun interface FilenameFilter { fun accept(dir: File, name: String): Boolean }

class File(path: String) : Comparable<File> {
    constructor(parent: String?, child: String) : this(if (parent.isNullOrEmpty()) child else "$parent/$child")
    constructor(parent: File?, child: String) : this(parent?.path, child)

    val path: String = path.replace('\\', '/').replace(MANY_SLASHES, "/").let { if (it.length > 1) it.removeSuffix("/") else it }
    val name: String get() = path.substringAfterLast('/')
    val parent: String? get() = path.substringBeforeLast('/', "").ifEmpty { if (path.startsWith("/") && path != "/") "/" else null }
    val parentFile: File? get() = parent?.let(::File)
    val absolutePath: String get() = path
    val absoluteFile: File get() = this
    val canonicalPath: String get() = path
    val canonicalFile: File get() = this
    val isFile: Boolean get() = vfsIsFile(path)
    val isDirectory: Boolean get() = !isFile && vfsExists(path)
    val isAbsolute: Boolean get() = path.startsWith("/")
    val isHidden: Boolean get() = name.startsWith(".")
    val usableSpace: Long get() = 0
    val freeSpace: Long get() = 0
    val totalSpace: Long get() = 0
    val extension: String get() = name.substringAfterLast('.', "")
    val nameWithoutExtension: String get() = name.substringBeforeLast(".")

    fun exists() = vfsExists(path)
    fun canRead() = exists()
    fun canWrite() = true
    fun length(): Long = vfsSize(path).toLong()
    fun lastModified(): Long = vfsTime(path).toLong()
    fun setLastModified(@Suppress("UNUSED_PARAMETER") t: Long) = exists()
    fun delete(): Boolean = exists().also { if (isFile) vfsRemove(path) }
    fun deleteOnExit() = Unit
    fun mkdirs() = true
    fun mkdir() = true
    fun createNewFile(): Boolean = if (exists()) false else { writeAll(path, ByteArray(0)); true }
    fun renameTo(dest: File): Boolean = vfsRename(path, dest.path)
    fun list(): Array<String>? = if (isFile) null else vfsList(path).split('\n').filter { it.isNotEmpty() }.toTypedArray()
    fun listFiles(): Array<File>? = list()?.map { File(this, it) }?.toTypedArray()
    fun listFiles(filter: FileFilter): Array<File>? = listFiles()?.filter { filter.accept(it) }?.toTypedArray()
    fun listFiles(filter: FilenameFilter): Array<File>? = listFiles()?.filter { filter.accept(this, it.name) }?.toTypedArray()
    fun toURI(): java.net.URI = java.net.URI("file://" + (if (isAbsolute) "" else "/") + path)
    fun toPath(): java.nio.file.Path = java.nio.file.Path(this)

    // kotlin.io's File extensions, as members: there is no default import to hang them on.
    fun readBytes(): ByteArray = readAll(path) ?: throw FileNotFoundException("$path (No such file or directory)")
    fun writeBytes(bytes: ByteArray) = writeAll(path, bytes)
    fun appendBytes(bytes: ByteArray) = writeAll(path, (readAll(path) ?: ByteArray(0)) + bytes)
    fun readText(charset: Charset = Charsets.UTF_8): String = readBytes().let { ziptv.compat.decode(it, 0, it.size, charset) }
    fun writeText(text: String, charset: Charset = Charsets.UTF_8) = writeAll(path, ziptv.compat.encode(text, charset))
    fun appendText(text: String, charset: Charset = Charsets.UTF_8) = appendBytes(ziptv.compat.encode(text, charset))
    fun readLines(charset: Charset = Charsets.UTF_8): List<String> = readText(charset).lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it }
    fun forEachLine(charset: Charset = Charsets.UTF_8, action: (String) -> Unit) = readLines(charset).forEach(action)
    fun deleteRecursively(): Boolean { walkBottomUp().forEach { it.delete() }; return true }
    fun walkTopDown(): Sequence<File> = sequence {
        yield(this@File)
        if (!isFile) listFiles()?.forEach { yieldAll(it.walkTopDown()) }
    }
    fun walkBottomUp(): Sequence<File> = walkTopDown().toList().asReversed().asSequence()
    fun walk() = walkTopDown()
    fun inputStream(): InputStream = ByteArrayInputStream(readBytes())
    fun outputStream(): OutputStream = FileOutputStream(this)
    fun bufferedReader(charset: Charset = Charsets.UTF_8) = BufferedReader(readText(charset))
    fun copyTo(target: File, overwrite: Boolean = false): File {
        if (target.exists() && !overwrite) throw IOException("${target.path} exists")
        target.writeBytes(readBytes()); return target
    }
    fun resolve(relative: String) = File(this, relative)

    override fun compareTo(other: File) = path.compareTo(other.path)
    override fun equals(other: Any?) = other is File && other.path == path
    override fun hashCode() = path.hashCode()
    override fun toString() = path

    companion object {
        private val MANY_SLASHES = Regex("/+")
        const val separator = "/"
        const val separatorChar = '/'
        const val pathSeparator = ":"
        fun createTempFile(prefix: String, suffix: String? = null, dir: File? = null): File =
            File(dir ?: File("/tmp"), "$prefix${kotlin.random.Random.nextLong().toULong()}${suffix ?: ".tmp"}").also { it.createNewFile() }
    }
}

interface Closeable : AutoCloseable {
    override fun close()
}

abstract class InputStream : Closeable {
    abstract fun read(): Int
    open fun read(b: ByteArray): Int = read(b, 0, b.size)
    open fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var n = 0
        while (n < len) {
            val c = read()
            if (c < 0) break
            b[off + n++] = c.toByte()
        }
        return if (n == 0) -1 else n
    }
    open fun readBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }
    fun readAllBytes() = readBytes()
    open fun available(): Int = 0
    open fun skip(n: Long): Long { var i = 0L; while (i < n && read() >= 0) i++; return i }
    override fun close() = Unit
    fun bufferedReader(charset: Charset = Charsets.UTF_8) = BufferedReader(readBytes().let { ziptv.compat.decode(it, 0, it.size, charset) })
    fun reader(charset: Charset = Charsets.UTF_8) = bufferedReader(charset)
    fun copyTo(out: OutputStream, bufferSize: Int = 8192): Long {
        val buf = ByteArray(bufferSize); var total = 0L
        while (true) { val n = read(buf); if (n < 0) break; out.write(buf, 0, n); total += n }
        return total
    }
}

open class ByteArrayInputStream(private val buf: ByteArray, private var pos: Int = 0, length: Int = buf.size - pos) : InputStream() {
    private val end = (pos + length).coerceAtMost(buf.size)
    override fun read(): Int = if (pos < end) buf[pos++].toInt() and 0xff else -1
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (pos >= end) return -1
        val n = minOf(len, end - pos)
        buf.copyInto(b, off, pos, pos + n); pos += n
        return n
    }
    override fun available() = end - pos
}

abstract class OutputStream : Closeable {
    abstract fun write(b: Int)
    open fun write(b: ByteArray) = write(b, 0, b.size)
    open fun write(b: ByteArray, off: Int, len: Int) { for (i in off until off + len) write(b[i].toInt()) }
    open fun flush() = Unit
    override fun close() = flush()
    fun bufferedWriter(charset: Charset = Charsets.UTF_8) = Writer(this, charset)
    fun writer(charset: Charset = Charsets.UTF_8) = Writer(this, charset)
}

open class ByteArrayOutputStream(initial: Int = 32) : OutputStream() {
    private var buf = ByteArray(maxOf(initial, 16))
    private var count = 0
    private fun room(n: Int) { if (count + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, count + n)) }
    override fun write(b: Int) { room(1); buf[count++] = b.toByte() }
    override fun write(b: ByteArray, off: Int, len: Int) { room(len); b.copyInto(buf, count, off, off + len); count += len }
    fun toByteArray(): ByteArray = buf.copyOf(count)
    fun size() = count
    fun reset() { count = 0 }
    override fun toString() = buf.decodeToString(0, count)
    fun toString(charset: Charset) = ziptv.compat.decode(buf, 0, count, charset)
    fun toString(charsetName: String) = toString(Charset(charsetName))
    fun writeTo(out: OutputStream) = out.write(buf, 0, count)
}

/** Writes through to the store on flush/close. */
class FileOutputStream(private val file: File, append: Boolean = false) : ByteArrayOutputStream() {
    constructor(path: String, append: Boolean = false) : this(File(path), append)
    private val head = if (append) readAll(file.path) ?: ByteArray(0) else ByteArray(0)
    init { if (!append) writeAll(file.path, ByteArray(0)) }
    override fun flush() = writeAll(file.path, head + toByteArray())
}

class FileInputStream(file: File) : ByteArrayInputStream(file.readBytes()) {
    constructor(path: String) : this(File(path))
}

class BufferedReader(text: String) : Closeable {
    private val lines = ArrayDeque(text.lines().let { if (it.lastOrNull() == "") it.dropLast(1) else it })
    private val all = text
    fun readLine(): String? = lines.removeFirstOrNull()
    fun readText() = all
    fun readLines(): List<String> = lines.toList().also { lines.clear() }
    fun lineSequence(): Sequence<String> = generateSequence { readLine() }
    fun <T> useLines(block: (Sequence<String>) -> T): T = block(lineSequence())
    override fun close() = Unit
}

class Writer(private val out: OutputStream, private val charset: Charset) : Closeable {
    fun write(s: String) = out.write(ziptv.compat.encode(s, charset))
    fun append(s: CharSequence): Writer { write(s.toString()); return this }
    fun flush() = out.flush()
    override fun close() = out.close()
}
