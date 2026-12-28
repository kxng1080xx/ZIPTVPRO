package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Someone in the household. [id] "" = the first one: it keeps the data from before there were profiles. */
data class Profile(val id: String, val name: String, val color: Int)

/**
 * Who's watching: each has their own Continue watching, favorites, lists, reminders, alerts and playback settings (a
 * [com.ziptv.core.UserStore] file each, per playlist). Playlists, recordings and downloads are the household's.
 */
class Profiles(private val dir: File) {
    private val file = File(dir, "profiles.json")
    var list by mutableStateOf(listOf(Profile("", "Me", 0))); private set
    var active by mutableStateOf(""); private set
    /** "Who's watching?" is up: at launch when there's more than one, or from the header. */
    var picking by mutableStateOf(false)

    init {
        runCatching {
            val j = JSONObject(file.readText())
            val a = j.getJSONArray("list")
            list = (0 until a.length()).map { a.getJSONObject(it) }.map { Profile(it.getString("id"), it.getString("name"), it.optInt("color")) }
                .also { require(it.firstOrNull()?.id == "") }
            active = j.optString("active").takeIf { id -> list.any { it.id == id } } ?: ""
        }
        picking = list.size > 1
    }

    val current get() = list.first { it.id == active }
    val several get() = list.size > 1
    /** The first profile: the only one that syncs Continue watching with the paired device (it has one history per device). */
    val main get() = active == ""

    /** Prefix of a profile's data files ("user" = as before profiles). */
    fun prefix(id: String = active) = if (id.isEmpty()) "user" else "user-$id"

    private fun save() = runCatching {
        file.writeText(JSONObject().put("active", active)
            .put("list", JSONArray(list.map { JSONObject().put("id", it.id).put("name", it.name).put("color", it.color) })).toString())
    }

    internal fun activate(id: String) { active = id; save() }

    fun add(name: String): Boolean {
        val n = clean(name) ?: return false
        if (list.size >= MAX || list.any { it.name.equals(n, ignoreCase = true) }) return false
        val id = java.util.UUID.randomUUID().toString().take(8)
        list = list + Profile(id, n, PROFILE_COLORS.indices.firstOrNull { c -> list.none { it.color == c } } ?: (list.size % PROFILE_COLORS.size))
        save()
        return true
    }

    fun rename(id: String, name: String) { val n = clean(name) ?: return; list = list.map { if (it.id == id) it.copy(name = n) else it }; save() }

    /** With everything they had. The first profile stays. Switch away from the active one before. */
    internal fun remove(id: String) {
        if (id.isEmpty() || id == active) return
        list = list.filterNot { it.id == id }
        dir.listFiles { f -> f.name.startsWith("user-$id-") }?.forEach { it.delete() }
        save()
    }

    private fun clean(s: String) = s.filterNot { it.isISOControl() }.trim().take(20).ifEmpty { null }

    companion object {
        const val MAX = 6
        /** Copied to a new profile from the first: how this device and provider play best, not what someone likes. */
        val DEVICE_SETTINGS = listOf("stream_format", "deinterlace", "upscale", "anime4k", "picture", "audio_lang", "cat_sort")
    }
}

/** Dark enough for white initials. */
internal val PROFILE_COLORS = listOf(Color(0xFF2563EB), Color(0xFFBE185D), Color(0xFF047857), Color(0xFFB45309), Color(0xFF7E22CE), Color(0xFF0E7490))

@Composable
internal fun ProfileBadge(p: Profile, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(size / 4)).background(PROFILE_COLORS[p.color.mod(PROFILE_COLORS.size)]), contentAlignment = Alignment.Center) {
        Text(p.name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.45f).sp)
    }
}

/** The header's badge: who's watching now, OK / tap to change. Nothing with one profile. */
@Composable
internal fun ProfileButton(model: AppModel) {
    val p = model.profiles
    if (!p.several) return
    Box(Modifier.focusRing(RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Switch profile") { p.picking = true }.padding(8.dp)) {
        ProfileBadge(p.current, 28.dp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfilePicker(model: AppModel) {
    val p = model.profiles
    if (!p.picking || model.screen != Screen.Main) return
    model.platform.BackHandler(enabled = true) { p.picking = false }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(50); runCatching { focus.requestFocus() } }
    val badge = if (LocalWide.current) 116.dp else 92.dp
    Box(Modifier.fillMaxSize().background(Z.bg).pointerInput(Unit) { detectTapGestures { } }, contentAlignment = Alignment.Center) {
        Column(Modifier.verticalScroll(rememberScrollState()).focusProperties { onExit = { cancelFocusChange() } }.focusGroup().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Who's watching?", style = MaterialTheme.typography.headlineMedium)
            FlowRow(Modifier.padding(top = 32.dp), horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(24.dp)) {
                p.list.forEach { who ->
                    val shape = RoundedCornerShape(16.dp)
                    Column((if (who.id == p.active) Modifier.focusRequester(focus) else Modifier).focusRing(shape).clip(shape)
                        .clickable { model.switchProfile(who.id) }.padding(10.dp).width(badge), horizontalAlignment = Alignment.CenterHorizontally) {
                        ProfileBadge(who, badge)
                        Text(who.name, Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
