package io.github.dreed47.iptvme

import org.json.JSONArray
import org.json.JSONObject

/** What a poster, a row and a search need to know about a movie or a series. */
interface Title {
    val id: String
    val title: String
    val year: String?
    val added: String
    val genres: List<String>
    val poster: String?

    /** When it was last watched, in seconds, or 0 when there is nothing to carry on with. */
    val watched: Long

    /** How much of it was played, from 0 to 1, for the bar on the poster. */
    val part: Float

    /** A few letters in the corner of the poster. */
    val badge: String?
}

/** One movie picked in IPTV Manager. [position] is where it was left, in seconds, or 0 when there is nothing to resume. */
data class Movie(
    override val id: String, override val title: String, override val year: String? = null, val is4k: Boolean = false,
    override val added: String = "", val plot: String = "", override val genres: List<String> = emptyList(), val seconds: Int = 0,
    val rating: String = "", override val poster: String? = null, val backdrop: String? = null, val position: Int = 0,
    override val watched: Long = 0,
) : Title {
    override val part get() = if (seconds > 0) position / seconds.toFloat() else 0f
    override val badge get() = if (is4k) "4K" else null
    val feature get() = Feature(id, title, seconds, "/api/tv/movies/$id/stream", "movie")

    /** "1989  ·  2 h 8 min  ·  Drama, Sports  ·  4K" */
    val facts get() = listOfNotNull(
        year, if (seconds >= 60) spokenLength(seconds) else null, genres.joinToString().ifEmpty { null },
        spokenRating(rating), if (is4k) "4K" else null,
    ).joinToString("  ·  ")
}

/** One file for the player. [noun] is what messages on the screen call it. */
data class Feature(val id: String, val title: String, val seconds: Int, val path: String, val noun: String)

fun spokenRating(rating: String) = rating.toDoubleOrNull()?.takeIf { it > 0 }?.let { "Rated %.1f".format(it) }

/** [loading] means the settings server is still collecting plots and pictures. [ok] is false when its list is an old copy. */
data class Library(val movies: List<Movie>, val ok: Boolean = true, val loading: Boolean = false) {
    fun withPlace(id: String, position: Int, length: Int, now: Long) = copy(movies = movies.map {
        if (it.id != id) it
        else if (canResume(position, length)) it.copy(position = position, watched = now)
        else it.copy(position = 0, watched = 0)
    })
}

data class TitleRow<T : Title>(val name: String, val titles: List<T>)

private const val NEWEST = 20
private const val SMALLEST_GENRE = 3
private const val STARTED_SECONDS = 60
private const val FINISHED_PART = 0.95

/** Same rule as the settings server: not in the first minute, and not in the credits. */
fun canResume(position: Int, length: Int) = position >= STARTED_SECONDS && position < length * FINISHED_PART

fun JSONObject.words(key: String) = if (isNull(key)) "" else optString(key)

fun JSONObject.texts(key: String): List<String> = (optJSONArray(key) ?: JSONArray()).let { list -> (0 until list.length()).map(list::getString) }

fun parseMovies(json: String): Library {
    val o = JSONObject(json)
    return Library(
        o.getJSONArray("movies").objects().map {
            Movie(
                it.getString("id"), it.getString("title"), it.words("year").ifEmpty { null }, it.optBoolean("is_4k"), it.words("added"),
                it.words("plot"), it.texts("genres"), it.optInt("seconds"), it.words("rating"),
                it.words("poster").ifEmpty { null }, it.words("backdrop").ifEmpty { null }, it.optInt("position"), it.optLong("watched"),
            )
        },
        o.optBoolean("ok", true), o.optBoolean("loading"),
    )
}

/** Small genres get no row of their own. Everything is still in the last row, called [all]. */
fun <T : Title> titleRows(titles: List<T>, all: String): List<TitleRow<T>> {
    val genres = titles.flatMap { it.genres }.distinct().sorted()
    return listOf(
        TitleRow("Continue watching", titles.filter { it.watched > 0 }.sortedByDescending { it.watched }),
        TitleRow("Recently added", titles.sortedByDescending { it.added }.take(NEWEST)),
    ).filter { it.titles.isNotEmpty() } +
        genres.map { g -> TitleRow(g, titles.filter { g in it.genres }) }.filter { it.titles.size >= SMALLEST_GENRE } +
        listOf(TitleRow(all, titles)).filter { it.titles.isNotEmpty() }
}

/** Every typed word must start a word in the title, or be the year. Titles that start with the text come first. */
fun <T : Title> searchTitles(titles: List<T>, typed: String): List<T> {
    fun words(s: String) = s.lowercase().replace("'", "").replace("’", "").split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
    val wanted = words(typed)
    if (wanted.isEmpty()) return emptyList()
    return titles.filter { m ->
        val have = words(m.title) + listOfNotNull(m.year)
        wanted.all { w -> have.any { it.startsWith(w) } }
    }.sortedByDescending { words(it.title).joinToString(" ").startsWith(wanted.joinToString(" ")) }
}

/** 7680 as "2:08:00", for the time bar. */
fun clockTime(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun spokenLength(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return listOfNotNull(if (hours > 0) "$hours h" else null, if (minutes > 0) "$minutes min" else null).joinToString(" ")
}

/** What a movie file says about one subtitle track. */
data class SubtitleTrack(val language: String?, val label: String?, val forced: Boolean = false, val forDeaf: Boolean = false, val playable: Boolean = true)

/**
 * The English subtitles to show, or null. Full ones come first, then ones that also describe sounds, then "forced"
 * ones, which cover only foreign speech and signs.
 */
fun englishSubtitles(tracks: List<SubtitleTrack>): Int? {
    fun SubtitleTrack.says(vararg words: String) = words.any { label.orEmpty().contains(it, ignoreCase = true) }
    return tracks.withIndex().filter { (_, t) ->
        val known = t.language != null && t.language != "und"
        t.playable && if (known) t.language == "en" || t.language!!.startsWith("en-") else t.says("english")
    }.minByOrNull { (_, t) ->
        when {
            t.forced || t.says("forced", "signs", "foreign") -> 3
            t.says("commentary") -> 2
            t.forDeaf || t.says("sdh", "cc", "hearing") -> 1
            else -> 0
        }
    }?.index
}
