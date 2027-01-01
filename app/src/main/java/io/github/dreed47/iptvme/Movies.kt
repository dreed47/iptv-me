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

    /** A wide picture. */
    val backdrop: String?
    val plot: String

    /** One line, such as the year, the genres and the rating. */
    val facts: String

    /** When it was last watched, in seconds, or 0 when there is nothing to carry on with. */
    val watched: Long

    /** How much of it was played, from 0 to 1, for the bar on the poster. */
    val part: Float

    /** A few letters in the corner of the poster. */
    val badge: String?

    /** False for a title that is not in the shared library, but was started or put on a watchlist. */
    val picked: Boolean

    /** When this viewer put it on their watchlist, in seconds, or 0 when it isn't there. */
    val listed: Long

    /** True when an episode arrived since this viewer got into the series, and they haven't watched it. */
    val new: Boolean get() = false
}

/** One movie. [id4k] is the same movie in 4K, when the provider has both. [position] is where it was left, in seconds, or 0 when there is nothing to resume. */
data class Movie(
    override val id: String, override val title: String, override val year: String? = null, val is4k: Boolean = false,
    override val added: String = "", override val plot: String = "", override val genres: List<String> = emptyList(), val seconds: Int = 0,
    val rating: String = "", override val poster: String? = null, override val backdrop: String? = null, val position: Int = 0,
    override val watched: Long = 0, override val picked: Boolean = true, val id4k: String? = null,
    override val listed: Long = 0,
) : Title {
    override val part get() = if (seconds > 0) position / seconds.toFloat() else 0f
    override val badge get() = if (is4k) "4K" else null
    val feature get() = Feature(id, title, seconds, "/api/tv/movies/$id/stream", "movie")

    /** Keeps its place under the same [id], so either one can carry on where the other stopped. */
    val feature4k get() = id4k?.let { Feature(id, title, seconds, "/api/tv/movies/$it/stream", "movie") }

    fun at(position: Int, length: Int, now: Long) =
        if (canResume(position, length)) copy(position = position, watched = now) else copy(position = 0, watched = 0)

    /** "1989  ·  2 h 8 min  ·  Drama, Sports  ·  4K" */
    override val facts get() = listOfNotNull(
        year, if (seconds >= 60) spokenLength(seconds) else null, genres.joinToString().ifEmpty { null },
        spokenRating(rating), if (is4k) "4K" else null,
    ).joinToString("  ·  ")
}

/** One file for the player. [noun] is what messages on the screen call it. */
data class Feature(val id: String, val title: String, val seconds: Int, val path: String, val noun: String)

fun spokenRating(rating: String) = rating.toDoubleOrNull()?.takeIf { it > 0 }?.let { "Rated %.1f".format(it) }

/** This one with everything the server knows about it. Details can lack a picture and a 4K copy that a search did find. */
fun Movie.withDetails(m: Movie) = if (id == m.id) m.copy(id4k = m.id4k ?: id4k, poster = m.poster ?: poster) else this

/** [loading] means the settings server is still collecting plots and pictures. [ok] is false when its list is an old copy. */
data class Library(val movies: List<Movie>, val ok: Boolean = true, val loading: Boolean = false) {
    /** The shared library. The others are here because someone started them or put them on a watchlist. */
    val mine = movies.filter { it.picked }

    fun withPlace(id: String, position: Int, length: Int, now: Long) =
        copy(movies = movies.map { if (it.id == id) it.at(position, length, now) else it })

    fun withPicked(id: String, picked: Boolean) = copy(movies = movies.map { if (it.id == id) it.copy(picked = picked) else it })

    fun withDetails(movie: Movie) = copy(movies = movies.map { it.withDetails(movie) })

    /** A title from a streaming row or a search joins the list, so the watchlist shows it at once. */
    fun withListed(movie: Movie, listed: Long): Library {
        val known = if (movies.any { it.id == movie.id }) movies else movies + movie
        return copy(movies = known.map { if (it.id == movie.id) it.copy(listed = listed) else it })
    }

    fun withWatched(id: String, watched: Long) = copy(movies = movies.map { if (it.id == id) it.copy(watched = watched) else it })
}

data class TitleRow<T : Title>(val name: String, val titles: List<T>)

const val CONTINUE_WATCHING = "Continue watching"
const val YOUR_WATCHLIST = "Your watchlist"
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
    return Library(o.getJSONArray("movies").objects().map(::movie), o.optBoolean("ok", true), o.optBoolean("loading"))
}

