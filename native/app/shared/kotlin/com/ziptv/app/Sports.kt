package com.ziptv.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ziptv.core.Channel
import com.ziptv.core.Reminder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** [name] is the short one ("Lakers"), [full] "Los Angeles Lakers", [place] "Los Angeles". */
data class Team(val id: String, val name: String, val full: String, val place: String, val logo: String?, val score: String, val winner: Boolean)

/** [first] is the side named first: the visitors in American sports, else the home side. */
data class Game(val id: String, val league: League, val start: Long, val state: State, val note: String,
                val networks: List<String>, val first: Team, val second: Team) {
    enum class State { Pre, Live, Post }
    val teams get() = listOf(first, second)
    val title get() = if (league.homeFirst) "${first.name} vs ${second.name}" else "${first.name} at ${second.name}"
    /** A Test match, done for the day. */
    val stumps get() = state == State.Live && note.equals("Stumps", ignoreCase = true)
}

/** [sport] and [slug] as ESPN has them. */
data class League(val sport: String, val slug: String, val name: String) {
    val homeFirst get() = sport == "soccer" || sport == "cricket"
    /** What people call it. */
    val sportName get() = when (sport) { "soccer" -> "Football"; "football" -> "American Football"; "hockey" -> "Ice Hockey"; else -> sport.replaceFirstChar { it.uppercase() } }
}

/** A channel showing a game, and how we know: it's named after the game, it's a network carrying it, it's a team's own channel, or it's a cricket channel (nobody lists which one has a match). */
data class Showing(val channel: Channel, val how: How) { enum class How { Event, Network, Team, Cricket } }

/**
 * Game Day: today's games with live scores (ESPN's public scoreboard) and which of the playlist's channels show them.
 * Only league names and dates are sent out; the matching happens here.
 */
class Sports(private val model: AppModel) {
    var games by mutableStateOf<List<Game>>(emptyList()); private set
    var showing by mutableStateOf<Map<String, List<Showing>>>(emptyMap()); private set
    /** The game whose panel is up. */
    var openId by mutableStateOf<String?>(null)
    val open get() = games.firstOrNull { it.id == openId }

    private val lock = Mutex()
    private var loadedAt = 0L
    private var matchedFor: Any? = null
    private val told = mutableSetOf<String>()

    /** Shown at all: needs live channels, and can be turned off in Settings. */
    val on get() = model.userVersion.let { model.user?.setting("game_day") != "0" } && model.library != null && !model.isHiddenTab(Tab.Live)

    fun teams(): Set<String> = model.user?.setting(TEAMS).orEmpty().split(',').filter { it.isNotEmpty() }.toSet()
    fun follows(t: Team) = model.userVersion.let { t.id in teams() }
    fun follow(t: Team) {
        val now = teams()
        model.setSetting(TEAMS, (if (t.id in now) now - t.id else now + t.id).joinToString(","))
        games = order(games, teams(), System.currentTimeMillis() / 1000)
    }

    /** Brings the games up to date: the whole schedule every 20 min, in between only leagues with a game on. */
    suspend fun refresh() = lock.withLock {
        if (!on) return@withLock
        val now = System.currentTimeMillis()
        val all = now - loadedAt > 20 * 60_000
        val due = if (all) LEAGUES else games.filter { it.state == Game.State.Live || (it.state == Game.State.Pre && it.start * 1000 <= now) }.map { feed(it.league) }.distinct()
        if (due.isNotEmpty()) {
            val got = withContext(Dispatchers.IO) {
                val limit = Semaphore(4)
                coroutineScope { due.map { l -> async { limit.withPermit { l to runCatching { parse(l, get(l, now)) }.getOrNull() } } }.awaitAll() }
            }.filter { it.second != null }.toMap()
            if (all && got.isNotEmpty()) loadedAt = now
            val fresh = games.filterNot { feed(it.league) in got } + got.values.flatMap { it!! }
            games = order(fresh, teams(), now / 1000)
        }
        val lib = model.library ?: return@withLock
        val key = listOf(lib, model.catalogVersion, model.active?.id, games.map { it.id }.toSet(), now / 86_400_000)
        if (key != matchedFor) {
            val list = games
            val hidden = model.active?.hiddenCategories.orEmpty().toSet()
            showing = withContext(Dispatchers.Default) {
                val cats = lib.categories(com.ziptv.core.ContentKind.LIVE).associate { it.id to it.name }
                Matcher(list).match(lib.channels(null).filterNot { it.categoryId in hidden }) { cats[it.categoryId].orEmpty() }
            }
            matchedFor = key
        }
    }

