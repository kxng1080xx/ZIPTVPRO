package com.ziptv.app

import com.ziptv.core.TvSource
import com.ziptv.core.TvSourceFinder

/** TvSourcesJvm.kt serves the PC's LAN /tv page; a Samsung TV runs no LAN server. */
class TvSources(@Suppress("UNUSED_PARAMETER") model: AppModel) : TvSourceFinder {
    override fun find(title: String, year: String, series: Boolean, season: UInt, episode: UInt, id: String, caps: String): List<TvSource> = emptyList()
}
