package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ziptv.core.Episode
import com.ziptv.core.Series
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** A show ticked for alerts, and the newest episode it had when last looked at ([count] = how many in all). */
internal data class Followed(val id: String, val name: String, val cover: String?, val year: String?,
                             val season: Int, val number: Int, val count: Int)

/** "[n] new episodes" of one show, from the first new one to the newest. */
internal data class EpisodeAlert(val id: String, val name: String, val cover: String?, val year: String?,
                                 val from: String, val to: String, val n: Int, val at: Long, val read: Boolean) {
    val text get() = if (n == 1) "New episode · $to" else "$n new episodes · $from – $to"
}

/**
 * What came out since [f] was last looked at, and [f] brought up to date.
 * A list can also change without anything new: the provider's numbering and IMDb's differ, so the same episodes get
 * other numbers when one of the two didn't answer. New episodes make the list longer; more "new" ones than that is
 * renumbering, which is noted without an alert.
 */
internal fun newSince(f: Followed, eps: List<Episode>): Pair<Followed, List<Episode>> {
    val order = compareBy<Episode>({ it.season }, { it.number })
    val list = eps.filter { it.season > 0u }.distinctBy { it.season to it.number }.sortedWith(order) // 0 = specials
    val last = list.lastOrNull() ?: return f to emptyList()
    val fresh = list.filter { it.season.toInt() > f.season || (it.season.toInt() == f.season && it.number.toInt() > f.number) }
    if (fresh.isEmpty() && list.size < f.count) return f to emptyList() // part of the list: wait for the rest
    val now = f.copy(season = last.season.toInt(), number = last.number.toInt(), count = list.size)
    return now to if (fresh.size <= list.size - f.count) fresh else emptyList()
}

/** New-episode alerts for the shows ticked on their page. Kept per playlist, with its favorites. */
class NewEpisodes(private val model: AppModel) {
    /** The bell's panel. */
    var open by mutableStateOf(false); private set

    private fun load() = runCatching { JSONObject(model.user?.setting(KEY) ?: "{}") }.getOrDefault(JSONObject())
    private fun rows(name: String) = load().optJSONArray(name).let { a -> (0 until (a?.length() ?: 0)).mapNotNull { a!!.optJSONObject(it) } }
    private fun JSONObject.text(k: String) = optString(k).ifBlank { null }

    internal fun shows(): List<Followed> = rows("shows").map {
        Followed(it.optString("id"), it.optString("name"), it.text("cover"), it.text("year"), it.optInt("s"), it.optInt("e"), it.optInt("n"))
    }

    internal fun alerts(): List<EpisodeAlert> = rows("alerts").map {
        EpisodeAlert(it.optString("id"), it.optString("name"), it.text("cover"), it.text("year"), it.optString("from"), it.optString("to"),
            it.optInt("n"), it.optLong("at"), it.optBoolean("read"))
    }

    private fun save(shows: List<Followed> = shows(), alerts: List<EpisodeAlert> = alerts(), checked: Long = load().optLong("checked")) {
        model.setSetting(KEY, JSONObject().put("checked", checked)
            .put("shows", JSONArray(shows.map { JSONObject().put("id", it.id).put("name", it.name).put("cover", it.cover ?: "").put("year", it.year ?: "")
                .put("s", it.season).put("e", it.number).put("n", it.count) }))
            .put("alerts", JSONArray(alerts.map { JSONObject().put("id", it.id).put("name", it.name).put("cover", it.cover ?: "").put("year", it.year ?: "")
                .put("from", it.from).put("to", it.to).put("n", it.n).put("at", it.at).put("read", it.read) }))
            .toString())
    }

    fun follows(id: String) = shows().any { it.id == id }

    /** The checkbox. [eps] is what the page lists now: only later ones are new. */
    fun follow(s: Series, eps: List<Episode>, on: Boolean) {
        val others = shows().filterNot { it.id == s.seriesId }
        save(shows = if (on) others + newSince(Followed(s.seriesId, s.name, s.cover, s.year, 0, 0, 0), eps).first else others,
            alerts = if (on) alerts() else alerts().filterNot { it.id == s.seriesId })
    }

    fun unread() = alerts().count { !it.read }
    fun clear() = save(alerts = emptyList())

    fun show() {
        // PC web tabs are a native window drawn over everything, so the panel would open behind the page.
        if (model.tab == Tab.Web && model.platform.device == DeviceClass.Desktop) model.tab = Tab.Home
        open = true
    }

    /** Closing the panel means they've been seen. */
    fun close() {
        open = false
        if (unread() > 0) save(alerts = alerts().map { it.copy(read = true) })
    }

    internal fun openShow(a: EpisodeAlert) {
        close()
        model.scope.launch {
            val s = withContext(Dispatchers.IO) { model.library?.seriesByIds(listOf(a.id))?.firstOrNull() } ?: Series(a.id, a.name, "", a.cover, 0f, a.year, 0)
            model.tab = Tab.Series
            model.openSeries = s
        }
    }

    /** Looks for new episodes every 3 h while the app is open, first shortly after it starts. Runs for the app's whole life. */
    suspend fun watch() {
        delay(25_000) // after startup work
        while (true) {
            if (System.currentTimeMillis() - load().optLong("checked") >= EVERY_MS) runCatching { check() }
            delay(5 * 60_000)
        }
    }

