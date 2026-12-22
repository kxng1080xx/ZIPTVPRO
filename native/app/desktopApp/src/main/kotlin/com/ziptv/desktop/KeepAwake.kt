package com.ziptv.desktop

import com.ziptv.app.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

private interface PowerApi : com.sun.jna.Library {
    fun SetThreadExecutionState(flags: Int): Int
}

/**
 * No sleep and no screen saver while something plays: we draw the video ourselves, so the system can't tell.
 * Paused, stopped or failed: the computer's own sleep settings apply again.
 */
internal fun keepAwake(state: Flow<PlayerState>) {
    // One thread for good: Windows ties the request to the thread that made it.
    val thread = Executors.newSingleThreadExecutor { Thread(it, "keep-awake").apply { isDaemon = true } }
    var caffeinate: Process? = null
    CoroutineScope(thread.asCoroutineDispatcher()).launch {
        state.map { it is PlayerState.Playing || it is PlayerState.Buffering }.distinctUntilChanged().collect { on ->
            runCatching {
                if (isWindows) {
                    // ES_CONTINUOUS, and with it ES_SYSTEM_REQUIRED | ES_DISPLAY_REQUIRED
                    com.sun.jna.Native.load("kernel32", PowerApi::class.java)
                        .SetThreadExecutionState(if (on) 0x80000003.toInt() else 0x80000000.toInt())
                } else {
                    caffeinate?.destroy()
                    // -w: ends with us, also when we crash.
                    caffeinate = if (on) ProcessBuilder("/usr/bin/caffeinate", "-d", "-i", "-w", "${ProcessHandle.current().pid()}").start() else null
                }
            }
        }
    }
}
