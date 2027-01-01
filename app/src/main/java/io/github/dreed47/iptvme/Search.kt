package io.github.dreed47.iptvme

import java.text.Normalizer
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs

private const val MOST_AIRINGS = 30
private const val DAY_ENDS_HOUR = 5L

/** A show on a channel, now or later. */
data class Airing(val channel: Channel, val show: Show) {
    val key get() = "a:${channel.key}:${show.start}"
}

private val gaps = Regex("[^\\p{L}\\p{N}]+")

private val accents = Regex("\\p{M}+")

/** Words people leave out or add without noticing. The "s" is from "Mary s", typed without the apostrophe. */
private val smallWords = setOf("a", "an", "and", "of", "s", "the")
private const val TOGETHER = 5              // letters, before words typed as one count as the same

/** The words without capitals, accents and signs. An "&" is the word "and". */
private fun wordsOf(s: String): List<String> {
    val text = s.lowercase().replace("'", "").replace("’", "").replace("&", " and ")
    val flat = if (text.all { it.code < 128 }) text else Normalizer.normalize(text, Normalizer.Form.NFKD).replace(accents, "")
    return flat.split(gaps).filter { it.isNotEmpty() }
}

/** Whether [typed] is [word] with a wrong letter or two. Short words and numbers must be right. */
fun misspelled(typed: String, word: String): Boolean {
    val most = if (typed.length < 5 || !typed.all { it.isLetter() }) 0 else if (typed.length < 8) 1 else 2
    if (most == 0 || word[0] != typed[0] || abs(word.length - typed.length) > most) return false
    var older = IntArray(0)
    var before = IntArray(0)
    var row = IntArray(word.length + 1) { it }
    for (i in 1..typed.length) {
        older = before
        before = row
        row = IntArray(word.length + 1)
        row[0] = i
        for (j in 1..word.length) {
            row[j] = minOf(before[j] + 1, row[j - 1] + 1, before[j - 1] + if (typed[i - 1] == word[j - 1]) 0 else 1)
            val swapped = i > 1 && j > 1 && typed[i - 1] == word[j - 2] && typed[i - 2] == word[j - 1]
            if (swapped) row[j] = minOf(row[j], older[j - 2] + 1)
        }
    }
    return row.last() <= most
}

/** A list with its texts already split into words, so a search only has to compare them. */
private class Split<T>(all: List<T>, texts: (T) -> List<String>) {
    private val all = all.map { it to texts(it).map(::wordsOf) }

    /** Those where every typed word fits a word in one of the texts. The ones whose first text starts with what was typed come first. */
    fun matching(typed: List<String>, together: Boolean = false, fits: (typed: String, word: String) -> Boolean): List<T> {
        if (typed.isEmpty()) return emptyList()
        val start = typed.joinToString(" ")
        val joined = typed.joinToString("").takeIf { together && it.length >= TOGETHER }       // "spiderman" is "Spider-Man"
        return all.filter { (_, have) ->
            typed.all { w -> have.any { words -> words.any { fits(w, it) } } } || joined != null && have.first().joinToString("").startsWith(joined)
        }
            .sortedByDescending { (_, have) -> have.first().joinToString(" ").startsWith(start) }
            .map { it.first }
    }
}

private fun <T : Title> split(titles: List<T>) = Split(titles) { listOf(it.title, it.year.orEmpty()) }

private val starts = { typed: String, word: String -> word.startsWith(typed) }
private val nearly = { typed: String, word: String -> word.startsWith(typed) || misspelled(typed, word) }

/** Every typed word must start a word in the title, or in the year. Titles that start with the text come first. */
fun <T : Title> searchTitles(titles: List<T>, typed: String): List<T> = split(titles).matching(wordsOf(typed), fits = starts)

/** The channels that fit what was typed. */
fun searchChannels(channels: List<Channel>, typed: String): List<Channel> =
    Split(channels) { listOf(it.name) }.matching(wordsOf(typed), fits = starts)

/** What a search for [words] found. */
data class SearchResults(
    val words: String = "", val channels: List<Channel> = emptyList(), val airings: List<Airing> = emptyList(),
    val movies: List<Movie> = emptyList(), val series: List<Series> = emptyList(),
    /** Channels from outside the house list. */
    val more: List<Channel> = emptyList(),
    val games: List<TeamGame> = emptyList(),
) {
    val empty get() = games.isEmpty() && channels.isEmpty() && airings.isEmpty() && movies.isEmpty() && series.isEmpty()
}

/** Everything the app itself can search. Making one takes a moment on a slow TV, so make it, and use it, off the main thread. */
class SearchIndex(channels: List<Channel>, guide: Guide, movies: List<Movie>, series: List<Series>, games: List<TeamGame> = emptyList()) {
    private val games = Split(games.sortedWith(compareBy({ !it.game.live }, { it.game.start }))) { listOf(it.game.title) + it.game.teams }
    private val channels = Split(channels) { listOf(it.name, it.network.orEmpty(), it.number) }
    private val airings = Split(channels.flatMap { c -> guide[c.key].orEmpty().map { Airing(c, it) } }) { listOf(it.show.title, it.show.episode) }
    private val movies = split(movies)
    private val series = split(series)

    /** Each try is more forgiving, and only follows when the last found nothing: small words don't count, then a few letters may be wrong. */
    fun search(typed: String, now: Long, end: Long = endOfDay(now)): SearchResults {
        val words = wordsOf(typed)
        val telling = words.filter { it !in smallWords }.ifEmpty { words }
        fun look(wanted: List<String>, together: Boolean, fits: (String, String) -> Boolean) = SearchResults(
            typed, channels.matching(wanted, together, fits), soonest(airings.matching(wanted, together, fits), now, end),
            movies.matching(wanted, together, fits), series.matching(wanted, together, fits),
            games = games.matching(wanted, together, fits).sortedBy { !it.game.live },
        )
        return look(words, false, starts).takeUnless { it.empty } ?: look(telling, true, starts).takeUnless { it.empty } ?: look(telling, true, nearly)
    }
}

/** Shows that are on now or start before [end], the earliest first. A show that repeats on one channel is in it once. */
private fun soonest(airings: List<Airing>, now: Long, end: Long) = airings.filter { it.show.end > now && it.show.start < end }
    .sortedBy { maxOf(it.show.start, now) }.distinctBy { it.channel.key to it.show.title }.take(MOST_AIRINGS)

/** The end of the TV day: five in the morning. */
fun endOfDay(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
    Instant.ofEpochSecond(now).atZone(zone).minusHours(DAY_ENDS_HOUR).toLocalDate().plusDays(1).atStartOfDay(zone).plusHours(DAY_ENDS_HOUR).toEpochSecond()