    /** Keeps up while the app is open for people who follow a team, and says when their game starts. */
    suspend fun watch() {
        delay(30_000) // after startup work
        while (true) {
            if (on && teams().isNotEmpty()) { runCatching { refresh() }; announce() }
            delay(60_000)
        }
    }

    private fun announce() {
        val now = System.currentTimeMillis() / 1000
        val mine = teams()
        val g = games.firstOrNull { it.id !in told && it.state != Game.State.Post && now - it.start in 0..900 && it.teams.any { t -> t.id in mine } } ?: return
        told += g.id
        val best = showing[g.id]?.firstOrNull()?.channel ?: return
        if (showing[g.id].orEmpty().any { it.channel.streamId == model.nowPlaying?.streamId }) return // watching it already
        if (model.dueReminder == null) model.dueReminder = Reminder(best.streamId, best.name, g.title, g.start)
    }

    fun reminded(g: Game) = model.userVersion.let { model.user?.reminders()?.firstOrNull { r -> r.start == g.start && r.title == g.title } }
    fun toggleReminder(g: Game) {
        reminded(g)?.let { model.removeReminder(it); return }
        val ch = showing[g.id]?.firstOrNull()?.channel ?: return
        model.addReminder(Reminder(ch.streamId, ch.name, g.title, g.start))
    }

    fun play(g: Game, s: Showing) {
        openId = null
        model.playChannel(s.channel, showing[g.id].orEmpty().map { it.channel }, full = true) // up/down goes through the game's channels
    }

    private fun get(l: League, now: Long): String {
        val day = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = TimeZone.getTimeZone("America/New_York") } // ESPN's days
        // Cricket comes as one list of everything on now and next, and takes no dates.
        val query = if (l == CRICKET) "" else "&league=${l.slug}&dates=" + day.format(Date(now - 6 * 3_600_000)) + "-" + day.format(Date(now + 24 * 3_600_000))
        val c = URL("https://site.web.api.espn.com/apis/v2/scoreboard/header?sport=${l.sport}&region=us&lang=en$query").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("Accept-Encoding", "gzip")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val s = if (c.contentEncoding == "gzip") java.util.zip.GZIPInputStream(c.inputStream) else c.inputStream
            return s.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    internal companion object {
        private const val TEAMS = "game_teams"
        val CRICKET = League("cricket", "", "Cricket")
        /** What gets fetched, in the order sports are listed. */
        val LEAGUES = listOf(
            League("soccer", "eng.1", "Premier League"), League("soccer", "uefa.champions", "Champions League"), League("soccer", "esp.1", "LaLiga"),
            League("soccer", "ita.1", "Serie A"), League("soccer", "ger.1", "Bundesliga"), League("soccer", "fra.1", "Ligue 1"),
            League("soccer", "uefa.europa", "Europa League"), League("soccer", "usa.1", "MLS"), League("soccer", "mex.1", "Liga MX"),
            CRICKET, League("football", "nfl", "NFL"), League("basketball", "nba", "NBA"), League("hockey", "nhl", "NHL"), League("baseball", "mlb", "MLB"),
            League("football", "college-football", "NCAA American Football"), League("basketball", "mens-college-basketball", "NCAA Basketball"), League("basketball", "wnba", "WNBA"),
        )

        private val YEAR = Regex("""\s+20\d\d(?:/\d\d)?$""")
        private fun feed(l: League) = if (l.sport == "cricket") CRICKET else l

        /** Cricket worth listing besides internationals: the feed has every club and school cup too. */
        private val BIG_CRICKET = Regex("""indian premier league|caribbean premier|pakistan super|bangladesh premier|lanka premier|big bash|the hundred|sa20|ilt20|international league t20|major league cricket|t20 blast|super smash|women's premier league|world cup|world test|champions trophy|asia cup""", RegexOption.IGNORE_CASE)

        /** What's on first, then followed teams, then what starts next, then today's results. */
        fun order(all: List<Game>, teams: Set<String>, now: Long): List<Game> = all.distinctBy { it.id }
            .filter { when (it.state) { Game.State.Live -> true; Game.State.Pre -> it.start in now - 6 * 3600..now + 30 * 3600; Game.State.Post -> it.start > now - 10 * 3600 } }
            .sortedWith(compareBy<Game> { g -> if (g.state == Game.State.Post) 2 else if (g.teams.any { it.id in teams }) 0 else 1 }
                .thenBy { if (it.state == Game.State.Live && !it.stumps) 0 else 1 }
                .thenBy { if (it.state == Game.State.Post) -it.start else it.start }
                .thenBy { LEAGUES.indexOf(feed(it.league)) })

        fun parse(l: League, text: String): List<Game> {
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            val leagues = JSONObject(text).optJSONArray("sports")?.optJSONObject(0)?.optJSONArray("leagues") ?: return emptyList()
            return (0 until leagues.length()).map(leagues::getJSONObject).flatMap { j ->
                val one = if (l == CRICKET) League(l.sport, j.optString("slug"), j.optString("name").replace(YEAR, "")) else l
                val events = j.optJSONArray("events")
                (0 until (events?.length() ?: 0)).mapNotNull { runCatching { game(one, events!!.getJSONObject(it), iso) }.getOrNull() }
            }
        }

        private fun game(l: League, e: JSONObject, iso: SimpleDateFormat): Game? {
            val cricket = l.sport == "cricket"
            val sides = e.getJSONArray("competitors").let { a -> (0 until a.length()).map(a::getJSONObject) }
            fun side(which: String) = sides.first { it.optString("homeAway") == which }.let { t ->
                // Football clubs play in several leagues and cricket's "name" is the abbreviation.
                Team("${if (l.homeFirst) l.sport else l.slug}:${t.getString("id")}", if (cricket) t.getString("displayName") else t.optString("name").ifEmpty { t.getString("displayName") },
                    t.getString("displayName"), if (cricket) t.optString("abbreviation") else t.optString("location"),
                    t.optString("logoDark").ifEmpty { t.optString("logo") }.ifEmpty { null }, t.optString("score"), t.optBoolean("winner"))
            }
            val home = side("home"); val away = side("away")
            if (cricket && !BIG_CRICKET.containsMatchIn(l.name) && sides.any { it.getString("displayName").removeSuffix(" Women") != it.optString("location") }) return null
            val state = when (e.optString("status")) { "in" -> Game.State.Live; "post" -> Game.State.Post; else -> Game.State.Pre }
            val names = e.optJSONArray("broadcasts")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("name") } }.orEmpty()
            val note = if (cricket) e.optString("summary") else e.optJSONObject("fullStatus")?.optJSONObject("type")?.optString("shortDetail").orEmpty().ifEmpty { e.optString("summary") }
            return Game(e.getString("id"), l, iso.parse(e.getString("date"))!!.time / 1000, state, note, names,
                if (l.homeFirst) home else away, if (l.homeFirst) away else home)
        }
    }
}

