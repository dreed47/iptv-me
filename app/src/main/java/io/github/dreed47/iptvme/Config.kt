package io.github.dreed47.iptvme

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** How much video to hold ready. More rides out longer provider drops. */
enum class Preset(val label: String, val hint: String) {
    FAST("Fast", "Starts quickly. May stop more."),
    BALANCED("Balanced", "Starts quickly, then fills up while playing."),
    SMOOTH("Smooth", "Longest wait. Fewest stops. Best for big games."),
}

/** What Auto does on a channel that kept stopping. [feed] 0 is the channel's own feed, 1 and 2 are others to try first. */
data class Auto(val preset: Preset, val feed: Int)

/** How well a channel played lately. The settings server makes the words. */
data class Grade(val level: Level, val reason: String = "", val tip: String? = null) {
    enum class Level(val label: String) { GOOD("Good"), FAIR("Fair"), POOR("Poor"), NONE("") }

    val line get() = if (level == Level.NONE) "Not enough viewing yet for a grade." else listOfNotNull("${level.label}: $reason.", tip).joinToString(" ")
}

/** Something to play. [path] is relative to IPTV Manager, or a whole address for an antenna channel. */
data class Channel(
    val number: String, val name: String, val path: String, val preset: Preset? = null,
    val key: String = number,          // what the settings server calls it: "171", or "ant:8.1" for the antenna
    val antenna: Boolean = false,
    val image: String? = null,
    val network: String? = null,
    val favorite: Boolean = false,
    val place: Int = 0,                    // where a favorite stands among the favorites
    val tag: String? = null,               // which copy a found or added channel is: "US 4K"
    val auto: Auto? = null,                // what the settings server learned, for a channel that kept stopping
    val grade: Grade? = null,              // null from a settings server before 0.59
) {
    /** True for a channel from outside the house list. A viewer has it only while it is a favorite. */
    val added get() = key.startsWith("feed:")

    val label get() = if (number.isEmpty()) name else "$number  $name"

    /** What to show when there is no picture: "NBC", or the first letter of the name. */
    val badge get() = network ?: name.take(1).uppercase()

    /** The antenna arrives without provider drops, so it needs no big cushion and starts fast. */
    fun preset(settings: Settings): Preset = 
        preset ?: if (antenna) Preset.FAST else auto?.preset ?: settings.defaultPreset

    /** A picture mode that somebody chose plays the channel's own feed. */
    val feed get() = if (preset != null || antenna) 0 else auto?.feed ?: 0

    fun url(managerUrl: String, cushion: Int): String =
        if (antenna) path else "$managerUrl$path?cushion=$cushion" + if (feed > 0) "&backup=$feed" else ""
}

data class Settings(
    val defaultPreset: Preset = Preset.BALANCED,
    val seconds: Map<Preset, Int> = mapOf(Preset.FAST to 3, Preset.BALANCED to 15, Preset.SMOOTH to 30),
    val quickStart: Boolean = true,
    val quickStartSeconds: Int = 3,
    val catchUpSpeed: Float = 0.95f,
    val retrySeconds: Int = 1,
    val language: String = "en",
    val screensaver: Boolean = true,       // library pictures after five minutes without a button press
    val kidsYouTube: Boolean = false,      // a button to the YouTube app on the kids' Home
) {
    /** Seconds to have ready before the first picture. Smooth always waits for its full cushion. */
    fun startSeconds(preset: Preset): Int {
        val full = seconds.getValue(preset)
        return if (quickStart && preset != Preset.SMOOTH) minOf(quickStartSeconds, full) else full
    }
}

