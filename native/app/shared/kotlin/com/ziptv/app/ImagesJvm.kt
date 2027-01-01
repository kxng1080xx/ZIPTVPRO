package com.ziptv.app

import coil3.request.crossfade

/** Coil on the apps: OkHttp with the app's User-Agent, posters cached in the data folder. Samsung TV: ImagesTv.kt. */
internal fun imageLoader(ctx: coil3.PlatformContext, dataDir: String, userAgent: String): coil3.ImageLoader =
    coil3.ImageLoader.Builder(ctx).crossfade(true)
        // Posters kept in the app's own folder (Coil's default on PC is %TEMP%, which Windows cleanup empties).
        .diskCache {
            coil3.disk.DiskCache.Builder().directory(okio.Path.Companion.run { java.io.File(dataDir, "images").toOkioPath() })
                .maxSizeBytes(512L * 1024 * 1024).build()
        }
        .components {
            add(coil3.network.okhttp.OkHttpNetworkFetcherFactory(callFactory = {
                okhttp3.OkHttpClient.Builder()
                    .addInterceptor { chain -> chain.proceed(chain.request().newBuilder().header("User-Agent", userAgent).build()) }
                    .build()
            }))
        }.build()
