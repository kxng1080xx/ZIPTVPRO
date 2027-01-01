package com.ziptv.app

import com.ziptv.core.ContentKind
import com.ziptv.core.WatchProgress
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ------------------------------------------------------------------ on the phone

data class FoundTv(val id: String, val name: String, val host: String, val port: Int)

/** What the TV says it's playing. [state] = "idle", "loading", "playing" or "paused". */
data class RemoteNow(
    val state: String, val title: String, val subtitle: String, val image: String?, val live: Boolean, val skips: Boolean,
    val positionMs: Long, val durationMs: Long, val volume: Int, val muted: Boolean, val error: String?, val item: Playable?,
    /** It takes arrows, OK and Back from the phone. A Samsung TV doesn't. */
    val keys: Boolean,
)

// ------------------------------------------------------------------ messages

private fun JSONObject.str(k: String): String? = if (isNull(k)) null else optString(k).ifEmpty { null }

/** Everything another device (or a later launch: downloads) needs to play the same thing. */
internal fun Playable.toJson(): JSONObject = JSONObject().put("title", title).put("subtitle", subtitle).put("url", url).put("kind", kind.name)
    .put("id", streamId).putOpt("image", image).putOpt("ext", extension).putOpt("series", seriesId).putOpt("plot", plot).put("secs", durationSecs)
    .put("copies", JSONArray(providerCopies.map { (u, n) -> JSONObject().put("u", u).put("n", n) }))
    .putOpt("source", source?.let { q ->
        JSONObject().put("title", q.title).putOpt("year", q.year).put("series", q.series).putOpt("s", q.season).putOpt("e", q.episode).putOpt("imdb", q.imdb)
    })

/** null = not something to play (unknown kind, or a link that isn't a web address or built-in title). */
internal fun JSONObject.toPlayable(): Playable? {
    fun ok(u: String) = u.startsWith("http://") || u.startsWith("https://") || Extras.isExt(u)
    val kind = PlayKind.entries.firstOrNull { it.name == optString("kind") && it != PlayKind.Recording } ?: return null
    val url = optString("url").takeIf(::ok) ?: return null
    val copies = optJSONArray("copies")
    return Playable(
        optString("title"), optString("subtitle"), url, kind, optString("id"), str("image"), str("ext"), str("series"),
        source = optJSONObject("source")?.let { q ->
            SourceQuery(q.optString("title"), q.str("year"), q.optBoolean("series"),
                q.optInt("s").takeIf { q.has("s") }, q.optInt("e").takeIf { q.has("e") }, q.str("imdb"))
        },
        plot = str("plot"), durationSecs = optInt("secs"),
        providerCopies = (0 until (copies?.length() ?: 0)).mapNotNull { copies!!.optJSONObject(it) }.map { it.optString("u") to it.optString("n") }.filter { ok(it.first) },
    )
}

internal fun JSONObject.toNow() = RemoteNow(optString("state", "idle"), optString("title"), optString("subtitle"), str("image"), optBoolean("live"),
    optBoolean("skips"), optLong("pos"), optLong("dur"), optInt("vol", 100), optBoolean("muted"), str("error"), optJSONObject("item")?.toPlayable(), optBoolean("keys", true))

/** The TV's answer to "what's on": sent to connected phones every second. */
internal fun AppModel.remoteStatus(): JSONObject {
    val keys = platform.updatePlatform != "tizen"
    val item = nowPlaying ?: return JSONObject().put("keys", keys).put("state", "idle").put("vol", player.volume).put("muted", player.muted)
    val state = when (player.state.value) {
        PlayerState.Playing -> "playing"
        PlayerState.Paused -> "paused"
        else -> if (playError != null) "idle" else "loading"
    }
    return JSONObject().put("keys", keys).put("state", state).put("title", item.title).put("subtitle", item.subtitle).putOpt("image", item.image).put("live", item.live)
        .put("skips", if (item.live) zapList.size > 1 else item.kind == PlayKind.Episode && item.seriesId != null)
        .put("pos", if (item.live) 0 else player.positionMs()).put("dur", if (item.live) 0 else player.durationMs())
        .put("vol", player.volume).put("muted", player.muted).putOpt("error", playError)
        // No links in it: the phone only needs to know which title this is, to keep its own place in it.
        .put("item", item.copy(url = "http://tv/", providerCopies = emptyList(), plot = null).toJson())
}

private fun loginOf(id: String) = id.substringBeforeLast('|').trim().trimEnd('/').lowercase() + "|" + id.substringAfterLast('|').trim()

/** A button pressed (or a title picked) on the phone. Returns what to tell the phone when it can't be done. */
internal fun AppModel.remoteCommand(j: JSONObject): String? {
    when (j.optString("c")) {
        "play" -> return remotePlay(j)
        "toggle" -> if (nowPlaying != null) player.togglePause()
        "seek" -> if (nowPlaying?.seekable == true) player.seekTo(j.optLong("ms").coerceIn(0, player.durationMs().coerceAtLeast(0)))
        "stop" -> stop()
        "skip" -> skipTo(if (j.optInt("d") < 0) -1 else 1)
        "vol" -> { player.muted = false; player.volume = j.optInt("v").coerceIn(0, 100) }
        "mute" -> player.muted = !player.muted
        "home" -> { stop(); showGuide = false; tab = Tab.Home }
        "search" -> { if (fullscreen) stop(); searchQuery = j.optString("q").take(100); tab = Tab.Search }
        "key" -> RemoteKey.entries.firstOrNull { it.name == j.optString("k") }?.let { k -> platform.pressKey(k) }
    }
    return null
}

private fun AppModel.remotePlay(j: JSONObject): String? {
    val item = j.optJSONObject("item")?.toPlayable() ?: return "The TV can't play that"
    val login = loginOf(j.optString("playlist"))
    if (active == null) return "Set up a playlist on the TV first"
    if (loginOf(active!!.id) != login && !Extras.isExt(item.streamId)) {
        // The ids are that playlist's: under another one they'd be other titles.
        open(playlists.firstOrNull { loginOf(it.id) == login } ?: return "The TV doesn't have this playlist. Add it there first.")
    }
    profiles.picking = false
    item.progressKey?.let { key ->
        val pos = j.optLong("pos"); val at = j.optLong("at")
        if (j.optBoolean("restart")) user?.removeProgress(key)
        else if (pos > 0 && at > (user?.progress(key)?.updatedAt ?: 0)) user?.setProgress(item.progressAt(pos, j.optLong("dur"), at))
    }
    if (!item.live) { play(item, full = true); return null }
    scope.launch {
        val ch = channel(item.streamId)
        // The whole category, so channel up / down on either remote works.
        if (ch != null) playChannel(ch, withContext(Dispatchers.IO) { library?.channels(ch.categoryId) }?.ifEmpty { null } ?: listOf(ch), full = true)
        else play(item, full = true)
    }
    return null
}

internal fun Playable.progressAt(pos: Long, dur: Long, at: Long) = WatchProgress(progressKey.orEmpty(),
    if (kind == PlayKind.Movie) ContentKind.MOVIE else ContentKind.SERIES, title, subtitle, image, streamId, extension, seriesId, pos, dur, at)

enum class RemoteKey { Up, Down, Left, Right, Ok, Back }
