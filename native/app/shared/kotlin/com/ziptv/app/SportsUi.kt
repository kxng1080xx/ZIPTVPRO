package com.ziptv.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.util.Calendar

/** Home: what's on now and next. */
@Composable
internal fun GameDayRow(model: AppModel, onAll: () -> Unit) {
    val all = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { RowTitle("Game Day") }
        Text("See all", Modifier.focusRequester(all).focusRing(RoundedCornerShape(50)).clip(RoundedCornerShape(50)).clickable(onClick = onAll)
            .padding(horizontal = 14.dp, vertical = 8.dp), color = Z.focus, style = MaterialTheme.typography.titleMedium)
    }
    ScrollRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(model.sports.games.take(20), key = { it.id }) { g -> GameCard(model, g, Modifier.animateItem().width(250.dp).focusProperties { up = all }) }
    }
}

/** Every game, by sport. */
@Composable
internal fun GameDayScreen(model: AppModel, onBack: () -> Unit) {
    val s = model.sports
    val first = remember { FocusRequester() }
    if (LocalDevice.current == DeviceClass.Tv) LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    val wide = LocalWide.current
    val side = if (wide) 20.dp else 12.dp
    var sport by rememberSaveable { mutableStateOf("") }
    val mine = model.userVersion.let { s.teams() }
    val sports = Sports.LEAGUES.map { it.sportName }.distinct().filter { n -> s.games.any { it.league.sportName == n } }
    val shown = when (sport) {
        "" -> s.games
        MINE -> s.games.filter { g -> g.teams.any { it.id in mine } }
        else -> s.games.filter { it.league.sportName == sport }
    }
    LazyVerticalGrid(GridCells.Adaptive(250.dp), Modifier.fillMaxSize().padding(top = LocalTopInset.current),
        contentPadding = PaddingValues(side), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.focusRequester(first)) { IconAction(Icons.AutoMirrored.Rounded.ArrowBack, "Back", onClick = onBack) }
                RowTitle("Game Day")
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.bleed(side)) {
                ScrollRow(contentPadding = PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Chip("All", sport == "") { sport = "" } }
                    if (mine.isNotEmpty()) item { Chip("My teams", sport == MINE) { sport = MINE } }
                    items(sports, key = { it }) { n -> Chip(n, sport == n) { sport = n } }
                }
            }
        }
        if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("No games today", Modifier.padding(vertical = 24.dp), color = Z.textMuted) }
        items(shown, key = { it.id }) { g -> GameCard(model, g, Modifier.animateItem()) }
    }
}

private const val MINE = "mine"

