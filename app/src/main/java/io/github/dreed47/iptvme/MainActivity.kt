package io.github.dreed47.iptvme


import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.darkColorScheme
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okio.Path.Companion.toOkioPath
import org.json.JSONException

class MainActivity : ComponentActivity() {
    /** Lets a test start a channel directly: am start ... --es channel 72 (or ant:8.1) */
    private var request by mutableStateOf<String?>(null)
    private var onScreen by mutableStateOf(true)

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
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { App(request, onScreen) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readRequest(intent)
    }

    override fun onStart() { super.onStart(); onScreen = true }

    /** Leaving the app closes the stream, which frees the provider connection for Plex and Jellyfin. */
    override fun onStop() { onScreen = false; super.onStop() }

    private fun readRequest(intent: Intent) {
        intent.getStringExtra("channel")?.let { request = it }
    }
}

private enum class Screen { HOME, ANTENNA, IPTV, GUIDE, ANTENNA_GUIDE, IPTV_GUIDE, SPORTS, NFL, MOVIES, MOVIE, MOVIE_SEARCH, ADDRESS }

/** A movie that is on, and where it started. */
private data class Film(val movie: Movie, val startSeconds: Int)

private const val GUIDE_FRESH_MILLIS = 30 * 60_000L

@Composable
private fun App(request: String?, visible: Boolean) {
    val prefs = LocalContext.current.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun save(key: String, value: String) = prefs.edit().putString(key, value).apply()

    var address by remember { mutableStateOf(prefs.getString("server", null) ?: fullAddress(BuildConfig.SERVER)) }
    val server = remember(address) { Server(address) }
    var config by remember { mutableStateOf(prefs.getString("config", null)?.let { runCatching { parseConfig(it) }.getOrNull() }) }
    var problem by remember { mutableStateOf("") }
    var screen by remember { mutableStateOf(if (address.isEmpty()) Screen.ADDRESS else Screen.HOME) }
    var playing by remember { mutableStateOf<Playing?>(null) }
    var last by remember { mutableStateOf(prefs.getString("last", null)) }
    var lastGame by remember { mutableStateOf<String?>(null) }
    var gamePreset by remember {
        mutableStateOf(Preset.entries.find { it.name == prefs.getString("preset.games", null) } ?: Preset.SMOOTH)
    }

    var library by remember(server) { mutableStateOf<Library?>(null) }
    var libraryProblem by remember(server) { mutableStateOf("") }
    var film by remember { mutableStateOf<Film?>(null) }
    var spotted by remember { mutableStateOf<Spotted?>(null) }
    var movieId by remember { mutableStateOf<String?>(null) }
    var movieFrom by remember { mutableStateOf(Screen.MOVIES) }
    var typed by remember { mutableStateOf("") }
    val busy = playing != null || film != null

    // Read settings again each time the app or a list comes back, never while something plays.
    LaunchedEffect(server, visible, busy) {
        if (!visible || busy || address.isEmpty()) return@LaunchedEffect
        while (true) {
            try {
                val text = withContext(Dispatchers.IO) { server.config() }
                config = parseConfig(text)
                save("config", text)
                problem = ""
                break
            } catch (e: IOException) {
                problem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                problem = "The settings server sent something this app can't read. Still trying."
            }
            delay(5_000)                             // the TV's network can take a while after it wakes
        }
    }

    // Listings are extra: without them, channels still show and play.
    var guide by remember(server) { mutableStateOf<Guide?>(null) }
    var guideRead by remember(server) { mutableLongStateOf(0) }
    LaunchedEffect(server, visible) {
        while (visible && address.isNotEmpty()) {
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

    // Fresh each time the movie list opens. Pictures and plots trickle in after new picks.
    LaunchedEffect(server, visible, screen == Screen.MOVIES && film == null) {
        if (!visible || screen != Screen.MOVIES || film != null) return@LaunchedEffect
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
            delay(5_000)
        }
    }

    fun watch(c: Channel) {
        last = c.key
        save("last", c.key)
        playing = Playing.channel(c)
    }
    LaunchedEffect(request, config != null) {
        request?.let { key -> config?.all?.find { it.key == key }?.let { watch(it) } }
    }

    BackHandler(!busy && screen != Screen.HOME && address.isNotEmpty()) {
        screen = when (screen) {
            Screen.NFL -> Screen.SPORTS
            Screen.MOVIE -> movieFrom
            Screen.MOVIE_SEARCH -> Screen.MOVIES
            Screen.ANTENNA_GUIDE, Screen.IPTV_GUIDE -> if (config?.antenna.isNullOrEmpty().not()) Screen.GUIDE else Screen.HOME
            else -> Screen.HOME
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B1620))) {
        val now = playing
        val c = config
        val on = film
        if (on != null && c != null) {
            if (visible) {
                // After leaving the app and coming back, carry on from the last saved place.
                val start = remember(on) { library?.movies?.find { it.id == on.movie.id && it.watched > on.movie.watched }?.position ?: on.startSeconds }
                MoviePlayerScreen(
                    on.movie, start, c.managerUrl,
                    onPlace = { position, length ->
                        library = library?.withPlace(on.movie.id, position, length, System.currentTimeMillis() / 1000)
                        server.saveMoviePlace(on.movie.id, position, length)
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
                    onOther = { playing = now.copy(index = (now.index + 1) % now.options.size) },
                    onClose = { playing = null },
                    onStep = { step ->
                        val list = c.listOf(channel)
                        val i = list.indexOfFirst { it.key == channel.key }
                        if (!now.isGame && i >= 0) watch(list[(i + step).mod(list.size)])
                    },
                )
            }
        } else when (screen) {
            Screen.HOME -> {
                val lastChannel = c?.all?.find { it.key == last }
                val items = listOfNotNull(
                    lastChannel?.let { ch -> "Watch ${ch.name}" to { watch(ch) } },
                    if (c != null && c.antenna.isNotEmpty()) "Antenna" to { screen = Screen.ANTENNA } else null,
                    if (c != null) "IPTV" to { screen = Screen.IPTV } else null,
                    if (c != null) "Movies" to { screen = Screen.MOVIES } else null,
                    if (c != null) "Guide" to { screen = if (c.antenna.isNotEmpty()) Screen.GUIDE else Screen.IPTV_GUIDE } else null,
                    if (c != null) "Games" to { screen = Screen.SPORTS } else null,
                    if (problem.isNotEmpty()) "Change address" to { screen = Screen.ADDRESS } else null,
                )
                // A new key puts the focus on the first button when the list goes from empty to full.
                key(c != null, items.isEmpty()) { MenuScreen("IPTV Me", items, problem.ifEmpty { if (c == null) "Connecting" else "" }) }
            }
            Screen.ANTENNA, Screen.IPTV -> {
                val (title, list) = if (screen == Screen.ANTENNA) "Antenna" to c?.antenna else "IPTV" to c?.channels
                if (list.isNullOrEmpty()) MenuScreen(title, emptyList(), "No channels. Choose them at $address")
                else ChannelGrid(title, list, guide ?: emptyMap(), last) { watch(it) }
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
            Screen.SPORTS -> MenuScreen("Games", listOf("NFL" to { screen = Screen.NFL }))
            Screen.NFL -> GamesScreen(server, lastGame) { g ->
                lastGame = g.id
                playing = Playing.game(g)
            }
            Screen.MOVIES -> key(library == null) {
                MoviesScreen(library, libraryProblem, spotted, onSearch = { typed = ""; movieId = null; screen = Screen.MOVIE_SEARCH }) {
                    spotted = it
                    movieId = it.movie
                    movieFrom = Screen.MOVIES
                    screen = Screen.MOVIE
                }
            }
            Screen.MOVIE_SEARCH -> MovieSearchScreen(library?.movies ?: emptyList(), typed, movieId, { typed = it }) {
                movieId = it.id
                movieFrom = Screen.MOVIE_SEARCH
                screen = Screen.MOVIE
            }
            Screen.MOVIE -> {
                val movie = library?.movies?.find { it.id == movieId }
                if (movie == null) MenuScreen("Movies", emptyList(), "This movie is no longer in your list")
                else MovieScreen(movie) { start -> film = Film(movie, start) }
            }
            Screen.ADDRESS -> AddressScreen(address) { a, text ->
                save("server", a)
                save("config", text)
                address = a
                config = parseConfig(text)
                problem = ""
                screen = Screen.HOME
            }
        }
    }
}
