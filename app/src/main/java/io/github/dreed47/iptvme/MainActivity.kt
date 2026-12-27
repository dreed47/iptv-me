package io.github.dreed47.iptvme

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import org.json.JSONException

class MainActivity : ComponentActivity() {
    /** Lets a test start a channel directly: am start ... --es channel 72 (or ant:8.1) */
    private var request by mutableStateOf<String?>(null)
    private var onScreen by mutableStateOf(true)
    private val untouched = Untouched()
    private var visit by mutableIntStateOf(0)
    private var left = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        readRequest(intent)
        // Keep pictures small in memory: the player needs that room for its cushion.
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .memoryCache { MemoryCache.Builder().maxSizeBytes(24L * 1024 * 1024).build() }
                .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("pictures").toOkioPath()).maxSizeBytes(60L * 1024 * 1024).build() }
                .build()
        }
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { Household(request, visit, onScreen, untouched) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readRequest(intent)
    }

    /** After a while away, someone else may be watching, so ask again. A quick look at another app carries on. */
    override fun onStart() {
        super.onStart()
        if (left > 0 && SystemClock.elapsedRealtime() - left > AWAY_MILLIS) visit++
        onScreen = true
    }

    /** Leaving the app closes the stream, which frees the provider connection for other players. */
    override fun onStop() {
        left = SystemClock.elapsedRealtime()
        onScreen = false
        super.onStop()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        untouched.touched()
        return super.dispatchKeyEvent(event)
    }

    private fun readRequest(intent: Intent) {
        intent.getStringExtra("channel")?.let { request = it }
    }
}

private enum class Screen { HOME, ANTENNA, IPTV, GUIDE, ANTENNA_GUIDE, IPTV_GUIDE, SPORTS, GAMES, MOVIES, MOVIE, MOVIE_SEARCH, SERIES, SHOW, EPISODE, SERIES_SEARCH, UPDATE, NEWS }

/** A movie or an episode that is on, and where it started. Only an episode has a [show]. */
private data class Film(val feature: Feature, val startSeconds: Int, val show: Series? = null, val episode: Episode? = null)

/** The time between two episodes. With [ask], find out whether anyone is still there. */
private data class UpNext(val show: Series, val episode: Episode, val ask: Boolean)

private const val AWAY_MILLIS = 5 * 60_000L
private const val YOUTUBE = "com.google.android.youtube.tv"
private const val GUIDE_FRESH_MILLIS = 30 * 60_000L
private const val HOME_RETRY_MILLIS = 15_000L
private const val SEARCH_LETTERS = 2
private const val SEARCH_PAUSE_MILLIS = 600L

