package com.ziptv.app

import java.io.File

/** The last crash, kept in the data folder so Settings can show it after a restart. */
object CrashLog {
    private var file: File? = null
    private var version = ""

    fun install(dataDir: String, appVersion: String) {
        if (file != null) return
        file = File(dataDir, "crash.txt")
        version = appVersion
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { write("Thread: ${t.name}\n${e.stackTraceToString()}") }
            previous?.uncaughtException(t, e)
        }
    }

    // ponytail: keeps only the newest crash; append if one report hides an earlier, different one.
    fun write(report: String) {
        file?.writeText("ZIPTV Pro $version · ${java.util.Date()}\n${report.take(60_000)}")
    }

    fun read(): String? = file?.takeIf { it.exists() }?.readText()
    fun clear() { file?.delete() }

    /** A crash the cloud log hasn't carried yet (it happened after the last upload that included one). */
    fun unsent(): Boolean = file?.let { it.exists() && it.lastModified() > sentMarker(it).lastModified() } ?: false
    fun markSent() { file?.let { runCatching { sentMarker(it).writeText("") } } }
    private fun sentMarker(f: File) = File(f.parentFile, "crash.sent")
}

/**
 * A running log of why things did or didn't play (source searches, links that failed). Kept in the data folder,
 * sent to the cloud with the check-in when it changed; /connect downloads it per device.
 */
object DebugLog {
    private const val MAX = 256 * 1024
    private var file: File? = null
    private val stamp = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
    @Volatile var changed = false

    fun install(dataDir: String) { file = File(dataDir, "debug.log") }

    @Synchronized fun add(line: String) {
        val f = file ?: return
        runCatching {
            f.appendText("${stamp.format(java.util.Date())} $line\n")
            // ponytail: rewrite to the newest half when full; fine at a few lines per search.
            if (f.length() > MAX) f.writeText(f.readText().takeLast(MAX / 2).substringAfter('\n'))
            changed = true
        }
    }

    @Synchronized fun read(): String = file?.takeIf { it.exists() }?.readText().orEmpty()
}