/** What the settings server says. The TV keeps the last copy, so it works when that server is down. */
data class Config(
    val managerUrl: String, val settings: Settings, val channels: List<Channel>,
    val antenna: List<Channel> = emptyList(),
    val sports: List<Sport> = listOf(NFL),
    /** True when the settings server can look up who is in a movie or series. */
    val cast: Boolean = false,
    val like: Boolean = false,
    /** The same for the show on a live channel. */
    val liveCast: Boolean = false,
    /** True when the settings server wants to hear what plays, for the page on the phone. */
    val playing: Boolean = false,
    val textScale: Float = 1f,
    /** True in a home that tries new versions before they are official. */
    val beta: Boolean = false,
    /** The codes of the house's favorite teams, by sport. */
    val teams: Map<String, List<String>> = emptyMap(),
    /** What Home still explains. A settings server from before this has none. */
    val helps: List<Help> = emptyList(),
    /** The version of the settings server. */
    val version: String = NEEDS_SERVER,
    /** False when the settings server has no address for IPTV Manager, or gets no answer there. */
    val managerOk: Boolean = true,
) {
    val all get() = antenna + channels

    /** The list a channel belongs to, for channel up and down. */
    fun listOf(c: Channel) = if (c.antenna) antenna else channels

    fun withTeam(sport: Sport, team: String, on: Boolean): Config {
        val others = teams[sport.key].orEmpty() - team
        return copy(teams = teams + (sport.key to if (on) others + team else others))
    }

    fun withPreset(key: String, p: Preset?): Config {
        fun List<Channel>.set() = map { if (it.key == key) it.copy(preset = p) else it }
        return copy(channels = channels.set(), antenna = antenna.set())
    }

    /** All favorites, in the viewer's order. */
    val favorites get() = all.filter { it.favorite }.sortedBy { it.place }

    /** A new favorite goes to the end. A channel from outside the house list comes and goes with its star. */
    fun withFavorite(c: Channel, on: Boolean): Config {
        if (c.added && !on) return copy(channels = channels.filter { it.key != c.key })
        val place = if (on) (favorites.lastOrNull()?.place ?: -1) + 1 else 0
        if (c.added && all.none { it.key == c.key }) return copy(channels = channels + c.copy(favorite = true, place = place))
        fun List<Channel>.set() = map { if (it.key == c.key && it.favorite != on) it.copy(favorite = on, place = place) else it }
        return copy(channels = channels.set(), antenna = antenna.set())
    }

    /** Puts these favorites in this order. Favorites that aren't named stay where they are, as on the settings server. */
    fun withFavoriteOrder(keys: List<String>): Config {
        val old = favorites.map { it.key }
        val named = keys.distinct().filter { it in old }
        val next = named.iterator()
        val place = old.map { if (it in named) next.next() else it }.withIndex().associate { (i, key) -> key to i }
        fun List<Channel>.set() = map { c -> place[c.key]?.let { c.copy(place = it) } ?: c }
        return copy(channels = channels.set(), antenna = antenna.set())
    }
}

/** Favorites at the top in the viewer's order, then the others in the order they came. */
fun List<Channel>.favoritesFirst() = sortedWith(compareBy({ !it.favorite }, { it.place }))

/** A sport in the Games menu. The settings server knows it by its [key]. */
data class Sport(val key: String, val name: String)

data class Team(val code: String, val name: String)

/** What a block on Home can explain, by its name on the settings server. */
enum class Help(val key: String) { WATCHLIST("watchlist"), STREAMING("streaming"), TEAMS("teams") }

/** The teams of one sport by name, from the list of every sport. */
fun parseTeams(json: String, sport: Sport): List<Team> {
    val teams = JSONObject(json).optJSONObject(sport.key)?.optJSONObject("teams") ?: return emptyList()
    return teams.keys().asSequence().map { Team(it, teams.getString(it)) }.sortedBy { it.name }.toList()
}

val NFL = Sport("nfl", "NFL")

data class GameOption(val label: String, val path: String, val otherGame: Boolean)