/** Finds out who is watching, then shows the app for that person. A higher [visit] asks again. */
@Composable
private fun Household(request: String?, visit: Int, visible: Boolean, untouched: Untouched) {
    val prefs = LocalContext.current.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var address by remember { mutableStateOf(prefs.getString("server", null) ?: fullAddress(BuildConfig.SERVER)) }
    var changing by remember { mutableStateOf(false) }
    val server = remember(address) { Server(address) }
    var people by remember { mutableStateOf(prefs.getString("people", null)?.let { runCatching { parsePeople(it) }.getOrNull() }) }
    var last by remember { mutableStateOf(prefs.getString("person", null)) }
    var locked by remember { mutableStateOf(prefs.getBoolean("locked", false)) }
    // A test that starts a channel goes on as the last person.
    var person by remember(visit) { mutableStateOf(if (request != null && visit == 0) people?.find(last) else null) }
    var asking by remember(visit) { mutableStateOf<Person?>(null) }        // who waits for the PIN
    var tried by remember(visit, address) { mutableStateOf(false) }
    var problem by remember(visit, address) { mutableStateOf("") }

    fun enter(p: Person) {
        asking = null
        person = p
        last = p.id
        locked = p.kids
        prefs.edit().putString("person", p.id).putBoolean("locked", p.kids).apply()
    }
    fun pick(p: Person) = if (people?.needsPin(p, locked) == true) asking = p else enter(p)

    LaunchedEffect(server, visible, visit, person == null) {
        if (!visible || person != null || address.isEmpty()) return@LaunchedEffect
        while (true) {
            try {
                val text = withContext(Dispatchers.IO) { server.people() }
                people = parsePeople(text)
                prefs.edit().putString("people", text).apply()
                problem = ""
                tried = true
                break
            } catch (e: IOException) {
                problem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                problem = "The settings server sent something this app can't read. Still trying."
            }
            tried = true
            delay(5_000)                             // the TV's network can take a while after it wakes
        }
    }
    // With one person there is nothing to ask.
    LaunchedEffect(people, tried, person == null) {
        if (tried && person == null && asking == null) people?.all?.singleOrNull()?.let { pick(it) }
    }
    BackHandler(changing && address.isNotEmpty()) { changing = false }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B1620))) {
        val p = person
        val waiting = asking
        val everyone = people?.all
        when {
            address.isEmpty() || changing -> AddressScreen(address) { a ->
                if (a != address) {                  // nothing kept from another server fits this one
                    prefs.edit().clear().putBoolean("locked", locked).putString("server", a).apply()
                    people = null
                    person = null
                    last = null
                    address = a
                }
                changing = false
            }
            p != null -> key(p.id, address, visit) {
                App(
                    request, visible, untouched, address, p, alone = !p.kids && everyone?.size == 1,
                    onSwitch = { person = null }, onAddress = { changing = true },
                )
            }
            waiting != null -> PinScreen(waiting.name, server, onBack = { asking = null }) { enter(waiting) }
            everyone == null || (everyone.size == 1 && !tried) -> key(problem.isEmpty()) {
                MenuScreen("IPTV Me", if (problem.isEmpty()) emptyList() else listOf("Change address" to { changing = true }), problem.ifEmpty { "Connecting" })
            }
            else -> key(everyone.map { it.id }) { WhoScreen(address, everyone, last, problem, onAddress = { changing = true }) { pick(it) } }
        }
    }
}

private const val LEAVE = "Press Back again to close IPTV Me"

