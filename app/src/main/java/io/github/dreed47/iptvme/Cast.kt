package io.github.dreed47.iptvme

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.URLEncoder
import org.json.JSONObject

/**
 * What the cast is of: a movie, a series, or one episode with its guest stars. With [start], it is the show that began then
 * on the channel [id], and the settings server finds out from the listings what that is.
 */
data class CastOf(
    val series: Boolean, val id: String, val title: String, val season: Int? = null, val episode: Int? = null, val start: Long? = null,
) {
    val path get() = when {
        start != null -> "/api/cast/live?channel=${URLEncoder.encode(id, "UTF-8")}&start=$start"
        else -> "/api/cast/${if (series) "series" else "movie"}/$id" + if (season != null && episode != null) "?season=$season&episode=$episode" else ""
    }
}

fun castOf(t: Title) = CastOf(t is Series, t.id, t.title)
fun castOf(show: Series, e: Episode) = CastOf(true, show.id, show.title, e.season, e.number)
fun castOf(c: Channel, s: Show) = CastOf(false, c.key, s.title, start = s.start)

/** One person in a cast, and who they play. */
data class Face(val id: String, val name: String, val photo: String?, val character: String)

data class CastGroup(val name: String, val faces: List<Face>)

data class CastList(val groups: List<CastGroup> = emptyList(), val credit: String = "")

/** One title a person was in. The provider doesn't have all of them. */
data class Role(val title: Title, val character: String) {
    val owned get() = title.id.isNotEmpty()

    /** Titles the provider lacks have no number, so they go by name. */
    val key get() = if (owned) title.homeKey else "${if (title is Series) "s" else "m"}?${title.title}?${title.year}"
}

data class RoleGroup(val name: String, val roles: List<Role>)

data class Actor(
    val id: String, val name: String, val photo: String? = null, val age: Int? = null, val born: String = "", val died: String = "",
    val groups: List<RoleGroup> = emptyList(), val credit: String = "",
) {
    /** "Age 45" or "1931 – 2015, age 83" */
    val facts get() = when {
        died.isNotEmpty() -> listOfNotNull("$born – $died".trim(' ', '–').ifEmpty { null }, age?.let { "age $it" }).joinToString(", ")
        age != null -> "Age $age"
        else -> ""
    }

    fun changed(change: (Title) -> Title) =
        copy(groups = groups.map { g -> g.copy(roles = g.roles.map { if (it.owned) it.copy(title = change(it.title)) else it }) })
}

fun parseCast(json: String): CastList {
    val o = JSONObject(json)
    return CastList(o.getJSONArray("groups").objects().map { g ->
        CastGroup(g.getString("name"), g.getJSONArray("people").objects().map { p ->
            Face(p.getString("id"), p.words("name"), p.words("photo").ifEmpty { null }, p.words("character"))
        })
    }.filter { it.faces.isNotEmpty() }, o.words("credit"))
}

fun parseActor(json: String): Actor {
    val o = JSONObject(json)
    return Actor(
        o.getString("id"), o.words("name"), o.words("photo").ifEmpty { null }, if (o.isNull("age")) null else o.getInt("age"), o.words("born"), o.words("died"),
        o.getJSONArray("groups").objects().map { g ->
            RoleGroup(g.getString("name"), g.getJSONArray("titles").objects().map { Role(if (it.words("kind") == "series") series(it) else movie(it), it.words("character")) })
        }.filter { it.roles.isNotEmpty() },
        o.words("credit"),
    )
}

/** A Cast page that is open. [person] is empty on the page with everyone. [face] and [role] are where the viewer was, so Back lands there. */
data class CastView(val of: CastOf, val person: String = "", val face: String = "", val role: String = "")

/**
 * The Cast pages and everything they have loaded, so going back shows a page at once. [titles] are the ones opened from a
 * person's page. They need no place in the library, in a row or in a search.
 */
class CastBook {
    var view by mutableStateOf<CastView?>(null)
    var titles by mutableStateOf(Streaming())
    val casts = mutableStateMapOf<CastOf, CastList>()
    val actors = mutableStateMapOf<String, Actor>()

    /** Titles like this one, by the [homeKey] of the title that is open. */
    val likes = mutableStateMapOf<String, List<Title>>()

    fun open(of: CastOf) {
        view = CastView(of)
    }

    fun opened(t: Title) {
        titles = Streaming(listOf(TitleRow("Cast", (listOf(t) + titles.rows.flatMap { it.titles }).distinctBy { it.homeKey })))
    }

    fun withListed(t: Title, listed: Long) = changed(t) { if (it is Movie) it.copy(listed = listed) else (it as Series).copy(listed = listed) }

    fun withPicked(t: Title, picked: Boolean) = changed(t) { if (it is Movie) it.copy(picked = picked) else (it as Series).copy(picked = picked) }

    private fun changed(t: Title, change: (Title) -> Title) {
        fun one(it: Title) = if (it.homeKey == t.homeKey) change(it) else it
        titles = titles.copy(rows = titles.rows.map { r -> r.copy(titles = r.titles.map(::one)) })
        actors.keys.toList().forEach { id -> actors[id] = actors.getValue(id).changed(::one) }
        likes.keys.toList().forEach { key -> likes[key] = likes.getValue(key).map(::one) }
    }
}