    internal suspend fun check() {
        val lib = model.library ?: return
        val user = model.user
        val names = mutableListOf<String>()
        Extras.forgetEpisodes()
        for (id in shows().map { it.id }) {
            val f = shows().firstOrNull { it.id == id } ?: continue // unticked meanwhile
            val eps = withContext(Dispatchers.IO) { runCatching { model.episodes(lib, id, f.name, f.year) }.getOrDefault(emptyList()) }
            if (model.user !== user) return // another playlist was opened: the next round is for that one
            if (!follows(id)) continue
            val (now, fresh) = newSince(f, eps)
            val list = alerts()
            save(shows().map { if (it.id == id) now else it }, if (fresh.isEmpty()) list else {
                val code = { e: Episode -> "S${e.season}E${e.number}" }
                val old = list.firstOrNull { it.id == id && !it.read } // not seen yet: one alert per show, counting on
                names += f.name
                (listOf(EpisodeAlert(id, f.name, f.cover, f.year, old?.from ?: code(fresh.first()), code(fresh.last()),
                    (old?.n ?: 0) + fresh.size, System.currentTimeMillis(), false)) + list.filterNot { it.id == id }).take(50)
            })
            delay(500) // one at a time, gently: providers limit how fast they're asked
        }
        save(checked = System.currentTimeMillis())
        if (names.isNotEmpty() && !model.fullscreen) model.error = "New episodes of ${names.take(3).joinToString(", ")}" + if (names.size > 3) " and ${names.size - 3} more" else ""
    }

    private companion object {
        const val KEY = "episode_alerts"
        const val EVERY_MS = 3 * 3_600_000L
    }
}

/** The bell, with how many alerts haven't been seen. */
@Composable
internal fun BellButton(unread: Int, tint: Color = Z.textMuted, onClick: () -> Unit) {
    Box {
        IconAction(if (unread > 0) Icons.Rounded.Notifications else Icons.Rounded.NotificationsNone,
            if (unread > 0) "Notifications, $unread new" else "Notifications", tint = if (unread > 0) Z.text else tint, onClick = onClick)
        if (unread > 0) Box(Modifier.align(Alignment.TopEnd).padding(3.dp).size(17.dp).clip(RoundedCornerShape(50)).background(Z.live),
            contentAlignment = Alignment.Center) {
            Text(if (unread > 9) "9+" else "$unread", color = Color.White, fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp)))
        }
    }
}

/** A show page's "tell me about new episodes" checkbox. */
@Composable
internal fun FollowCheckbox(checked: Boolean, onChange: (Boolean) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.focusRing(shape).clip(shape).toggleable(checked, role = Role.Checkbox, onValueChange = onChange)
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null, colors = CheckboxDefaults.colors(checkedColor = Z.accent, checkmarkColor = Color.White, uncheckedColor = Z.textMuted))
        Text("Notify me of new episodes", color = Z.text, modifier = Modifier.padding(start = 10.dp))
    }
}

/** The bell's list, down the right side over a dimmed page. The remote stays in it; Back or a click outside closes. */
@Composable
internal fun AlertsPanel(model: AppModel) {
    val n = model.newEpisodes
    if (!n.open) return
    model.platform.BackHandler(enabled = true) { n.close() }
    val alerts = remember(model.userVersion, model.user) { n.alerts() }
    val following = remember(model.userVersion, model.user) { n.shows().size }
    val focus = remember { FocusRequester() }
    // Again after Clear all: the button that had the focus is gone.
    LaunchedEffect(alerts.isEmpty()) { delay(50); runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).pointerInput(Unit) { detectTapGestures { n.close() } },
        contentAlignment = Alignment.CenterEnd) {
        Column(Modifier.fillMaxHeight().widthIn(max = 420.dp).fillMaxWidth().background(Z.surface)
            .pointerInput(Unit) { detectTapGestures { } } // a tap between the rows isn't a tap outside
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup().padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Notifications", Modifier.weight(1f).padding(start = 6.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                if (alerts.isNotEmpty()) Text("Clear all", color = Z.textMuted, modifier = Modifier.focusRing(RoundedCornerShape(50))
                    .clip(RoundedCornerShape(50)).clickable { n.clear() }.padding(horizontal = 14.dp, vertical = 8.dp))
                Box(if (alerts.isEmpty()) Modifier.focusRequester(focus) else Modifier) { IconAction(Icons.Rounded.Close, "Close") { n.close() } }
            }
            if (alerts.isEmpty()) {
                Text("No new episodes", Modifier.padding(start = 6.dp, top = 24.dp), fontWeight = FontWeight.SemiBold)
                Text(if (following == 0) "Open a series and tick “Notify me of new episodes” to hear about them here."
                    else "Watching $following series for new episodes.",
                    Modifier.padding(start = 6.dp, top = 6.dp), color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
            } else LazyColumn(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(alerts, key = { it.id }) { a ->
                    val shape = RoundedCornerShape(14.dp)
                    Row((if (a == alerts.first()) Modifier.focusRequester(focus) else Modifier).fillMaxWidth().focusRing(shape, lift = 1.01f)
                        .clip(shape).background(Z.surfaceHigh).clickable { n.openShow(a) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(a.cover, null, Modifier.width(52.dp).height(78.dp).clip(RoundedCornerShape(8.dp)).background(Z.surface), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                            Text(a.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(a.text, color = Z.focus, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 2.dp))
                            Text(ago(System.currentTimeMillis() - a.at), color = Z.textMuted, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp))
                        }
                        if (!a.read) Box(Modifier.size(9.dp).clip(RoundedCornerShape(50)).background(Z.focus))
                    }
                }
            }
        }
    }
}

private fun ago(ms: Long): String {
    val h = ms / 3_600_000
    return when { h < 1 -> "Just now"; h < 24 -> "$h h ago"; h < 48 -> "Yesterday"; else -> "${h / 24} days ago" }
}
