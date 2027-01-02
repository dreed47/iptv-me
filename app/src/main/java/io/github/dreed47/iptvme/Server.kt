package io.github.dreed47.iptvme

import android.util.Log
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/** The settings server answered, but not with what was asked for. */
class ServerSaid(val code: Int, private val detail: String) : IOException("The settings server answered $code") {
    val noSuchPerson get() = code == 404 && "No such person" in detail
}

/** Talks to the IPTV Me settings server, for one [person]. Video never passes through it. */
class Server(val address: String, private val person: String? = null) {
    fun people(): String = request("GET", "/api/people", null, 15_000)

    fun checkPin(pin: String): Boolean =
        JSONObject(request("POST", "/api/pin/check", JSONObject().put("pin", pin), 8_000)).getBoolean("ok")

    /** Blocking, like [games] and [guide]: call off the main thread. Returns the text so the TV can keep a copy. */
    fun config(): String = afterSaving { request("GET", "/api/config", null, 15_000) }

    /** The first search after IPTV Manager restarts can take 10 seconds or more. */
    fun games(sport: Sport): Games = afterSaving { parseGames(request("GET", "/api/games/${sport.key}", null, 45_000)) }

    /** With nothing saved yet, the server first waits for both sources. */
    fun guide(): Guide = parseGuide(request("GET", "/api/guide", null, 75_000))

    fun movies(): Library = afterSaving { parseMovies(request("GET", "/api/movies", null, 30_000)) }

    /** Waits for places still being saved, so a list never shows an old one. */
    private fun <T> afterSaving(read: () -> T): T {
        background.submit { }.get()
        return read()
    }

    fun series(): SeriesLibrary = afterSaving { parseSeriesLibrary(request("GET", "/api/series", null, 30_000)) }

    /** One series with its episodes. The first time, the settings server may have to ask the provider for them. */
    fun series(id: String): Series = afterSaving { parseSeries(request("GET", "/api/series/$id", null, 60_000)) }

    /** Quick: the settings server makes these rows once a day by itself. */
    fun streaming(): Streaming = afterSaving { parseStreaming(request("GET", "/api/streaming", null, 30_000)) }

    /** Everything the provider has that fits. The first search after IPTV Manager restarts can take a minute. */
    fun search(kind: String, typed: String): Streaming =
        parseFound(request("GET", "/api/search?kind=$kind&q=${URLEncoder.encode(typed, "UTF-8")}", null, 90_000))

    /** Channels the provider has that aren't in the house list. A settings server from before this has none. */
    fun findChannels(typed: String): List<Channel> = try {
        parseChannels(request("GET", "/api/channels/find?q=${URLEncoder.encode(typed, "UTF-8")}", null, 40_000))
    } catch (e: ServerSaid) {
        if (e.code == 404 || e.code == 405) emptyList() else throw e
    }

    /** Titles that the provider has and that are like this one. The first time is as slow as the first search. */
    fun like(series: Boolean, id: String): List<Title> =
        parseFound(request("GET", "/api/like/${if (series) "series" else "movie"}/$id", null, 90_000)).rows.first().titles

    /** Who is in a movie, a series or an episode. */
    fun cast(of: CastOf): CastList = parseCast(request("GET", of.path, null, 30_000))

    /** One person and what else they were in. The first search after a restart of IPTV Manager is slow. */
    fun actor(id: String): Actor = afterSaving { parseActor(request("GET", "/api/actors/$id", null, 60_000)) }

    /** One movie that was found in a search, with its plot and place. */
    fun movie(id: String): Movie = afterSaving { movie(JSONObject(request("GET", "/api/movies/$id", null, 30_000))) }

    /** Blocking, so the viewer can be told when it fails. */
    fun savePicked(title: Title, on: Boolean) = saveTitle(title, "picked", on)

    /** Blocking, for the same reason. The watchlist belongs to the person who is watching. */
    fun saveListed(title: Title, on: Boolean) = saveTitle(title, "watchlist", on)

    /** Blocking too. Takes a title out of "Continue watching". Playing it again brings it back. */
    fun putAway(title: Title) = saveTitle(title, "put-away", true)

    private fun saveTitle(title: Title, what: String, on: Boolean) {
        request(if (on) "PUT" else "DELETE", "/api/${if (title is Series) "series" else "movies"}/${title.id}/$what", null, 60_000)
    }

    fun saveEpisodePlace(series: String, episode: String, position: Int, length: Int) = later {
        val body = JSONObject().put("position", position).put("length", length)
        request("PUT", "/api/series/$series/episodes/$episode/place", body, 8_000)
    }