data class Game(
    val id: String, val title: String, val start: Instant, val live: Boolean, val mine: Boolean,
    val networks: String, val options: List<GameOption>, val antenna: List<Channel> = emptyList(),
    val antennaOther: Boolean = false,
    /** Both teams with their place, such as "Pittsburgh Steelers". Empty from an older settings server. */
    val teams: List<String> = emptyList(),
) {
    val playable get() = options.isNotEmpty() || antenna.isNotEmpty()
}

/** [idle] is the names of the favorite teams with no game today. */
data class Games(val games: List<Game>, val problem: String?, val idle: List<String> = emptyList())

private fun preset(name: String?) = Preset.entries.find { it.name == name }

internal fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

/** Android's optString turns a JSON null into the word "null". */
internal fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key)

/** How much larger this person wants the text. */
fun textScale(size: String) = when (size) {
    "large" -> 1.15f
    "xlarge" -> 1.3f
    else -> 1f
}

fun parseConfig(json: String): Config {
    val o = JSONObject(json)
    val s = o.getJSONObject("settings")
    val d = Settings()
    val config = Config(
        managerUrl = o.getString("manager_url").trimEnd('/'),
        version = o.optString("version", "0.17"),       // the last one that didn't tell
        beta = o.optBoolean("beta"),
        settings = Settings(
            defaultPreset = preset(s.optString("default_preset")) ?: d.defaultPreset,
            seconds = d.seconds.mapValues { (p, old) -> s.optInt("${p.name.lowercase()}_seconds", old) },
            quickStart = s.optBoolean("quick_start", d.quickStart),
            quickStartSeconds = s.optInt("quick_start_seconds", d.quickStartSeconds),
            catchUpSpeed = s.optDouble("catch_up_speed", d.catchUpSpeed.toDouble()).toFloat(),
            retrySeconds = s.optInt("retry_seconds", d.retrySeconds),
            language = s.optString("language", d.language),
            screensaver = s.optBoolean("screensaver", d.screensaver),
            kidsYouTube = s.optBoolean("kids_youtube", d.kidsYouTube),
        ),
        channels = channels(o),
        antenna = antennaChannels(o),
        // A settings server from before other sports leaves the list out.
        sports = o.optJSONArray("sports")?.objects()?.map { Sport(it.getString("key"), it.getString("name")) } ?: listOf(NFL),
        cast = o.optBoolean("cast"),
        like = o.optBoolean("like"),
        liveCast = o.optBoolean("live_cast"),
        playing = o.optBoolean("playing"),
        textScale = textScale(o.optString("text")),
        managerOk = o.optBoolean("manager_ok", true),
        teams = s.optJSONObject("teams")?.let { t -> t.keys().asSequence().associateWith { sport -> t.getJSONArray(sport).let { a -> List(a.length(), a::getString) } } }.orEmpty(),
        helps = o.optJSONArray("helps")?.let { a -> List(a.length(), a::getString) }.orEmpty().mapNotNull { name -> Help.entries.find { it.key == name } },
    )
    // A settings server from before favorites had an order leaves the list out.
    val order = o.optJSONArray("favorites") ?: return config
    val place = (0 until order.length()).associateBy { order.getString(it) }
    fun List<Channel>.placed() = map { if (it.favorite) it.copy(place = place[it.key] ?: place.size) else it }
    return config.copy(channels = config.channels.placed(), antenna = config.antenna.placed())
}

/** Channels from outside the house list have a key and a path, and no number. */
private fun channels(o: JSONObject): List<Channel> = o.getJSONArray("channels").objects().map {
    val number = it.getString("number")
    Channel(number, cleanName(it.getString("name")), it.optString("path").ifEmpty { "/auto/v$number" }, preset(it.optString("preset")),
        it.optString("key").ifEmpty { number }, image = it.text("image"), favorite = it.optBoolean("favorite"), tag = it.text("tag")?.ifEmpty { null },
        auto = it.optJSONObject("auto")?.let { a -> preset(a.optString("preset"))?.let { p -> Auto(p, a.optInt("feed")) } },
        grade = grade(it))
}

