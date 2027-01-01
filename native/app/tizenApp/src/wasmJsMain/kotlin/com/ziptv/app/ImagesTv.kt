package com.ziptv.app

import coil3.map.Mapper
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.toUri

private fun jsImage(url: String, ua: String): String = js("ZiptvHost.image(url, ua)")

/** ImagesJvm.kt on the TV: memory cache only (the browser keeps its own HTTP cache). Poster hosts send no CORS
 *  headers, so a page can't read them itself: they come through the app's service. */
internal fun imageLoader(ctx: coil3.PlatformContext, @Suppress("UNUSED_PARAMETER") dataDir: String, userAgent: String): coil3.ImageLoader =
    coil3.ImageLoader.Builder(ctx) // no crossfade: a screen of posters fading in redraws it for every one
        .components {
            add(Mapper<String, coil3.Uri> { url, _ -> jsImage(url, userAgent).toUri() })
            add(KtorNetworkFetcherFactory())
        }
        .build()