    fun markEpisode(series: String, episode: String, watched: Boolean) = later {
        request("PUT", "/api/series/$series/episodes/$episode/watched", JSONObject().put("watched", watched), 8_000)
    }

    fun saveMoviePlace(id: String, position: Int, length: Int) = later {
        request("PUT", "/api/movies/$id/place", JSONObject().put("position", position).put("length", length), 8_000)
    }

    /** No [preset] is Auto. */
    fun savePreset(key: String, preset: Preset?) = later {
        request("PUT", "/api/channels/${URLEncoder.encode(key, "UTF-8")}", JSONObject().put("preset", preset?.name ?: JSONObject.NULL), 8_000)
    }

    fun teams(sport: Sport): List<Team> = parseTeams(request("GET", "/api/sports", null, 15_000), sport)

    /** One favorite team, for the whole house. */
    fun saveTeam(sport: Sport, team: String, on: Boolean) = later {
        request(if (on) "PUT" else "DELETE", "/api/teams/${sport.key}/$team", null, 8_000)
    }

    /** A help on Home that this person doesn't need any more, on any TV. */
    fun hideHelp(help: Help) = later { request("PUT", "/api/helps/${help.key}/hidden", null, 8_000) }

    fun saveFavorite(key: String, on: Boolean) = later {
        request("PUT", "/api/channels/${URLEncoder.encode(key, "UTF-8")}", JSONObject().put("favorite", on), 8_000)
    }

    /** The favorites that show on one screen, in their new order. */
    fun saveFavoriteOrder(keys: List<String>) = later {
        request("PUT", "/api/favorites", JSONObject().put("channels", JSONArray(keys)), 8_000)
    }

    /** Sends the stop counts for one viewing. Losing one only leaves a gap in the history page. */
    fun saveSession(id: String, channel: Channel, preset: Preset, s: Status) = later {
        val body = JSONObject().put("id", id).put("number", channel.key).put("name", channel.name)
            .put("preset", preset.name).put("feed", channel.feed).put("watched", s.watchedSeconds).put("stops", s.stops).put("stopped", s.stoppedSeconds)
        request("POST", "/api/sessions", body, 8_000)
    }

    /** Tells what this TV plays, or that it stopped, for the page on the phone. */
    fun sayPlaying(tv: String, on: OnTv?) = later {
        if (on == null) request("DELETE", "/api/playing/$tv", null, 8_000) else request("PUT", "/api/playing/$tv", on.json(), 8_000)
    }

    /** Tells the version of this app, so the settings page can list what needs an update. */
    fun sayVersion(tv: String) = later {
        request("PUT", "/api/versions/tv", JSONObject().put("tv", tv.take(60)).put("version", BuildConfig.VERSION_NAME), 8_000)
    }

    private fun later(work: () -> Unit) {
        background.execute {
            try {
                work()
            } catch (e: IOException) {
                Log.w(LivePlayer.TAG, "settings server: ${e.message}")
            }
        }
    }

    /**
     * Waits until someone taps the remote on the phone page, or for about 20 seconds. Stopping the wait hangs up, so the
     * page stops showing this TV at once.
     */
    suspend fun taps(tv: String, name: String): List<Tap> = withContext(Dispatchers.IO) {
        val path = "/api/remote/$tv?name=${URLEncoder.encode(name, "UTF-8")}"
        var line: HttpURLConnection? = null
        val hangUp = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                line?.disconnect()
            }
        }
        try {
            parseTaps(request("GET", path, null, 30_000) { line = it })
        } finally {
            hangUp.cancel()
        }
    }

    private fun request(method: String, path: String, body: JSONObject?, readTimeout: Int, onLine: (HttpURLConnection) -> Unit = {}): String {
        val c = try {
            URL(address + withPerson(path, person)).openConnection() as? HttpURLConnection
        } catch (e: IllegalArgumentException) {
            null
        } ?: throw IOException("Not a web address")
        c.requestMethod = method
        c.connectTimeout = 8_000
        c.readTimeout = readTimeout
        c.setRequestProperty("X-IPTV-Me", "1")           // another web page can't send this, so the remote asks for it
        onLine(c)
        try {
            if (body != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            if (c.responseCode != 200) throw ServerSaid(c.responseCode, c.errorStream?.bufferedReader()?.use { it.readText() } ?: "")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private companion object {
        val background = Executors.newSingleThreadExecutor()
    }
}

/** Each request says who is watching, because places, favorites and what kids see differ. */
fun withPerson(path: String, person: String?): String =
    if (person == null) path else "$path${if ('?' in path) '&' else '?'}person=${URLEncoder.encode(person, "UTF-8")}"