/** Finds the channels showing [games] by name. One pass over the playlist: some have 50,000 channels. */
internal class Matcher(games: List<Game>) {
    private class Side(val game: Game, val n: Int, val words: String)

    /** Ways to write each team, by their first word. */
    private val sides = HashMap<String, MutableList<Side>>()
    private val networks = HashMap<String, MutableList<Game>>()
    private val cricket = games.filter { it.league.sport == "cricket" }
    private val now = System.currentTimeMillis() / 1000

    init {
        for (g in games) {
            g.teams.forEachIndexed { n, t -> spellings(g.league, t).forEach { w -> sides.getOrPut(w.substringBefore(' ')) { mutableListOf() } += Side(g, n, w) } }
            for (name in g.networks) if (!name.contains("radio", ignoreCase = true)) networks.getOrPut(key(norm(name))) { mutableListOf() } += g
        }
        STREAMS.forEach(networks::remove)
    }

    fun match(channels: List<Channel>, category: (Channel) -> String): Map<String, List<Showing>> {
        val out = HashMap<String, MutableList<Pair<Int, Showing>>>()
        fun add(g: Game, c: Channel, how: Showing.How, rank: Int) { out.getOrPut(g.id) { mutableListOf() } += (how.ordinal * 100 + rank) to Showing(c, how) }
        for (c in channels) {
            if (c.rawName.startsWith("##")) continue // a heading, not a channel
            val name = norm(GRADE.replace(c.rawName, " "))
            if (name.isEmpty()) continue
            val quality by lazy(LazyThreadSafetyMode.NONE) { when (qualityBadge(c.rawName)) { "FHD" -> 0; "HD" -> 1; null -> 2; else -> 3 } }

            // Named after the game, or after one of its teams.
            val words = name.split(' ')
            val hits = words.toSet().flatMap { sides[it].orEmpty() }.filter { " ${it.words} " in " $name " }
            if (hits.isNotEmpty()) {
                val versus = VERSUS.containsMatchIn(c.rawName)
                val about by lazy { words.toSet() + norm(category(c)).split(' ') }
                for ((g, found) in hits.groupBy { it.game }) {
                    if (!sameCompetition(g.league, about)) continue
                    if (found.map { it.n }.toSet().size == 2) {
                        val day = date(c.rawName, if (g.state == Game.State.Live) maxOf(g.start, now) else g.start) // a Test lasts five days
                        if (day == false || OVER.containsMatchIn(c.rawName)) continue
                        add(g, c, Showing.How.Event, quality + if (day == true) 0 else 10)
                    } else if (!versus && g.league.slug in PRO && "24 7" !in name) {
                        val full = norm(g.teams[found.first().n].full)
                        if (words.size - full.split(' ').size <= 3 && " $full " in " $name ") add(g, c, Showing.How.Team, quality)
                    }
                }
            }

            if (cricket.isNotEmpty() && CRICKET_TV.containsMatchIn(name) && !NOT_TV.containsMatchIn(name)) {
                val rank = if ("willow" !in name) 20 else if (EXTRA.containsMatchIn(name)) 4 else 0
                for (g in cricket) add(g, c, Showing.How.Cricket, rank + quality)
                continue
            }

            // A network carrying it.
            val keys = setOf(key(name), key(norm(c.name)), key(name.removePrefix("usa ").removePrefix("us ")), key(name.removeSuffix(" usa").removeSuffix(" us")))
            val on = keys.flatMap { networks[it].orEmpty() }.distinctBy { it.id }
            if (on.isEmpty() || FOREIGN.containsMatchIn(c.rawName)) continue
            val us = US.containsMatchIn(c.rawName) || US.containsMatchIn(category(c))
            for (g in on) add(g, c, Showing.How.Network, quality + if (us) 0 else ABROAD)
        }
        return out.mapValues { (_, l) -> l.filter { (rank, s) -> s.how != Showing.How.Network || rank % 100 < ABROAD || l.none { it.second.how == Showing.How.Network && it.first % 100 < ABROAD } }
            .sortedBy { it.first }.map { it.second }.distinctBy { it.channel.streamId }.let { all ->
            Showing.How.entries.flatMap { h -> all.filter { it.how == h }.take(if (h == Showing.How.Event) 8 else 4) }
        } }
    }