fun movie(o: JSONObject) = Movie(
    o.getString("id"), o.getString("title"), o.words("year").ifEmpty { null }, o.optBoolean("is_4k"), o.words("added"),
    o.words("plot"), o.texts("genres"), o.optInt("seconds"), o.words("rating"),
    o.words("poster").ifEmpty { null }, o.words("backdrop").ifEmpty { null }, o.optInt("position"), o.optLong("watched"),
    o.optBoolean("picked", true), o.words("id_4k").takeIf { it.isNotEmpty() && it != o.getString("id") }, o.optLong("listed"),
)

/** The rows of the library. Small genres get no row of their own. Everything is still in the last row, called [all]. */
fun <T : Title> titleRows(titles: List<T>, all: String): List<TitleRow<T>> {
    val genres = titles.flatMap { it.genres }.distinct().sorted()
    return listOf(
        TitleRow("Recently added", titles.sortedByDescending { it.added }.take(NEWEST)),
    ).filter { it.titles.isNotEmpty() } +
        genres.map { g -> TitleRow(g, titles.filter { g in it.genres }) }.filter { it.titles.size >= SMALLEST_GENRE } +
        listOf(TitleRow(all, titles)).filter { it.titles.isNotEmpty() }
}

/**
 * Movies or Series: what the viewer started and put on their watchlist, then the [library], then what is [popular] on
 * the streaming services. [titles] has every title of this kind that the viewer touched, also outside the library.
 */
fun <T : Title> pageRows(titles: List<T>, library: List<T>, popular: List<TitleRow<T>>, all: String): List<TitleRow<T>> {
    val own = listOf(
        TitleRow(CONTINUE_WATCHING, titles.filter { it.watched > 0 }.sortedByDescending { it.watched }),
        TitleRow(YOUR_WATCHLIST, titles.filter { it.listed > 0 }.sortedByDescending { it.listed }),
    )
    return (own + titleRows(library, all) + popular).filter { it.titles.isNotEmpty() }.distinctBy { it.name }
}

/** 7680 as "2:08:00", for the time bar. */
fun clockTime(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** The time left in a film, as "-1:23:45", for the right end of the time bar. */
fun timeLeft(position: Long, length: Long): String = "-" + clockTime((length - position).coerceAtLeast(0))

fun spokenLength(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = seconds / 60 % 60
    return listOfNotNull(if (hours > 0) "$hours h" else null, if (minutes > 0) "$minutes min" else null).joinToString(" ")
}

/** What a movie file says about one subtitle track. */
data class SubtitleTrack(val language: String?, val label: String?, val forced: Boolean = false, val forDeaf: Boolean = false, val playable: Boolean = true)

/** The names a movie file may use for each language. The first is the one to show. */
private val LANGUAGE_NAMES = mapOf(
    "en" to listOf("English"), "es" to listOf("Spanish", "Español", "Castellano"), "fr" to listOf("French", "Français"),
    "de" to listOf("German", "Deutsch"), "it" to listOf("Italian"), "pt" to listOf("Portuguese", "Português"),
    "nl" to listOf("Dutch", "Nederlands"), "pl" to listOf("Polish", "Polski"), "tr" to listOf("Turkish", "Türkçe"),
)

fun languageName(code: String) = LANGUAGE_NAMES[code]?.first() ?: code

/**
 * The subtitles to show in this language, or null. Full ones come first, then ones that also describe sounds, then "forced"
 * ones, which cover only foreign speech and signs.
 */
fun subtitlesIn(language: String, tracks: List<SubtitleTrack>): Int? {
    fun SubtitleTrack.says(vararg words: String) = words.any { label.orEmpty().contains(it, ignoreCase = true) }
    return tracks.withIndex().filter { (_, t) ->
        val known = t.language != null && t.language != "und"
        t.playable && if (known) t.language == language || t.language!!.startsWith("$language-")
        else t.says(*LANGUAGE_NAMES[language].orEmpty().toTypedArray())
    }.minByOrNull { (_, t) ->
        when {
            t.forced || t.says("forced", "signs", "foreign") -> 3
            t.says("commentary") -> 2
            t.forDeaf || t.says("sdh", "cc", "hearing") -> 1
            else -> 0
        }
    }?.index
}
