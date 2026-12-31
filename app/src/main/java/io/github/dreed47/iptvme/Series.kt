package io.github.dreed47.iptvme

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One episode. Season 0 holds the specials. [position] is where it was left, in seconds, or 0. */
data class Episode(
    val id: String, val season: Int, val number: Int, val name: String = "", val plot: String = "", val seconds: Int = 0,
    val picture: String? = null, val position: Int = 0, val watched: Boolean = false,
    val new: Boolean = false, val aired: LocalDate? = null,
) {
    /** "S2 E4", or "Special 4" */
    val code get() = if (season == 0) "Special $number" else "S$season E$number"

    /** "4.  The Injury". Some episodes have no name. */
    val line get() = "$number.  ${name.ifEmpty { "Episode $number" }}"
}

/** How many episodes a season has in all, and how many of them have [aired]. */
data class SeasonSize(val total: Int, val aired: Int)

/** One series. Only a series read on its own has its [episodes], and the [sizes] of its seasons when they are known. */
data class Series(
    override val id: String, override val title: String, override val year: String? = null, val is4k: Boolean = false,
    override val added: String = "", override val plot: String = "", override val genres: List<String> = emptyList(), val rating: String = "",
    override val poster: String? = null, override val backdrop: String? = null, val seasonCount: Int = 0, val episodeCount: Int = 0,
    val next: Episode? = null, override val watched: Long = 0, val episodes: List<Episode> = emptyList(),
    override val picked: Boolean = true, override val listed: Long = 0, override val new: Boolean = false,
    val sizes: Map<Int, SeasonSize> = emptyMap(),
) : Title {
    override val part get() = next?.takeIf { it.seconds > 0 }?.let { it.position / it.seconds.toFloat() } ?: 0f
    override val badge get() = if (watched > 0) next?.code else if (is4k) "4K" else null

    /**
     * When the newest episode aired. Specials only count when there is nothing else, and dates still to come never do.
     * Null when a later episode has no date, because an older date would then be wrong.
     */
    fun latest(today: LocalDate = LocalDate.now()): LocalDate? {
        val all = episodes.filter { it.season != 0 }.ifEmpty { episodes }
        val last = all.indexOfLast { it.aired != null && it.aired <= today }
        if (last < 0 || all.drop(last + 1).any { it.aired == null }) return null
        return all.mapNotNull { it.aired }.filter { it <= today }.maxOrNull()
    }

    /** Regular seasons in order, then 0 for the specials. */
    val seasons get() = episodes.map { it.season }.distinct()

    private fun have(season: Int) = episodes.filter { it.season == season }.map { it.number }.distinct()

    /** Null when it isn't known, or when the provider counts the episodes in another way. */
    private fun size(season: Int) = sizes[season]?.takeIf { size -> have(season).all { it in 1..size.total } }

    /** "10", or "8 of 10" when some are not here. */
    fun count(season: Int): String {
        val have = have(season).size
        val total = size(season)?.total ?: have
        return if (have < total) "$have of $total" else "$have"
    }

    /** What is not here, and why. Null when the size of the season isn't known. */
    fun missing(season: Int): String? {
        val size = size(season) ?: return null
        val have = have(season)
        if (have.size == size.total) return "All episodes of this season are here."
        val coming = (size.aired + 1..size.total).count { it !in have }
        val gone = size.total - have.size - coming
        return listOfNotNull(
            if (gone > 0) "${counted(gone, "episode")} ${if (gone == 1) "is" else "are"} missing at the provider." else "All episodes so far are here.",
            if (coming > 0) "$coming ${if (coming == 1) "hasn't" else "haven't"} aired yet." else null,
        ).joinToString("  ")
    }

    /** "2005  ·  9 seasons  ·  186 episodes  ·  Comedy  ·  Rated 8.6" */
    override val facts get() = listOfNotNull(
        year, counted(seasonCount, "season"), counted(episodeCount, "episode"), genres.joinToString().ifEmpty { null },
        spokenRating(rating), if (is4k) "4K" else null,
    ).joinToString("  ·  ")

    /** The next one in order, watched or not. The regular seasons don't run on into the specials. */
    fun after(episode: Episode): Episode? {
        val i = episodes.indexOfFirst { it.id == episode.id }
        return if (i < 0) null else episodes.drop(i + 1).firstOrNull { (it.season == 0) == (episode.season == 0) }
    }

    fun feature(episode: Episode) = Feature(
        episode.id, listOf(title, episode.code, episode.name).filter { it.isNotEmpty() }.joinToString("  ·  "), episode.seconds,
        "/api/tv/series/$id/episodes/${episode.id}/stream", "episode",
    )
}