@Composable
private fun GameCard(model: AppModel, g: Game, modifier: Modifier) {
    val shape = RoundedCornerShape(12.dp)
    val on = model.sports.showing[g.id]?.firstOrNull()
    Column(modifier.focusRing(shape).clip(shape).background(Z.surfaceHigh).clickable { model.sports.openId = g.id }.padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(g.league.name, Modifier.weight(1f), color = Z.textMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            GameStatus(g)
        }
        g.teams.forEach { TeamLine(it, g, starred = model.sports.follows(it)) }
        // Nothing found for any game (or not looked yet): no use saying so on every card.
        if (model.sports.showing.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (on != null) Icon(Icons.Rounded.LiveTv, null, Modifier.size(14.dp), tint = Z.focus)
            Text(if (on == null) "Not on your channels" else if (on.how == Showing.How.Cricket) "Cricket channels" else on.channel.name, color = Z.textMuted, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun GameStatus(g: Game) = Text(
    when (g.state) { Game.State.Live -> g.note.ifEmpty { "Live" }; Game.State.Pre -> gameTime(g.start); Game.State.Post -> g.note.ifEmpty { "Final" } },
    Modifier.widthIn(max = 150.dp), color = if (g.state == Game.State.Live && !g.stumps) Z.live else Z.textMuted, fontWeight = if (g.state == Game.State.Live && !g.stumps) FontWeight.Bold else null,
    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** "8:15 PM", "Tomorrow 1:00 PM". */
private fun gameTime(start: Long): String {
    fun day(ms: Long) = Calendar.getInstance().run { timeInMillis = ms; get(Calendar.DAY_OF_YEAR) }
    return if (day(start * 1000) == day(System.currentTimeMillis())) clock(start) else "Tomorrow ${clock(start)}"
}

@Composable
private fun TeamLine(t: Team, g: Game, starred: Boolean) {
    val lost = g.state == Game.State.Post && !t.winner && g.teams.any { it.winner }
    Row(verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(t.logo, null, Modifier.size(26.dp))
        Row(Modifier.padding(start = 10.dp).weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(t.name, Modifier.weight(1f, fill = false), color = if (lost) Z.textMuted else Z.text, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (starred) Icon(Icons.Rounded.Star, "Followed", Modifier.padding(start = 6.dp).size(14.dp), tint = Z.gold)
        }
        if (g.state != Game.State.Pre) Text(t.score, Modifier.padding(start = 8.dp), color = if (lost) Z.textMuted else Z.text, fontWeight = FontWeight.Bold,
            maxLines = 1,
            style = (if (t.score.length > 4) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium).copy(fontFeatureSettings = "tnum"))
    }
}

/** One game: the score, stars to follow its teams, and the channels showing it. The remote stays in it; Back or a click outside closes. */
@Composable
internal fun GamePanel(model: AppModel) {
    val s = model.sports
    val g = s.open ?: return
    model.platform.BackHandler(enabled = true) { s.openId = null }
    val list = s.showing[g.id].orEmpty()
    val focus = remember { FocusRequester() }
    LaunchedEffect(g.id) { delay(50); runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)).pointerInput(Unit) { detectTapGestures { s.openId = null } }, contentAlignment = Alignment.CenterEnd) {
        LazyColumn(Modifier.fillMaxHeight().widthIn(max = 420.dp).fillMaxWidth().background(Z.surface).pointerInput(Unit) { detectTapGestures { } }
            .focusProperties { onExit = { cancelFocusChange() } }.focusGroup(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(start = 6.dp)) {
                        Text(g.league.name, style = MaterialTheme.typography.titleLarge)
                        GameStatus(g)
                    }
                    Box(if (list.isEmpty()) Modifier.focusRequester(focus) else Modifier) { IconAction(Icons.Rounded.Close, "Close") { s.openId = null } }
                }
            }
            items(g.teams, key = { it.id }) { t ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 6.dp)) {
                    Box(Modifier.weight(1f)) { TeamLine(t.copy(name = t.full), g, starred = false) }
                    val on = s.follows(t)
                    IconAction(if (on) Icons.Rounded.Star else Icons.Rounded.StarBorder, if (on) "Unfollow ${t.name}" else "Follow ${t.name}", if (on) Z.gold else Z.textMuted) { s.follow(t) }
                }
            }
            if (g.state == Game.State.Pre && list.isNotEmpty()) item {
                val set = s.reminded(g) != null
                PanelRow(Modifier, { s.toggleReminder(g) }) {
                    Icon(if (set) Icons.Rounded.NotificationsActive else Icons.Rounded.NotificationsNone, null, tint = if (set) Z.focus else Z.textMuted)
                    Text(if (set) "Reminder set" else "Remind me", Modifier.padding(start = 12.dp), fontWeight = FontWeight.SemiBold)
                }
            }
            item {
                Text(if (list.isNotEmpty()) "Watch on" else "Not on your channels", Modifier.padding(start = 6.dp, top = 12.dp), fontWeight = FontWeight.SemiBold)
                if (list.isEmpty() && g.networks.isNotEmpty()) Text("It's on ${g.networks.joinToString(", ")}", Modifier.padding(start = 6.dp, top = 4.dp), color = Z.textMuted, style = MaterialTheme.typography.bodyMedium)
            }
            items(list, key = { it.channel.streamId }) { c ->
                PanelRow(if (c == list.first()) Modifier.focusRequester(focus) else Modifier, { s.play(g, c) }) {
                    Box(Modifier.width(52.dp).padding(2.dp), contentAlignment = Alignment.Center) { ChannelLogo(c.channel.logo, Modifier.size(width = 48.dp, height = 32.dp), c.channel.altLogo) }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        Text(c.channel.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(when (c.how) { Showing.How.Event -> "This game"; Showing.How.Network -> "TV network"; Showing.How.Team -> "Team channel"; Showing.How.Cricket -> "May have this match" }, color = Z.textMuted, style = MaterialTheme.typography.labelMedium)
                    }
                    qualityBadge(c.channel.rawName)?.let { Text(it, color = Z.textMuted, style = MaterialTheme.typography.labelMedium) }
                }
            }
        }
    }
}

@Composable
private fun PanelRow(modifier: Modifier, onClick: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.fillMaxWidth().focusRing(shape, lift = 1.01f).clip(shape).background(Z.surfaceHigh).clickable(onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}
