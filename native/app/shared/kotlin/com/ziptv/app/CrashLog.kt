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
}
