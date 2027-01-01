package io.github.dreed47.iptvme

import org.json.JSONObject

/** What is popular and new on the streaming services, as far as the provider has it. [credit] names where the lists come from. */
data class Streaming(val rows: List<TitleRow<Title>> = emptyList(), val credit: String = "", val loading: Boolean = false) {
    fun movie(id: String?): Movie? = rows.firstNotNullOfOrNull { r -> r.titles.firstOrNull { it is Movie && it.id == id } as Movie? }

    /** The rows with only the titles of one kind: [T] is Movie or Series. A row with none is left out. */
    inline fun <reified T : Title> only(): List<TitleRow<T>> =
        rows.map { TitleRow(it.name, it.titles.filterIsInstance<T>()) }.filter { it.titles.isNotEmpty() }

    fun withPlace(id: String, position: Int, length: Int, now: Long) =
        changed { if (it is Movie && it.id == id) it.at(position, length, now) else it }

    /** A movie and a series can have the same number, so these need the title itself. */
    fun withPicked(title: Title, picked: Boolean) =
        changed { if (it.homeKey != title.homeKey) it else if (it is Movie) it.copy(picked = picked) else (it as Series).copy(picked = picked) }

    fun withListed(title: Title, listed: Long) =
        changed { if (it.homeKey != title.homeKey) it else if (it is Movie) it.copy(listed = listed) else (it as Series).copy(listed = listed) }

    /** The same rows with everything known about one movie, such as its plot and where it was left. */
    fun withDetails(movie: Movie) = changed { if (it is Movie) it.withDetails(movie) else it }

    private fun changed(change: (Title) -> Title) = copy(rows = rows.map { it.copy(titles = it.titles.map(change)) })
}

/** The corner of a poster in a row that mixes movies and series. The check mark means it is on the watchlist. */
fun mixedBadge(t: Title): String? = checked(if (t is Series) "Series" else if (t is Movie && t.is4k) "4K" else null, t)

fun checked(badge: String?, t: Title): String? = listOfNotNull(badge, if (t.listed > 0) "✓" else null).joinToString(" ").ifEmpty { null }

private fun JSONObject.titles() = getJSONArray("titles").objects()
    .map<JSONObject, Title> { if (it.words("kind") == "series") series(it) else movie(it) }.distinctBy { it.homeKey }

/** What the provider has for a search, as one row, so adding and watching work as they do in the other rows. */
fun parseFound(json: String) = Streaming(listOf(TitleRow("Found", JSONObject(json).titles())))

/** The viewer's own titles, then the rest of what the provider has. */
fun <T : Title> withFound(mine: List<T>, found: List<T>): List<T> = (mine + found).distinctBy { it.id }

/** The corner of a poster in a search, where all are of one kind. */
fun searchBadge(t: Title): String? = checked(if (t is Movie && t.is4k) "4K" else null, t)

fun parseStreaming(json: String): Streaming {
    val o = JSONObject(json)
    return Streaming(
        o.getJSONArray("rows").objects().map { r ->
            TitleRow(
                r.getString("name"),
                r.titles(),
            )
        }.filter { it.titles.isNotEmpty() }.distinctBy { it.name },
        o.words("credit"), o.optBoolean("loading"),
    )
}