    companion object {
        private val PRO = setOf("nfl", "nba", "nhl", "mlb", "wnba")
        /** Services with a numbered channel per event: the bare name says nothing about which game it is. */
        private val CRICKET_TV = Regex("""\bwillow\b|\b(?:sky|sky sports?|supersport|ssp?|fox|ten|atn|astro|star sports?|s sports) cricket\b""")
        private val NOT_TV = Regex("""\b24 7\b|\bradio\b|\bsprings\b|\bvs?\b""")
        private val EXTRA = Regex("""\be?xtra\b""")
        private val CRICKET_WORDS = setOf("cricket", "willow", "t20", "t20i", "odi", "ipl", "bbl", "wbbl", "psl", "cpl", "sa20", "ilt20", "bpl", "lpl", "mlc", "wpl", "ashes")
        private val STREAMS = listOf("espn+", "peacock", "netflix", "primevideo", "paramount+", "nbaleaguepass", "appletv", "appletv+", "mlbtv", "")
        private val QUALITY = setOf("hd", "fhd", "uhd", "shd", "sd", "4k", "8k", "hevc", "h264", "h265", "raw", "backup", "vip", "60fps", "50fps", "1080p", "720p", "east", "feed", "tv")
        private val VERSUS = Regex("""\s(?:vs?\.?|@|at)\s""", RegexOption.IGNORE_CASE)
        private val US = Regex("""(?<![A-Za-z])(?:USA?|United States)(?![A-Za-z])""")
        /** Rank of a network channel not marked as American: used only when none is (the networks named are the US ones). */
        private const val ABROAD = 10
        private val GRADE = Regex("""\([A-Z]\)""")
        private val OVER = Regex("""^\s*End(?:ed)?\s*\|""", RegexOption.IGNORE_CASE)
        private val FOREIGN = Regex("""^\W*(?:(?:UK|CA|AU|NZ|MX|BR|AR|CL|PE|PH|IE|ZA|DE|FR|ES|IT|PT|NL|TR|PL|RO)\b|(?!US|TV)[A-Z]{2}\s*[:|\])]|(?:ARG|LAT|CAR|MEX|CAN)\s*[:|\])])|\|\s*(?:CA|UK|MX)\s*$""")
        private val LEAGUE_WORDS = mapOf("nfl" to "nfl", "nba" to "nba", "nhl" to "nhl", "mlb" to "mlb", "wnba" to "wnba", "mls" to "usa.1",
            "ncaaf" to "college-football", "ncaab" to "mens-college-basketball")
        private val WOMEN = setOf("women", "womens", "ncaaw", "wbbl", "wpl")
        private val OTHERS = setOf("volleyball", "wrestling", "softball", "lacrosse", "gymnastics", "u13", "u15", "u17", "u18", "u19", "u20", "u21", "u23", "gleague", "league2k")
        private val ALIASES = mapOf("manchester united" to listOf("man united", "man utd"), "manchester city" to listOf("man city"), "tottenham hotspur" to listOf("tottenham", "spurs"),
            "wolverhampton wanderers" to listOf("wolves", "wolverhampton"), "nottingham forest" to listOf("nottm forest"), "paris saint germain" to listOf("psg", "paris sg"),
            "brighton hove albion" to listOf("brighton"), "bayern munich" to listOf("bayern", "bayern munchen"), "internazionale" to listOf("inter", "inter milan"),
            "west ham united" to listOf("west ham"), "newcastle united" to listOf("newcastle"), "philadelphia 76ers" to listOf("sixers"))
        private val ACCENTS = Regex("""\p{Mn}+""")
        private val OTHER = Regex("[^a-z0-9+]+")

        /** "NBA: HOUSTON ROCKETS ᴴᴰ" -> "nba houston rockets". */
        fun norm(s: String): String {
            val plain = if (s.all { it.code < 128 }) s else ACCENTS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "")
            return OTHER.replace(plain.lowercase(Locale.ROOT).replace("&", " "), " ").trim()
        }