/** What the provider has for a channel search. */
fun parseChannels(json: String): List<Channel> = channels(JSONObject(json))

/** A settings server from before antennas leaves the list out. */
private fun antennaChannels(o: JSONObject): List<Channel> = (o.optJSONArray("antenna") ?: JSONArray()).objects().map {
    Channel(it.getString("number"), it.getString("name"), it.getString("url"), preset(it.optString("preset")), it.getString("key"), true,
        it.text("image"), it.text("network"), it.optBoolean("favorite"), grade = grade(it))
}

private fun grade(channel: JSONObject): Grade? {
    if (!channel.has("grade")) return null
    val o = channel.optJSONObject("grade") ?: return Grade(Grade.Level.NONE)
    val level = Grade.Level.entries.find { it.name.equals(o.optString("level"), ignoreCase = true) } ?: return null
    return Grade(level, o.optString("reason"), o.text("tip"))
}

fun parseGames(json: String): Games {
    val o = JSONObject(json)
    return Games(
        o.getJSONArray("games").objects().map { g ->
            val networks = g.getJSONArray("networks")
            Game(
                id = g.getString("id"),
                title = g.getString("title"),
                start = parseTime(g.getString("start")),
                live = g.getBoolean("live"),
                mine = g.getBoolean("mine"),
                networks = (0 until networks.length()).joinToString(", ") { networks.getString(it) },
                options = g.getJSONArray("options").objects()
                    .map { GameOption(cleanName(it.getString("label")), it.getString("path"), it.getBoolean("other_game")) },
                antenna = antennaChannels(g),
                antennaOther = (g.optJSONArray("antenna") ?: JSONArray()).objects().any { it.optBoolean("other_game") },
                teams = g.optJSONArray("full")?.let { names -> (0 until names.length()).map { names.getString(it) } } ?: emptyList(),
            )
        },
        if (o.isNull("problem")) null else o.getString("problem"),
        o.optJSONArray("idle")?.let { names -> (0 until names.length()).map { names.getString(it) } } ?: emptyList(),
    )
}

/** The schedule leaves out seconds ("2026-12-27T18:00Z"), which Instant.parse refuses on older Android. */
private fun parseTime(s: String): Instant =
    java.time.OffsetDateTime.parse(s, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant()

/** "Today 1:00 PM", "Tomorrow 8:15 PM", "Mon 8:15 PM" or "Jan 9 1:00 PM", in the TV's time zone. */
fun gameTime(start: Instant, now: Instant, zone: ZoneId = ZoneId.systemDefault()): String {
    val at = start.atZone(zone)
    val days = ChronoUnit.DAYS.between(now.atZone(zone).toLocalDate(), at.toLocalDate())
    val day = when (days) {
        0L -> "Today"
        1L -> "Tomorrow"
        in 2L..6L -> at.format(DateTimeFormatter.ofPattern("EEE", Locale.US))
        else -> at.format(DateTimeFormatter.ofPattern("MMM d", Locale.US))
    }
    return "$day ${at.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))}"
}

/** "192.168.1.5" -> "http://192.168.1.5:5110". Typing on a TV is slow, so fill in what is missing. */
fun fullAddress(typed: String): String {
    val t = typed.trim().trimEnd('/')
    if (t.isEmpty()) return ""
    val withScheme = if ("://" in t) t else "http://$t"
    val hasPort = Regex(":\\d+$").containsMatchIn(withScheme)
    return if (hasPort || withScheme.startsWith("https://")) withScheme else "$withScheme:5110"
}

/** "US: MOTORTREND HD" -> "MOTORTREND HD". Provider prefixes and small-letter tags are noise on a TV. */
fun cleanName(raw: String): String =
    raw.replace(Regex("^(24/7|[A-Z&]{2,5}): *(: *)?"), "")
        .replace(Regex("[\\u1D2C-\\u1D6A]+"), "")
        .trim().ifEmpty { raw }
