package com.ziptv.plugins.runtime

import com.ziptv.sources.PluginRuntimeResult

// ponytail: plugin (anime) sources need a JS sandbox; on the TV they report unavailable and the other sources still run.
// Upgrade path: run plugin code in a sandboxed iframe/Worker with the same host API as JsBindings.kt.
internal object PluginRuntime {
    fun setSearchPaused(@Suppress("UNUSED_PARAMETER") paused: Boolean) = Unit

    suspend fun executePlugin(
        code: String, tmdbId: String, mediaType: String, season: Int?, episode: Int?, scraperId: String,
        respectSearchPause: Boolean = true,
    ): List<PluginRuntimeResult> = throw UnsupportedOperationException("Plugins aren't available on this TV")
}
