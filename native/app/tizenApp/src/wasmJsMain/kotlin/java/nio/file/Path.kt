package java.nio.file

class Path(private val file: java.io.File) {
    fun toUri(): java.net.URI = file.toURI()
    fun toFile() = file
    override fun toString() = file.path
}