data class SeriesLibrary(val series: List<Series>, val ok: Boolean = true, val loading: Boolean = false) {
    /** The shared library. The others are here because someone started them or put them on a watchlist. */
    val mine = series.filter { it.picked }

    fun withPicked(id: String, picked: Boolean) = copy(series = series.map { if (it.id == id) it.copy(picked = picked) else it })

    /** A title from a streaming row or a search joins the list, so the watchlist shows it at once. */
    fun withListed(show: Series, listed: Long): SeriesLibrary {
        val known = if (series.any { it.id == show.id }) series else series + show.copy(episodes = emptyList())
        return copy(series = known.map { if (it.id == show.id) it.copy(listed = listed) else it })
    }

    fun withWatched(id: String, watched: Long) = copy(series = series.map { if (it.id == id) it.copy(watched = watched) else it })

    /** With one row brought up to date, so the list is right before it is read again. */
    fun with(show: Series) = copy(series = series.map { if (it.id == show.id) show.copy(episodes = emptyList()) else it })
}

/** Counts episodes that ended with nobody touching the remote since. After [LIMIT], ask if anyone is still there. */
class Untouched {
    private var ended = 0

    fun touched() { ended = 0 }

    /** Returns true when it is time to ask. */
    fun episodeEnded() = ++ended >= LIMIT

    private companion object {
        const val LIMIT = 3
    }
}

/** "Thu, Dec 10, 2026" */
fun airDate(day: LocalDate): String = day.format(DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US))

private fun counted(count: Int, noun: String) = if (count > 0) "$count $noun${if (count == 1) "" else "s"}" else null

fun parseSeriesLibrary(json: String): SeriesLibrary {
    val o = JSONObject(json)
    return SeriesLibrary(o.getJSONArray("series").objects().map(::series), o.optBoolean("ok", true), o.optBoolean("loading"))
}

fun parseSeries(json: String): Series = series(JSONObject(json))

fun series(o: JSONObject) = Series(
    o.getString("id"), o.getString("title"), o.words("year").ifEmpty { null }, o.optBoolean("is_4k"), o.words("added"), o.words("plot"),
    o.texts("genres"), o.words("rating"), o.words("poster").ifEmpty { null }, o.words("backdrop").ifEmpty { null },
    o.optInt("seasons"), o.optInt("episode_count"), o.optJSONObject("next")?.let(::episode), o.optLong("watched"),
    (o.optJSONArray("episodes") ?: JSONArray()).objects().map(::episode).distinctBy { it.id },
    o.optBoolean("picked", true), o.optLong("listed"), o.optInt("new") > 0,
    (o.optJSONArray("sizes") ?: JSONArray()).objects().associate { it.optInt("season") to SeasonSize(it.optInt("total"), it.optInt("aired")) },
)

private fun episode(o: JSONObject) = Episode(
    o.getString("id"), o.optInt("season"), o.optInt("number"), o.words("name"), o.words("plot"), o.optInt("seconds"),
    o.words("picture").ifEmpty { null }, o.optInt("position"), o.optBoolean("watched"), o.optBoolean("new"),
    runCatching { LocalDate.parse(o.words("aired").take(10)) }.getOrNull(),       // providers leave it out, or send junk
)