        /** Without quality words and spaces, to compare network names. */
        private fun key(norm: String) = norm.split(' ').filterNot { it in QUALITY }.joinToString("")

        private fun spellings(l: League, t: Team): Set<String> {
            val full = norm(t.full)
            val all = listOf(full, norm(t.name)) + ALIASES[full].orEmpty() + if (l.slug in PRO) emptyList() else listOf(norm(t.place), full.removeSuffix(" fc").removePrefix("fc ").removePrefix("afc "))
            return all.filter { it.length >= if (l.sport == "cricket") 2 else 3 }.toSet()
        }

        /** Not another sport's or league's game between sides of the same name. */
        private fun sameCompetition(l: League, words: Set<String>): Boolean {
            // Countries play each other at everything, and cricket sides go by "SA" and "NZ": the name has to say it's cricket.
            if ((l.sport == "cricket") != words.any { it in CRICKET_WORDS }) return false
            if (words.any { it in WOMEN } != (l.slug == "wnba" || l.name.contains("women", ignoreCase = true)) && l.slug != "wnba") return false
            if (words.any { it in OTHERS } || ("g" in words && "league" in words && l.slug == "nba")) return false
            val named = words.mapNotNull { LEAGUE_WORDS[it] }
            return named.isEmpty() || l.slug in named
        }

        private val ISO = Regex("""(20\d\d)-(\d\d)-(\d\d)""")
        private val DMY = Regex("""(?<![\d-])(\d\d)-(\d\d)(?:-20\d\d)?(?=\s+\d|\s*[|)]|$)""")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val NAMED = Regex("""\b(?:(\d{1,2})(?:st|nd|rd|th)?\s+)?(${MONTHS.joinToString("|")})[a-z]*\.?(?:\s+(\d{1,2})(?!\d|:))?""", RegexOption.IGNORE_CASE)

        /** Whether the date in a channel's name is the game's ([start], give or take a time zone); null = it has none. */
        fun date(name: String, start: Long): Boolean? {
            val days = ISO.findAll(name).map { it.groupValues[3].toInt() to it.groupValues[2].toInt() }.toList().ifEmpty {
                DMY.findAll(name).flatMap { m -> val (a, b) = m.destructured; listOf(a.toInt() to b.toInt(), b.toInt() to a.toInt()) }.toList()
            }.ifEmpty {
                NAMED.findAll(name).mapNotNull { m -> (m.groupValues[1].ifEmpty { m.groupValues[3] }).toIntOrNull()?.let { it to MONTHS.indexOf(m.groupValues[2].lowercase()) + 1 } }.toList()
            }.filter { it.first in 1..31 && it.second in 1..12 }
            if (days.isEmpty()) return null
            val near = (-1..1).map { d -> Calendar.getInstance(TimeZone.getTimeZone("UTC")).run { timeInMillis = start * 1000; add(Calendar.DAY_OF_MONTH, d); get(Calendar.DAY_OF_MONTH) to get(Calendar.MONTH) + 1 } }
            return days.any { it in near }
        }
    }
}