/** The app for one [person]. [alone] means that there is nobody to switch to. */
@Composable
private fun App(
    request: String?, visible: Boolean, untouched: Untouched, address: String, person: Person, alone: Boolean,
    onSwitch: () -> Unit, onAddress: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun save(key: String, value: String) = prefs.edit().putString(key, value).apply()

    val kids = person.kids
    val server = remember { Server(address, person.id) }
    var config by remember { mutableStateOf(prefs.getString("config.${person.id}", null)?.let { runCatching { parseConfig(it) }.getOrNull() }) }
    var problem by remember { mutableStateOf("") }
    var screen by remember { mutableStateOf(Screen.HOME) }
    var playing by remember { mutableStateOf<Playing?>(null) }
    var last by remember { mutableStateOf(prefs.getString("last.${person.id}", null)) }
    var small by remember { mutableStateOf(prefs.getString("blocks", null) != "large") }
    var captions by remember { mutableStateOf(prefs.getBoolean("captions", false)) }      // on live channels
    var sport by remember { mutableStateOf(NFL) }
    var lastGame by remember { mutableStateOf<String?>(null) }
    var gamePreset by remember {
        mutableStateOf(Preset.entries.find { it.name == prefs.getString("preset.games", null) } ?: Preset.SMOOTH)
    }

    var homeVisit by remember { mutableIntStateOf(0) }       // counts up to open the home screen again, at the top
    var library by remember(server) { mutableStateOf<Library?>(null) }
    var libraryProblem by remember(server) { mutableStateOf("") }
    var film by remember { mutableStateOf<Film?>(null) }
    var spotted by remember { mutableStateOf<Spotted?>(null) }
    var movieId by remember { mutableStateOf<String?>(null) }
    var movieFrom by remember { mutableStateOf(Screen.MOVIES) }
    var typed by remember { mutableStateOf("") }
    var streaming by remember(server) { mutableStateOf(Streaming()) }
    var note by remember { mutableStateOf("") }              // a short message over whatever is on
    val scope = rememberCoroutineScope()
    val saves = remember { Mutex() }                         // so two quick presses reach the server in order

    var seriesLibrary by remember(server) { mutableStateOf<SeriesLibrary?>(null) }
    var seriesProblem by remember(server) { mutableStateOf("") }
    var seriesSpotted by remember { mutableStateOf<Spotted?>(null) }
    var seriesTyped by remember { mutableStateOf("") }
    var showId by remember { mutableStateOf<String?>(null) }
    var showFrom by remember { mutableStateOf(Screen.SERIES) }
    var show by remember(server) { mutableStateOf<Series?>(null) }
    var showProblem by remember { mutableStateOf("") }
    var showReads by remember { mutableIntStateOf(0) }
    var episodeId by remember { mutableStateOf<String?>(null) }
    var upNext by remember { mutableStateOf<UpNext?>(null) }
    // What the provider has for the words typed: for which search, what came back, and how it is going.
    var foundFor by remember(server) { mutableStateOf<Pair<Screen, String>?>(null) }
    var found by remember(server) { mutableStateOf(Streaming()) }
    var searching by remember(server) { mutableStateOf("") }
    var place by remember { mutableStateOf<Pair<String, Int>?>(null) }     // the last one saved, for coming back to the app
    val busy = playing != null || film != null || upNext != null

    // Read settings again each time the app or a list comes back, never while something plays.
    LaunchedEffect(server, visible, busy) {
        if (!visible || busy) return@LaunchedEffect
        while (true) {
            try {
                val text = withContext(Dispatchers.IO) { server.config() }
                config = parseConfig(text)
                save("config.${person.id}", text)
                problem = ""
                break
            } catch (e: IOException) {
                if (e is ServerSaid && e.noSuchPerson) {
                    onSwitch()                       // removed on the web page
                    break
                }
                problem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                problem = "The settings server sent something this app can't read. Still trying."
            }
            delay(5_000)
        }
    }

    // A newer version of the app. Only a button on the home screen tells about it.
    var offer by remember { mutableStateOf(Updates.offer()) }
    var news by remember { mutableStateOf(Updates.news(context)) }
    LaunchedEffect(visible, busy) {
        while (visible && !busy && !kids) {
            val wait = withContext(Dispatchers.IO) { Updates.look(context) }
            offer = Updates.offer()
            news = Updates.news(context)
            delay(wait)
        }
    }

    // Listings are extra: without them, channels still show and play.
    var guide by remember(server) { mutableStateOf<Guide?>(null) }
    var guideRead by remember(server) { mutableLongStateOf(0) }
    LaunchedEffect(server, visible) {
        while (visible) {
            val age = SystemClock.elapsedRealtime() - guideRead
            if (guide != null && age < GUIDE_FRESH_MILLIS) {
                delay(GUIDE_FRESH_MILLIS - age)
                continue
            }
            try {
                guide = withContext(Dispatchers.IO) { server.guide() }
                guideRead = SystemClock.elapsedRealtime()
            } catch (e: IOException) {
                Log.w(LivePlayer.TAG, "listings: ${e.message}")
                delay(15_000)
            } catch (e: JSONException) {
                Log.w(LivePlayer.TAG, "listings: ${e.message}")
                delay(15_000)
            }
        }
    }

    // Fresh each time Home or the movie list opens. Pictures and plots trickle in after new picks.
    val moviesOn = screen.takeIf { !busy && (it == Screen.HOME || it == Screen.MOVIES) }
    LaunchedEffect(server, visible, moviesOn) {
        if (!visible || moviesOn == null) return@LaunchedEffect
        while (true) {
            try {
                library = withContext(Dispatchers.IO) { server.movies() }
                libraryProblem = ""
            } catch (e: IOException) {
                libraryProblem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                libraryProblem = "The settings server sent a movie list this app can't read. Still trying."
            }
            if (libraryProblem.isEmpty() && library?.ok == true && library?.loading == false) break
            delay(if (moviesOn == Screen.HOME) HOME_RETRY_MILLIS else 5_000)
        }
    }

    val seriesOn = screen.takeIf { !busy && (it == Screen.HOME || it == Screen.SERIES) }
    LaunchedEffect(server, visible, seriesOn) {
        if (!visible || seriesOn == null) return@LaunchedEffect
        while (true) {
            try {
                seriesLibrary = withContext(Dispatchers.IO) { server.series() }
                seriesProblem = ""
            } catch (e: IOException) {
                seriesProblem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                seriesProblem = "The settings server sent a series list this app can't read. Still trying."
            }
            if (seriesProblem.isEmpty() && seriesLibrary?.ok == true && seriesLibrary?.loading == false) break
            delay(if (seriesOn == Screen.HOME) HOME_RETRY_MILLIS else 5_000)
        }
    }

    // The streaming rows are extra too: Home works without them.
    LaunchedEffect(server, visible, moviesOn == Screen.HOME) {
        while (visible && moviesOn == Screen.HOME) {
            try {
                streaming = withContext(Dispatchers.IO) { server.streaming() }
                if (!streaming.loading) break
            } catch (e: IOException) {
                Log.w(LivePlayer.TAG, "streaming rows: ${e.message}")
            } catch (e: JSONException) {
                Log.w(LivePlayer.TAG, "streaming rows: ${e.message}")
            }
            delay(HOME_RETRY_MILLIS)
        }
    }

    val searchOn = screen.takeIf { !busy && (it == Screen.MOVIE_SEARCH || it == Screen.SERIES_SEARCH) }
    val wanted = (if (searchOn == Screen.SERIES_SEARCH) seriesTyped else typed).trim()
    LaunchedEffect(server, visible, searchOn, wanted) {
        if (!visible || searchOn == null || foundFor == searchOn to wanted) return@LaunchedEffect
        foundFor = null
        found = Streaming()
        if (wanted.length < SEARCH_LETTERS) {
            searching = "Type part of a title"
            return@LaunchedEffect
        }
        searching = "Searching everything"
        delay(SEARCH_PAUSE_MILLIS)                   // until the typing stops
        while (true) {
            try {
                found = withContext(Dispatchers.IO) { server.search(if (searchOn == Screen.SERIES_SEARCH) "series" else "movie", wanted) }
                foundFor = searchOn to wanted
                searching = ""
                break
            } catch (e: IOException) {
                searching = "Can't search everything right now. Still trying."
            } catch (e: JSONException) {
                searching = "The settings server sent an answer this app can't read. Still trying."
            }
            delay(5_000)
        }
    }

    // A search knows only the name and picture of a movie, so get the rest when it opens.
    val opened = movieId.takeIf { !busy && screen == Screen.MOVIE && movieFrom == Screen.MOVIE_SEARCH }
    LaunchedEffect(server, visible, opened) {
        if (!visible || opened == null || found.movie(opened) == null) return@LaunchedEffect
        try {
            val details = withContext(Dispatchers.IO) { server.movie(opened) }
            found = found.withDetails(details)
            library = library?.withDetails(details)
        } catch (e: IOException) {
            Log.w(LivePlayer.TAG, "movie details: ${e.message}")
        } catch (e: JSONException) {
            Log.w(LivePlayer.TAG, "movie details: ${e.message}")
        }
    }

    // One series with its episodes: on opening it, after watching, and after marking an episode.
    val onShow = !busy && (screen == Screen.SHOW || screen == Screen.EPISODE)
    LaunchedEffect(server, visible, onShow, showId, showReads) {
        val id = showId
        if (!visible || !onShow || id == null) return@LaunchedEffect
        while (true) {
            try {
                val read = withContext(Dispatchers.IO) { server.series(id) }
                show = read
                seriesLibrary = seriesLibrary?.with(read)
                showProblem = ""
                break
            } catch (e: IOException) {
                showProblem = "Can't get the episodes. Still trying."
            } catch (e: JSONException) {
                showProblem = "The settings server sent episodes this app can't read. Still trying."
            }
            delay(5_000)
        }
    }

    fun openShow(id: String, from: Screen) {
        showId = id
        showFrom = from
        show = null
        showProblem = ""
        episodeId = null
        screen = Screen.SHOW
    }
    fun start(f: Film) {
        place = null
        upNext = null
        film = f
        if (f.show != null) {                        // afterwards, the series opens on its next episode
            show = null
            episodeId = null
            screen = Screen.SHOW
        }
    }
    fun start(s: Series, e: Episode, seconds: Int) = start(Film(s.feature(e), seconds, s, e))

    fun watch(c: Channel) {
        last = c.key
        save("last.${person.id}", c.key)
        playing = Playing.channel(c)
    }
    fun favorite(c: Channel) {
        val on = config?.all?.find { it.key == c.key }?.favorite != true
        config = config?.withFavorite(c.key, on)
        if (!busy) note = if (on) "Added ${c.name} to the end of your favorites" else "Took ${c.name} off your favorites"
        server.saveFavorite(c.key, on)
    }
    fun order(keys: List<String>) {
        config = config?.withFavoriteOrder(keys)
        server.saveFavoriteOrder(keys)
    }
    /** On the home screen, a channel that is no longer a favorite leaves, even when it was the last one watched. */
    fun dropOrKeep(c: Channel) {
        favorite(c)
        if (c.favorite && c.key == last) {
            last = null
            save("last.${person.id}", "")
        }
    }
    fun setPicked(t: Title, on: Boolean) {
        streaming = streaming.withPicked(t, on)
        found = found.withPicked(t, on)
        if (t is Series) {
            seriesLibrary = seriesLibrary?.withPicked(t.id, on)
            show = show?.let { if (it.id == t.id) it.copy(picked = on) else it }
        } else library = library?.withPicked(t.id, on)
    }
    suspend fun saved(save: () -> Unit) = try {
        withContext(Dispatchers.IO) { save() }
        true
    } catch (e: IOException) {
        false
    }
    /** Adds a title to the library that everyone shares, or removes it. */
    fun share(t: Title) {
        val on = !t.picked
        setPicked(t, on)
        note = if (on) "Adding ${t.title} to the shared library" else "Removing ${t.title} from the shared library"
        scope.launch {
            val saved = saves.withLock { saved { server.savePicked(t, on) } }
            setPicked(t, on == saved)                // again: a list read meanwhile can still have the old answer
            note = if (!saved) "Can't change the shared library right now. Try again later."
                else if (on) "Added ${t.title} to the shared library" else "Removed ${t.title} from the shared library"
        }
    }
    fun setListed(t: Title, listed: Long) {
        streaming = streaming.withListed(t, listed)
        found = found.withListed(t, listed)
        if (t is Series) {
            seriesLibrary = seriesLibrary?.withListed(t, listed)
            show = show?.let { if (it.id == t.id) it.copy(listed = listed) else it }
        } else if (t is Movie) library = library?.withListed(t, listed)
    }
    /** Puts a title on this viewer's watchlist, or takes it off. */
    fun list(t: Title) {
        val listed = if (t.listed > 0) 0 else System.currentTimeMillis() / 1000
        setListed(t, listed)
        note = if (listed > 0) "Added ${t.title} to your watchlist" else "Took ${t.title} off your watchlist"
        scope.launch {
            val saved = saves.withLock { saved { server.saveListed(t, listed > 0) } }
            if (!saved) {
                setListed(t, t.listed)
                note = "Can't change your watchlist right now. Try again later."
            }
        }
    }
    LaunchedEffect(note) {
        delay(4_000)
        note = ""
    }
    LaunchedEffect(request, config != null) {
        request?.let { key -> config?.all?.find { it.key == key }?.let { watch(it) } }
    }

    BackHandler(!busy && screen != Screen.HOME) {
        screen = when (screen) {
            Screen.GAMES -> Screen.SPORTS
            Screen.MOVIE -> movieFrom
            Screen.MOVIE_SEARCH -> Screen.MOVIES
            Screen.SHOW -> showFrom
            Screen.EPISODE -> Screen.SHOW
            Screen.SERIES_SEARCH -> Screen.SERIES
            Screen.ANTENNA_GUIDE, Screen.IPTV_GUIDE -> if (config?.antenna.isNullOrEmpty().not()) Screen.GUIDE else Screen.HOME
            else -> Screen.HOME
        }
    }
    // One press too many must not close the app. The second press, while the note shows, goes to the TV.
    BackHandler(!busy && screen == Screen.HOME && note != LEAVE) { note = LEAVE }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B1620))) {
        val now = playing
        val c = config
        val on = film
        val between = upNext
        if (on != null && c != null) {
            if (visible) {
                // After leaving the app and coming back, carry on from the last saved place.
                val start = remember(on) { place?.takeIf { it.first == on.feature.id }?.second ?: on.startSeconds }
                MoviePlayerScreen(
                    on.feature, start, c.managerUrl, c.settings.language,
                    onPlace = { position, length ->
                        val id = on.feature.id
                        place = id to position
                        if (on.show != null) server.saveEpisodePlace(on.show.id, id, position, length)
                        else {
                            val seconds = System.currentTimeMillis() / 1000
                            library = library?.withPlace(id, position, length, seconds)
                            streaming = streaming.withPlace(id, position, length, seconds)
                            found = found.withPlace(id, position, length, seconds)
                            server.saveMoviePlace(id, position, length)
                        }
                    },
                    onEnd = {
                        film = null
                        if (on.show != null && on.episode != null) {
                            val ask = untouched.episodeEnded()
                            upNext = on.show.after(on.episode)?.let { UpNext(on.show, it, ask) }
                        }
                    },
                    onClose = { film = null },
                )
            }
        } else if (now != null && c != null) {
            if (visible) {
                val channel = now.option.channel
                val preset = when {
                    channel.number == Playing.GAME -> gamePreset
                    else -> (c.all.find { it.key == channel.key } ?: channel).preset(c.settings)
                }
                PlayerScreen(
                    now, c, preset, server,
                    shows = if (now.isGame) emptyList() else guide?.get(channel.key) ?: emptyList(),
                    onPreset = { p ->
                        if (channel.number == Playing.GAME) {
                            gamePreset = p
                            save("preset.games", p.name)
                        } else {
                            config = c.withPreset(channel.key, p)
                            server.savePreset(channel.key, p)
                        }
                    },
                    captions,
                    onCaptions = {
                        captions = it
                        prefs.edit().putBoolean("captions", it).apply()
                    },
                    onFavorite = if (kids) null else { { favorite(channel) } },
                    onOther = { playing = now.copy(index = (now.index + 1) % now.options.size) },
                    onClose = { playing = null },
                    onStep = { step ->
                        val list = c.listOf(channel)
                        val i = list.indexOfFirst { it.key == channel.key }
                        if (!now.isGame && i >= 0) watch(list[(i + step).mod(list.size)])
                    },
                )
            }
        } else if (between != null) {
            if (visible) UpNextScreen(
                between.show, between.episode, between.ask,
                onPlay = { start(between.show, between.episode, between.episode.position) }, onStop = { upNext = null },
            )
        } else when (screen) {
            Screen.HOME -> {
                val items = listOfNotNull(
                    if (c != null && c.antenna.isNotEmpty()) "Antenna" to { screen = Screen.ANTENNA } else null,
                    if (c != null && (!kids || c.channels.isNotEmpty())) "IPTV" to { screen = Screen.IPTV } else null,
                    if (c != null && (!kids || !library?.mine.isNullOrEmpty())) "Movies" to { screen = Screen.MOVIES } else null,
                    if (c != null && (!kids || !seriesLibrary?.mine.isNullOrEmpty())) "Series" to { screen = Screen.SERIES } else null,
                    if (c != null && (!kids || c.all.isNotEmpty())) "Guide" to { screen = if (c.antenna.isNotEmpty()) Screen.GUIDE else Screen.IPTV_GUIDE } else null,
                    if (c != null && !kids) "Games" to { screen = Screen.SPORTS } else null,
                    if (c != null && kids && c.settings.kidsYouTube) "YouTube" to { if (!context.openApp(YOUTUBE)) note = "This TV has no YouTube app" } else null,
                    if (!kids) offer?.let { "Update to ${it.version}" to { screen = Screen.UPDATE } } else null,
                    if (!kids) news?.let { "What's new" to { screen = Screen.NEWS } } else null,
                    if (!alone) "Switch profile" to onSwitch else null,
                    if (problem.isNotEmpty() && !kids) "Change address" to onAddress else null,
                )
                val problem = problem.ifEmpty { if (c != null && !kids && newer(NEEDS_SERVER, c.version)) "The settings server is older than this app. Update it: see the settings page." else "" }
                // A new key puts the focus on the first button when the list goes from empty to full.
                if (c == null) key(items.isEmpty()) { MenuScreen(if (alone) "IPTV Me" else person.name, items, problem.ifEmpty { "Connecting" }) }
                else key(homeVisit) { HomeScreen(
                    if (alone) "IPTV Me" else person.name, items, problem, c, guide ?: emptyMap(), last, continueWatching(library?.movies ?: emptyList(), seriesLibrary?.series ?: emptyList()),
                    watchlist(library?.movies ?: emptyList(), seriesLibrary?.series ?: emptyList()), streaming, onTop = { homeVisit++ }, onChannel = { watch(it) },
                    onFavorite = if (kids) null else { { dropOrKeep(it) } }, onOrder = ::order, onList = { list(it) },
                ) {
                    if (it is Series) openShow(it.id, Screen.HOME)
                    else {
                        movieId = it.id
                        movieFrom = Screen.HOME
                        screen = Screen.MOVIE
                    }
                } }
            }
            Screen.ANTENNA, Screen.IPTV -> {
                val (title, list) = if (screen == Screen.ANTENNA) "Antenna" to c?.antenna else "IPTV" to c?.channels
                if (list.isNullOrEmpty()) MenuScreen(title, emptyList(), "No channels. Choose them at $address")
                else ChannelGrid(
                    title, list, guide ?: emptyMap(), last, small,
                    onSmall = {
                        small = it
                        save("blocks", if (it) "small" else "large")
                    },
                    onFavorite = if (kids) null else { { favorite(it) } }, onOrder = ::order,
                ) { watch(it) }
            }
            Screen.UPDATE -> offer?.let { UpdateScreen(it) { screen = Screen.HOME } }
            Screen.NEWS -> news?.let {
                MenuScreen("What's new in ${it.version}", listOf("OK" to {
                    Updates.newsSeen(context)
                    news = null
                    screen = Screen.HOME
                }), it.notes)
            }
            Screen.GUIDE -> MenuScreen(
                "Guide", listOf("Antenna" to { screen = Screen.ANTENNA_GUIDE }, "IPTV" to { screen = Screen.IPTV_GUIDE }),
            )
            Screen.ANTENNA_GUIDE, Screen.IPTV_GUIDE -> {
                val (title, list) = if (screen == Screen.ANTENNA_GUIDE) "Antenna" to c?.antenna else "IPTV" to c?.channels
                val shows = guide
                when {
                    list.isNullOrEmpty() -> MenuScreen(title, emptyList(), "No channels. Choose them at $address")
                    shows == null -> MenuScreen("$title guide", emptyList(), "Getting the listings")
                    else -> GuideScreen(title, list, shows, last) { watch(it) }
                }
            }
            Screen.SPORTS -> {
                val sports = c?.sports ?: listOf(NFL)
                MenuScreen("Games", sports.map { it.name to { sport = it; screen = Screen.GAMES } }, start = sports.indexOf(sport).coerceAtLeast(0))
            }
            Screen.GAMES -> GamesScreen(server, sport, lastGame) { g ->
                lastGame = g.id
                playing = Playing.game(g)
            }
            Screen.MOVIES -> key(library == null) {
                TitlesScreen("Movies", library?.mine, library?.ok != false, libraryProblem, spotted, onSearch = if (kids) null else { { typed = ""; movieId = null; screen = Screen.MOVIE_SEARCH } }, onList = { list(it) }) {
                    spotted = it
                    movieId = it.id
                    movieFrom = Screen.MOVIES
                    screen = Screen.MOVIE
                }
            }
            Screen.MOVIE_SEARCH -> TitleSearchScreen(
                "Movies", library?.mine ?: emptyList(), found.rows.flatMap { it.titles }.filterIsInstance<Movie>(), searching, typed, movieId,
                onType = { typed = it }, onList = { list(it) },
            ) {
                movieId = it.id
                movieFrom = Screen.MOVIE_SEARCH
                screen = Screen.MOVIE
            }
            Screen.MOVIE -> {
                val fromRow = streaming.movie(movieId) ?: found.movie(movieId)
                val movie = library?.movies?.find { it.id == movieId }?.let { it.copy(id4k = it.id4k ?: fromRow?.id4k) } ?: fromRow
                if (movie == null) MenuScreen("Movies", emptyList(), "This movie is no longer in your list")
                else MovieScreen(movie, onList = { list(movie) }, onLibrary = if (kids) null else { { share(movie) } }) { feature, seconds -> start(Film(feature, seconds)) }
            }
            Screen.SERIES -> key(seriesLibrary == null) {
                TitlesScreen(
                    "Series", seriesLibrary?.mine, seriesLibrary?.ok != false, seriesProblem, seriesSpotted,
                    onSearch = if (kids) null else { { seriesTyped = ""; showId = null; screen = Screen.SERIES_SEARCH } }, onList = { list(it) },
                ) {
                    seriesSpotted = it
                    openShow(it.id, Screen.SERIES)
                }
            }
            Screen.SERIES_SEARCH -> TitleSearchScreen(
                "Series", seriesLibrary?.mine ?: emptyList(), found.rows.flatMap { it.titles }.filterIsInstance<Series>(), searching, seriesTyped, showId,
                onType = { seriesTyped = it }, onList = { list(it) },
            ) {
                openShow(it.id, Screen.SERIES_SEARCH)
            }
            Screen.SHOW, Screen.EPISODE -> {
                val s = show
                val episode = s?.episodes?.find { it.id == episodeId }
                if (s == null) {
                    MenuScreen(seriesLibrary?.series?.find { it.id == showId }?.title ?: "Series", emptyList(), showProblem.ifEmpty { "Getting the episodes" })
                } else if (screen == Screen.EPISODE && episode != null) {
                    EpisodeScreen(s, episode, onPlay = { start(s, episode, it) }) { watched ->
                        server.markEpisode(s.id, episode.id, watched)
                        showReads++
                    }
                } else {
                    SeriesScreen(s, episode, onList = { list(s) }, onLibrary = if (kids) null else { { share(s) } }, onPlay = { e, seconds -> start(s, e, seconds) }) {
                        episodeId = it.id
                        screen = Screen.EPISODE
                    }
                }
            }
        }
        if (note.isNotEmpty() && !busy) Text(
            note, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp)
                .background(Color(0xF01C2C3A), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp),
            white, 20.sp,
        )
    }
}

private fun Context.openApp(name: String): Boolean {
    val start = packageManager.getLeanbackLaunchIntentForPackage(name) ?: packageManager.getLaunchIntentForPackage(name) ?: return false
    startActivity(start)
    return true
}
