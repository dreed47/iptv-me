package io.github.dreed47.iptvme

import android.app.assist.AssistContent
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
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
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
    private val idle = Idle(SystemClock.elapsedRealtime())
    private var visit by mutableIntStateOf(0)
    private var mic by mutableIntStateOf(0)
    private var held by mutableIntStateOf(0)
    private var press by mutableStateOf<ButtonPress?>(null)      // waits until someone has said who is watching
    private var swallow = false        // the rest of a long press of Back
    private var left = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        readRequest(intent)
        // The TV can start the app again with the old button press.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) readPress(intent)
        // Keep pictures small in memory: the player needs that room for its cushion.
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .memoryCache { MemoryCache.Builder().maxSizeBytes(24L * 1024 * 1024).build() }
                .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("pictures").toOkioPath()).maxSizeBytes(60L * 1024 * 1024).build() }
                .build()
        }
        setContent { MaterialTheme(colorScheme = darkColorScheme()) {
            CompositionLocalProvider(LocalIdle provides idle) {
                // The remote on the phone page. Back doesn't go through the keys: newer Android versions wouldn't pass it on.
                Household(request, visit, mic, held, press, { press = null }, onScreen, untouched, idle) { server ->
                    RemoteControl(server, onScreen, idle, window.decorView, { onBackPressedDispatcher.onBackPressed() }) {
                        press = ButtonPress(ButtonAction.SEARCH, it)
                    }
                }
            }
        } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        idle.touched(SystemClock.elapsedRealtime())
        readRequest(intent)
        readPress(intent)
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
        press = null
        super.onStop()
    }

    /**
     * The TV keeps the mic button for its own assistant, but the assistant asks the app on the screen what it shows.
     * That call is the only sign of the button that an app gets.
     */
    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        idle.touched(SystemClock.elapsedRealtime())
        mic++
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        untouched.touched()
        if (idle.key(event.action == KeyEvent.ACTION_DOWN, event.repeatCount, SystemClock.elapsedRealtime())) return true
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            val down = event.action == KeyEvent.ACTION_DOWN
            if (down && event.repeatCount == 0) swallow = false
            if (down && event.isLongPress && !swallow) {
                swallow = true
                held++
            }
            // Letting go must not also go back a page.
            if (swallow) return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun readRequest(intent: Intent) {
        intent.getStringExtra("channel")?.let { request = it }
    }

    private fun readPress(intent: Intent) {
        press = ButtonAction.of(intent.component?.className)?.let { ButtonPress(it, intent.getStringExtra(CHOICE).orEmpty()) }
    }
}

private enum class Screen { HOME, LIVE, SPORTS, GAMES, TEAM_SPORTS, TEAMS, MOVIES, MOVIE, SERIES, SHOW, EPISODE, SEARCH, UPDATE, NEWS, CAST }

/** A movie or an episode that is on, and where it started. Only an episode has a [show]. */
private data class Film(val feature: Feature, val startSeconds: Int, val show: Series? = null, val episode: Episode? = null)

/** Where the viewer was when they opened the title [opened] from a person's page or from "More like this", so Back returns there. */
private data class Crumb(val screen: Screen, val movieId: String?, val movieFrom: Screen, val showId: String?, val showFrom: Screen, val episodeId: String?, val film: Film?, val playing: Playing?, val cast: CastView?, val opened: String)

/** The time between two episodes. With [ask], find out whether anyone is still there. */
private data class UpNext(val show: Series, val episode: Episode, val ask: Boolean)

private const val AWAY_MILLIS = 5 * 60_000L
private const val YOUTUBE = "com.google.android.youtube.tv"
private const val GUIDE_FRESH_MILLIS = 30 * 60_000L
private const val HOME_RETRY_MILLIS = 15_000L
private const val SEARCH_LETTERS = 2
private const val GAMES_MILLIS = 60_000L         // the settings server keeps its answer this long
private const val TYPING_MILLIS = 500L         // a pause this long means the viewer stopped typing

/** Finds out who is watching, then shows the app for that person. A higher [visit] asks again. */
@Composable
private fun Household(
    request: String?, visit: Int, mic: Int, held: Int, press: ButtonPress?, onPressed: () -> Unit, visible: Boolean, untouched: Untouched,
    idle: Idle, remote: @Composable (Server) -> Unit,
) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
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
    var choosing by remember(visit, address) { mutableStateOf(false) }     // the viewer opened the profiles, so show even a single one
    var updating by remember(visit) { mutableStateOf<Release?>(null) }
    var problem by remember(visit, address) { mutableStateOf("") }

    fun enter(p: Person) {
        asking = null
        choosing = false
        updating = null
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
        if (tried && !choosing && person == null && asking == null) people?.all?.singleOrNull()?.let { pick(it) }
    }
    // A button for one profile. The profile that is open already stays as it is. A button for a profile that is gone, or
    // for none, asks who is watching.
    val wanted = press?.takeIf { it.action == ButtonAction.PROFILE }
    LaunchedEffect(wanted, address, visit) {
        if (wanted == null || address.isEmpty()) return@LaunchedEffect
        changing = false
        if (person == null || person?.id != wanted.words) {
            asking = null
            if (person != null) {
                person = null
                tried = false                        // ask the server again: a profile can have become a kid's
            }
            snapshotFlow { tried && people != null }.first { it }
            people?.find(wanted.words)?.let { pick(it) }
        }
        onPressed()
    }
    val only = people?.all?.singleOrNull()
    BackHandler(choosing && person == null && asking == null && only != null) { only?.let { pick(it) } }
    BackHandler(updating != null) { updating = null }
    BackHandler(changing && address.isNotEmpty()) { changing = false }
    remote(server)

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
                    request, mic, held, press, onPressed, visible, untouched, idle, address, p, alone = !p.kids && everyone?.size == 1,
                    onSwitch = { choosing = true; person = null }, onGone = { person = null }, onAddress = { changing = true },
                )
            }
            waiting != null -> PinScreen(waiting.name, server, onBack = { asking = null }) { enter(waiting) }
            everyone == null || (!tried && !choosing && (everyone.size == 1 || wanted != null)) -> key(problem.isEmpty()) {
                MenuScreen("IPTV Me", if (problem.isEmpty()) emptyList() else listOf("Change address" to { changing = true }), problem.ifEmpty { "Connecting" })
            }
            updating != null -> updating?.let { UpdateScreen(it) { updating = null } }
            else -> key(everyone.map { it.id }) {
                // After the kids, this screen shows nothing about updates, like the rest of their app.
                val check: (suspend () -> String)? = if (locked) null else { {
                    val beta = prefs.getString("config.$last", null)?.let { runCatching { parseConfig(it) }.getOrNull() }?.beta == true
                    val said = withContext(Dispatchers.IO) { Updates.check(context, beta) }
                    if (said == null) updating = Updates.offer()
                    said.orEmpty()
                } }
                WhoScreen(address, everyone, last, problem, onAddress = { changing = true }, onCheck = check) { pick(it) }
            }
        }
        // Without a profile there is nothing to show but the time.
        if (address.isEmpty() || changing || p == null) Screensaver(idle, visible && prefs.getBoolean("screensaver", true), emptyList()) { null }
    }
}

// The names in the menu bar.
const val HOME = "Home"
private const val LIVE = "Live TV"
private const val MOVIES = "Movies"
private const val SERIES = "Series"
private const val SPORTS = "Sports"

private const val LEAVE = "Press Back again to close IPTV Me"

/**
 * The app for one [person]. [alone] means that there is nobody to switch to. [onSwitch] shows the profiles, and [onGone] leaves one that was removed. [mic] counts up with each press of the mic
 * button, and [held] each time Back is held down. [press] is a button that another app passed on, until [onPressed].
 */
@Composable
private fun App(
    request: String?, mic: Int, held: Int, press: ButtonPress?, onPressed: () -> Unit, visible: Boolean, untouched: Untouched, idle: Idle,
    address: String, person: Person, alone: Boolean,
    onSwitch: () -> Unit, onGone: () -> Unit, onAddress: () -> Unit,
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
    var source by remember { mutableStateOf(prefs.getString("source.${person.id}", null).let { s -> Source.entries.find { it.name == s } }) }
    var view by remember { mutableStateOf(prefs.getString("view.${person.id}", null).let { v -> View.entries.find { it.name == v } } ?: View.CHANNELS) }
    var captions by remember { mutableStateOf(prefs.getBoolean("captions", false)) }      // on live channels
    var sport by remember { mutableStateOf(NFL) }
    var watched by remember { mutableStateOf(false) }       // the player opened after the last visit to the menu bar
    var lastGame by remember { mutableStateOf<String?>(null) }
    var gamesFrom by remember { mutableStateOf(Screen.SPORTS) }     // where Back goes from the games
    var gamesFound by remember(server) { mutableStateOf<Map<Sport, Games>?>(null) }    // in every sport, for Sports and the search
    var teamsFrom by remember { mutableStateOf(Screen.GAMES) }      // where Back goes from the teams
    var followFrom by remember { mutableStateOf(Screen.HOME) }      // where Back goes from the sports to follow
    var sportsSpot by remember { mutableStateOf<String?>(null) }    // the game or sport that was chosen on Sports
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
    var picked by remember { mutableStateOf<String?>(null) }     // the search result that was opened last
    var sent by remember { mutableStateOf<ButtonPress?>(null) }         // words from the phone, for an open search page too
    var listening by remember { mutableStateOf(false) }      // the mic button or holding Back asked for an empty text box
    var streaming by remember(server) { mutableStateOf(Streaming()) }
    var note by remember { mutableStateOf("") }              // a short message over whatever is on
    var noteOnTop by remember { mutableStateOf(false) }      // show it over a player too
    var jump by remember { mutableIntStateOf(0) }            // counts up to open a list again from a button on the remote
    var answering by remember { mutableStateOf<Job?>(null) } // what such a button is still looking up
    val scope = rememberCoroutineScope()
    val saves = remember { Mutex() }                         // so two quick presses reach the server in order

    var seriesLibrary by remember(server) { mutableStateOf<SeriesLibrary?>(null) }
    var seriesProblem by remember(server) { mutableStateOf("") }
    var seriesSpotted by remember { mutableStateOf<Spotted?>(null) }
    var showId by remember { mutableStateOf<String?>(null) }
    var showFrom by remember { mutableStateOf(Screen.SERIES) }
    var show by remember(server) { mutableStateOf<Series?>(null) }
    var showProblem by remember { mutableStateOf("") }
    var showReads by remember { mutableIntStateOf(0) }
    var episodeId by remember { mutableStateOf<String?>(null) }
    var upNext by remember { mutableStateOf<UpNext?>(null) }
    // What the provider has for the words typed: for which words, what came back, and how it is going.
    var foundFor by remember(server) { mutableStateOf<String?>(null) }
    var found by remember(server) { mutableStateOf(Streaming()) }
    var searching by remember(server) { mutableStateOf("") }
    // The same for channels from outside the house list.
    var moreFor by remember(server) { mutableStateOf<String?>(null) }
    var more by remember(server) { mutableStateOf(emptyList<Channel>()) }
    var moreSearching by remember(server) { mutableStateOf("") }
    val searched = remember(server) { SearchMemory() }
    val kidsTitles = remember(streaming, kids) { if (kids) streaming.rows.flatMap { it.titles } else emptyList() }
    val movieRows = remember(library, streaming) { pageRows(library?.movies.orEmpty(), library?.mine.orEmpty(), streaming.only<Movie>(), "All movies") }
    val seriesRows = remember(seriesLibrary, streaming) { pageRows(seriesLibrary?.series.orEmpty(), seriesLibrary?.mine.orEmpty(), streaming.only<Series>(), "All series") }
    val book = remember(server) { CastBook() }
    var trail by remember(server) { mutableStateOf(emptyList<Crumb>()) }
    var likeBack by remember { mutableStateOf<String?>(null) }   // the title to return to in "More like this"
    var place by remember { mutableStateOf<Pair<String, Int>?>(null) }     // the last one saved, for coming back to the app
    val busy = playing != null || film != null || upNext != null

    // The phone page shows who is in what plays here.
    val tv = remember { tvName(context) }
    val onTv = if (!visible || config?.playing != true) null else film?.let { f ->
        if (f.show != null && f.episode != null) OnTv.episode(tv, f.show, f.episode) else OnTv.movie(tv, f.feature)
    } ?: playing?.let { OnTv.live(tv, it) }
    var told by remember { mutableStateOf(false) }
    LaunchedEffect(server, onTv) {
        if (onTv == null && told) server.sayPlaying(OnTv.run, null)
        told = onTv != null
        while (onTv != null) {
            server.sayPlaying(OnTv.run, onTv)
            delay(OnTv.EVERY_MILLIS)
        }
    }

    // Read settings again each time the app or a list comes back, never while something plays.
    LaunchedEffect(server, visible, busy, idle.showing) {
        if (!visible || busy) return@LaunchedEffect
        while (true) {
            try {
                val text = withContext(Dispatchers.IO) { server.config() }
                config = parseConfig(text).also { prefs.edit().putBoolean("screensaver", it.settings.screensaver).apply() }
                save("config.${person.id}", text)
                problem = ""
                server.sayVersion(tvName(context))
                break
            } catch (e: IOException) {
                if (e is ServerSaid && e.noSuchPerson) {
                    onGone()                         // removed on the web page
                    break
                }
                problem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                problem = "The settings server sent something this app can't read. Still trying."
            }
            delay(5_000)
        }
    }

    // A newer version of the app, or the notes of this one. Only a button in the menu bar tells about them.
    var offer by remember { mutableStateOf(Updates.offer()) }
    var news by remember { mutableStateOf(Updates.news(context)) }
    val beta = config?.beta == true
    LaunchedEffect(visible, busy, beta) {
        var opened = true
        while (visible && !busy && !kids) {
            val wait = withContext(Dispatchers.IO) { Updates.look(context, opened, beta) }
            opened = false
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

    // The server looks up the listings of a channel after someone adds it. That can take a minute or two.
    val awaited = guide?.let { g -> config?.all?.filter { it.added && it.key !in g }?.map { it.key } }.orEmpty()
    LaunchedEffect(server, visible, awaited) {
        if (!visible || awaited.isEmpty()) return@LaunchedEffect
        var wait = 5_000L
        while (wait < GUIDE_FRESH_MILLIS) {
            delay(wait)
            wait *= 2
            try {
                guide = withContext(Dispatchers.IO) { server.guide() }
            } catch (e: IOException) {
                Log.w(LivePlayer.TAG, "listings: ${e.message}")
            } catch (e: JSONException) {
                Log.w(LivePlayer.TAG, "listings: ${e.message}")
            }
        }
    }

    // Fresh each time Home or the movie list opens. Pictures and plots trickle in after new picks.
    val moviesOn = screen.takeIf { !busy && (it == Screen.HOME || it == Screen.MOVIES || it == Screen.SEARCH) }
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

    val seriesOn = screen.takeIf { !busy && (it == Screen.HOME || it == Screen.SERIES || it == Screen.SEARCH) }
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

    // The streaming rows are extra too: the pages work without them.
    val rowsOn = !busy && screen in listOf(Screen.HOME, Screen.MOVIES, Screen.SERIES)
    LaunchedEffect(server, visible, rowsOn, config?.like) {
        while (visible && rowsOn) {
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

    val searchOn = !busy && screen == Screen.SEARCH
    val wanted = typed.trim()
    LaunchedEffect(server, visible, searchOn, wanted) {
        if (!visible || !searchOn) return@LaunchedEffect
        if (foundFor == wanted) {
            searching = ""
            return@LaunchedEffect
        }
        if (wanted.length < SEARCH_LETTERS) {
            foundFor = null
            found = Streaming()
            searching = if (wanted.isEmpty()) if (kids) "Type the name of a channel, show, movie or series" else "Type the name of a team, channel, show, movie or series" else ""
            return@LaunchedEffect
        }
        if (kids) {                                  // only what is already on their pages
            searching = ""
            return@LaunchedEffect
        }
        searching = "Searching movies and series"
        delay(TYPING_MILLIS)
        while (true) {
            try {
                found = coroutineScope {
                    listOf("movie", "series").map { kind -> async(Dispatchers.IO) { server.search(kind, wanted) } }.awaitAll()
                }.let { all -> Streaming(all.flatMap { it.rows }) }
                foundFor = wanted
                searching = ""
                break
            } catch (e: IOException) {
                searching = "Can't search all movies and series right now. Still trying."
            } catch (e: JSONException) {
                searching = "The settings server sent an answer this app can't read. Still trying."
            }
            delay(5_000)
        }
    }

    // On its own, so a slow or failed search for titles never holds up the channels.
    LaunchedEffect(server, visible, searchOn, wanted) {
        if (!visible || !searchOn) return@LaunchedEffect
        if (moreFor == wanted || wanted.length < SEARCH_LETTERS || kids) {
            if (moreFor != wanted) {
                moreFor = null
                more = emptyList()
            }
            moreSearching = ""
            return@LaunchedEffect
        }
        moreSearching = "Searching channels"
        delay(TYPING_MILLIS)
        while (true) {
            val answer = try {
                withContext(Dispatchers.IO) { server.findChannels(wanted) }
            } catch (e: IOException) {
                null
            } catch (e: JSONException) {
                null
            }
            if (answer != null) {
                more = answer.filter { a -> config?.all?.any { it.key == a.key } != true }      // the viewer's own are in the row above
                moreFor = wanted
                moreSearching = ""
                break
            }
            moreSearching = "Can't search all channels right now. Still trying."
            delay(5_000)
        }
    }

    // A search and a person's page know only the name and picture of a movie, so get the rest when it opens.
    val opened = movieId.takeIf { !busy && screen == Screen.MOVIE && (movieFrom == Screen.SEARCH || movieFrom == Screen.CAST) }
    LaunchedEffect(server, visible, opened) {
        if (!visible || opened == null || (found.movie(opened) ?: book.titles.movie(opened)) == null) return@LaunchedEffect
        try {
            val details = withContext(Dispatchers.IO) { server.movie(opened) }
            found = found.withDetails(details)
            book.titles = book.titles.withDetails(details)
            library = library?.withDetails(details)
        } catch (e: IOException) {
            Log.w(LivePlayer.TAG, "movie details: ${e.message}")
        } catch (e: JSONException) {
            Log.w(LivePlayer.TAG, "movie details: ${e.message}")
        }
    }

    // Titles like the open one. They are extra: without them, the page has no such row.
    val likeThis = if (busy || config?.like != true) null else if (screen == Screen.MOVIE) movieId?.let { false to it } else if (screen == Screen.SHOW) showId?.let { true to it } else null
    LaunchedEffect(server, visible, likeThis) {
        val (series, id) = likeThis ?: return@LaunchedEffect
        val key = likeKey(series, id)
        if (!visible || key in book.likes) return@LaunchedEffect
        try {
            book.likes[key] = withContext(Dispatchers.IO) { server.like(series, id) }
        } catch (e: IOException) {
            Log.w(LivePlayer.TAG, "titles like this: ${e.message}")
        } catch (e: JSONException) {
            Log.w(LivePlayer.TAG, "titles like this: ${e.message}")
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
    /** Opens a title from a person's page or from "More like this". What waits under it stops, and waits at the same place again on the way back. */
    fun openFromCast(t: Title) {
        val waiting = film?.let { f -> f.copy(startSeconds = place?.takeIf { it.first == f.feature.id }?.second ?: f.startSeconds) }
        trail = trail + Crumb(screen, movieId, movieFrom, showId, showFrom, episodeId, waiting, playing, book.view, t.homeKey)
        likeBack = null
        book.opened(t)
        book.view = null
        film = null
        playing = null
        if (t is Series) openShow(t.id, Screen.CAST)
        else {
            movieId = t.id
            movieFrom = Screen.CAST
            screen = Screen.MOVIE
        }
    }
    fun backToCast() {
        val to = trail.last()
        trail = trail.dropLast(1)
        screen = to.screen
        movieId = to.movieId
        movieFrom = to.movieFrom
        if (showId != to.showId) show = null
        showId = to.showId
        showFrom = to.showFrom
        episodeId = to.episodeId
        showReads++
        place = null
        film = to.film
        playing = to.playing
        book.view = to.cast
        likeBack = to.opened.takeIf { to.cast == null }
    }
    fun start(f: Film) {
        place = null
        likeBack = null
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
        watched = true
        save("last.${person.id}", c.key)
        playing = Playing.channel(c)
    }
    fun favorite(c: Channel) {
        val on = config?.all?.find { it.key == c.key }?.favorite != true
        config = config?.withFavorite(c, on)
        if (!busy) note = when {
            c.added -> if (on) "Added ${c.name} to your channels" else "Took ${c.name} off your channels"
            on -> "Added ${c.name} to the end of your favorites"
            else -> "Took ${c.name} off your favorites"
        }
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
        book.withPicked(t, on)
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
        book.withListed(t, listed)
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
    fun setWatched(t: Title, watched: Long) {
        if (t is Series) seriesLibrary = seriesLibrary?.withWatched(t.id, watched) else library = library?.withWatched(t.id, watched)
    }
    /** Takes a title out of "Continue watching". The place in it is kept. */
    fun putAway(t: Title) {
        setWatched(t, 0)
        note = "Removed ${t.title}. Play it again to bring it back."
        scope.launch {
            val saved = saves.withLock { saved { server.putAway(t) } }
            if (!saved) {
                setWatched(t, t.watched)
                note = "Can't remove ${t.title} right now. Try again later."
            }
        }
    }
    LaunchedEffect(note) {
        delay(4_000)
        answering?.join()                                    // "Looking for" stays until there is an answer
        note = ""
        noteOnTop = false
    }
    LaunchedEffect(request, config != null) {
        request?.let { key -> config?.all?.find { it.key == key }?.let { watch(it) } }
    }

    fun openSearch() {
        typed = ""
        searched.clear()
        picked = null
        screen = Screen.SEARCH
    }
    /** Closes whatever plays and any page over it. A movie or an episode keeps its place. */
    fun stopAll() {
        playing = null
        film = null
        upNext = null
        book.view = null
        trail = emptyList()
    }
    // The mic button opens an empty search page. Never while something plays: a slip must not take the show away.
    val micBefore = remember { mic }
    LaunchedEffect(mic) {
        if (mic == micBefore || busy || book.view != null || config == null) return@LaunchedEffect
        if (screen != Screen.SEARCH) openSearch()
        listening = true
    }
    // Holding Back is no slip, so it does the same from everywhere, and stops what plays.
    val heldBefore = remember { held }
    LaunchedEffect(held) {
        if (held == heldBefore || config == null) return@LaunchedEffect
        stopAll()
        openSearch()
        listening = true
    }

    fun say(text: String) {
        note = text
        noteOnTop = true
    }
    suspend fun <T> tryRead(read: () -> T): T? = try {
        withContext(Dispatchers.IO) { read() }
    } catch (e: IOException) {
        Log.w(LivePlayer.TAG, "button: ${e.message}")
        null
    } catch (e: JSONException) {
        Log.w(LivePlayer.TAG, "button: ${e.message}")
        null
    }
    /** Looks something up for a button, then does [then], unless the viewer went on to something else meanwhile. */
    fun <T> lookUp(read: suspend () -> T?, then: (T) -> Unit) {
        fun place() = listOf(screen, playing, film, upNext, book.view)
        val before = place()
        answering = scope.launch {
            val answer = read()
            if (place() != before) return@launch
            if (answer == null) say("Can't reach the settings server. Try again.") else then(answer)
        }
    }
    fun openGuide() {
        // Without channels, the page offers a search instead. Not worth stopping what plays.
        if (config?.all.isNullOrEmpty() && (kids || busy)) return say("No channels yet")
        stopAll()
        watched = false
        view = View.GUIDE
        save("view.${person.id}", view.name)
        jump++
        screen = Screen.LIVE
    }
    suspend fun teamGames(): List<Pair<Sport, Games>> = coroutineScope {
        config?.sports.orEmpty().map { s -> async { tryRead { server.games(s) }?.let { s to it } } }.awaitAll().filterNotNull()
    }
    val gamesOn = searchOn || !busy && screen == Screen.SPORTS
    LaunchedEffect(server, visible, gamesOn, kids) {
        while (visible && gamesOn && !kids) {
            teamGames().ifEmpty { null }?.let { gamesFound = gamesFound.orEmpty() + it }   // one that didn't answer keeps its games
            delay(GAMES_MILLIS)
        }
    }
    /** Plays a game that is on. Any other one shows in the list of its sport. */
    fun openGame(of: TeamGame, from: Screen) {
        if (of.game.live && of.game.playable) playing = Playing.game(of.game)
        else {
            sport = of.sport
            lastGame = of.game.id
            gamesFrom = from
            screen = Screen.GAMES
        }
    }
    fun openTeam() {
        if (kids) return say("Games aren't on a kids profile")
        say("Looking for your teams' games")
        lookUp({ teamGames().ifEmpty { null } }) { found ->
            val current = playing?.title
            val team = teamGame(found, current, Instant.now())
            gamesFound = gamesFound.orEmpty() + found
            if (team == null) {
                val follows = config?.teams.orEmpty().values.any { it.isNotEmpty() }
                say(if (follows) "No game coming up for your teams" else "Choose your teams on the Sports page")
                if (busy) return@lookUp
                stopAll()
                sportsSpot = if (follows) null else TEAMS_SPOT
                screen = Screen.SPORTS
                jump++
                return@lookUp
            }
            val game = team.game
            if (game.live && game.playable) {
                note = ""
                if (game.title == current) return@lookUp say("You're watching ${game.title}")
                stopAll()
                playing = Playing.game(game)
            } else {
                say(if (game.live) "${game.title} is on now, but no channel has it yet" else "Next game: ${game.title}, ${gameTime(game.start, Instant.now())}")
                if (busy) return@lookUp                  // what plays goes on
                stopAll()
            }
            // Your teams, with this game selected. After a game that plays, Back leads there too.
            sportsSpot = team.key
            screen = Screen.SPORTS
            jump++
        }
    }
    fun keepWatching() {
        if (film != null) {                              // already on, maybe under the cast page
            book.view = null
            return
        }
        upNext?.let { return start(it.show, it.episode, it.episode.position) }
        lookUp({
            val (movies, series) = coroutineScope { listOf(async { tryRead { server.movies() } }, async { tryRead { server.series() } }).awaitAll() }
            if (movies !is Library || series !is SeriesLibrary) return@lookUp null
            val t = toResume(movies.movies, series.series)
            listOf(movies, if (t is Series) tryRead { server.series(t.id) } ?: return@lookUp null else t)
        }) { (movies, t) ->
            if (t is Series && t.next != null) {
                stopAll()
                openShow(t.id, Screen.HOME)
                start(t, t.next, t.next.position)
            } else if (t is Movie) {
                stopAll()
                library = movies as Library
                movieId = t.id
                movieFrom = Screen.HOME
                screen = Screen.MOVIE
                start(Film(t.feature, t.position))
            } else say("Nothing to carry on with yet")
        }
    }
    // A button on the remote that the viewer set up in another app, such as Button Guard.
    LaunchedEffect(press, config != null) {
        if (press == null || press.action == ButtonAction.PROFILE || config == null) return@LaunchedEffect
        onPressed()
        answering?.cancel()
        when (press.action) {
            ButtonAction.GUIDE -> openGuide()
            ButtonAction.TEAM -> openTeam()
            ButtonAction.SEARCH -> {
                stopAll()
                openSearch()
                typed = press.words
                sent = if (press.words.isEmpty()) null else press
                listening = press.words.isEmpty()
            }
            ButtonAction.RESUME -> keepWatching()
            ButtonAction.PROFILE -> {}               // it's the household's, see there
        }
    }

    BackHandler(!busy && screen != Screen.HOME) {
        likeBack = null
        val from = if (screen == Screen.MOVIE) movieFrom else if (screen == Screen.SHOW) showFrom else null
        if (from == Screen.CAST && trail.isNotEmpty()) backToCast()
        else screen = when (screen) {
            Screen.GAMES -> gamesFrom
            Screen.TEAMS -> teamsFrom
            Screen.TEAM_SPORTS -> followFrom
            Screen.MOVIE -> movieFrom
            Screen.SHOW -> showFrom
            Screen.EPISODE -> Screen.SHOW
            else -> Screen.HOME
        }
    }
    // One press too many must not close the app. The second press, while the note shows, goes to the TV.
    BackHandler(!busy && screen == Screen.HOME && note != LEAVE) { note = LEAVE }

    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale * (config?.textScale ?: 1f))) { Box(Modifier.fillMaxSize().background(Color(0xFF0B1620))) {
        fun castButton(of: CastOf): (() -> Unit)? = if (config?.cast == true) { { book.open(of) } } else null
        fun likeThese(t: Title) = LikeThese(book.likes[t.homeKey].orEmpty(), likeBack, onList = { list(it) }, onPick = { openFromCast(it) })
        val castPages: @Composable () -> Unit = {
            CastPages(book, server, onOpen = { openFromCast(it) }, onList = { list(it) }, onMissing = { note = "${it.title} isn't available here" })
        }
        val now = playing
        val c = config
        val on = film
        val between = upNext
        if (on != null && c != null) {
            if (visible) {
                // After leaving the app and coming back, carry on from the last saved place.
                val start = remember(on) { place?.takeIf { it.first == on.feature.id }?.second ?: on.startSeconds }
                MoviePlayerScreen(
                    on.feature, start, c.managerUrl, c.settings.language, covered = book.view != null,
                    onCast = castButton(if (on.show != null && on.episode != null) castOf(on.show, on.episode) else CastOf(false, on.feature.id, on.feature.title)),
                    onPlace = { position, length ->
                        val id = on.feature.id
                        place = id to position
                        if (on.show != null) server.saveEpisodePlace(on.show.id, id, position, length)
                        else {
                            val seconds = System.currentTimeMillis() / 1000
                            library = library?.withPlace(id, position, length, seconds)
                            streaming = streaming.withPlace(id, position, length, seconds)
                            found = found.withPlace(id, position, length, seconds)
                            book.titles = book.titles.withPlace(id, position, length, seconds)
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
                castPages()
            }
        } else if (now != null && c != null) {
            if (visible) {
                // What Auto learns while the channel plays waits for the next time, so the picture never restarts by itself.
                val opened = now.option.channel
                val chosen = (c.all.find { it.key == opened.key } ?: opened).preset
                val channel = if (opened.preset == chosen) opened else opened.copy(preset = chosen)
                val preset = if (channel.number == Playing.GAME) gamePreset else channel.preset(c.settings)
                PlayerScreen(
                    now, channel, c, preset, server,
                    shows = if (now.isGame) emptyList() else guide?.get(channel.key) ?: emptyList(),
                    guide ?: emptyMap(),
                    onPreset = { p ->
                        if (channel.number == Playing.GAME) {
                            gamePreset = p ?: c.settings.defaultPreset
                            save("preset.games", gamePreset.name)
                        } else if (c.all.none { it.key == channel.key }) {      // found, not added: only for now
                            playing = Playing.channel(channel.copy(preset = p))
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
                    onPick = { watch(it) },
                    covered = book.view != null,
                    onCast = if (c.liveCast) { { book.open(castOf(channel, it)) } } else null,
                )
                castPages()
            }
        } else if (between != null) {
            if (visible) UpNextScreen(
                between.show, between.episode, between.ask,
                onPlay = { start(between.show, between.episode, between.episode.position) }, onStop = { upNext = null },
            )
        } else {
            // One place in the menu bar: a newer version goes before the notes of this one.
            val update = if (kids) null else offer?.let { "Update to ${it.version}" to { screen = Screen.UPDATE } }
                ?: news?.let { "What's new" to { screen = Screen.NEWS } }
            val content: @Composable () -> Unit = { when (screen) {
                Screen.HOME -> {
                    val warning = problem.ifEmpty { if (c != null && !kids && newer(NEEDS_SERVER, c.version)) "The settings server is older than this app. Update it: see the settings page." else "" }
                    val notices = listOfNotNull(if (problem.isNotEmpty() && !kids) "Change address" to onAddress else null)
                    if (c == null) {
                        val items = listOfNotNull(update) + notices + listOfNotNull(if (!alone) "Switch profile" to onSwitch else null)
                        // A new key puts the focus on the first button when the list goes from empty to full.
                        key(items.isEmpty()) { MenuScreen(if (alone) "IPTV Me" else person.name, items, warning.ifEmpty { "Connecting" }) }
                    } else key(homeVisit, c.all.isEmpty()) {
                        val listed = watchlist(library?.movies ?: emptyList(), seriesLibrary?.series ?: emptyList())
                        HomeScreen(
                        notices, warning, c, guide ?: emptyMap(), last, continueWatching(library?.movies ?: emptyList(), seriesLibrary?.series ?: emptyList()),
                        listed, streaming, helpsNow(c, listed.isNotEmpty(), streaming.rows.isNotEmpty()), address,
                        noChannels(c.managerOk, kids, address), if (kids || !c.managerOk) null else ::openSearch, onTop = { homeVisit++ }, onChannel = { watch(it) },
                        onFavorite = if (kids) null else { { dropOrKeep(it) } }, onOrder = ::order, onList = { list(it) }, onPutAway = ::putAway,
                        onTeams = { followFrom = Screen.HOME; screen = Screen.TEAM_SPORTS },
                        onHide = {
                            config = config?.let { now -> now.copy(helps = now.helps - it) }
                            server.hideHelp(it)
                        },
                    ) {
                        if (it is Series) openShow(it.id, Screen.HOME)
                        else {
                            movieId = it.id
                            movieFrom = Screen.HOME
                            screen = Screen.MOVIE
                        }
                    } }
                }
                Screen.LIVE -> if (c != null) key(jump) { LiveTvScreen(
                    c, guide, source, view, last.takeIf { watched }, small, noChannels(c.managerOk, kids, address), if (kids || !c.managerOk) null else ::openSearch,
                    onShow = { from, how ->
                        source = from
                        view = how
                        save("source.${person.id}", from.name)
                        save("view.${person.id}", how.name)
                    },
                    onSmall = {
                        small = it
                        save("blocks", if (it) "small" else "large")
                    },
                    onFavorite = if (kids) null else { { favorite(it) } }, onOrder = ::order,
                ) { watch(it) } }
                Screen.UPDATE -> offer?.let { UpdateScreen(it) { screen = Screen.HOME } }
                Screen.NEWS -> news?.let {
                    MenuScreen("What's new in ${it.version}", listOf("OK" to {
                        Updates.newsSeen(context)
                        news = null
                        screen = Screen.HOME
                    }), it.notes)
                }
                Screen.SPORTS -> key(jump) { SportsScreen(
                    c?.sports ?: listOf(NFL), gamesFound, c?.teams.orEmpty().values.any { it.isNotEmpty() }, sportsSpot,
                    onTeams = { sportsSpot = TEAMS_SPOT; followFrom = Screen.SPORTS; screen = Screen.TEAM_SPORTS },
                    onGame = {
                        sportsSpot = it.key
                        openGame(it, Screen.SPORTS)
                    },
                ) {
                    sportsSpot = it.key
                    sport = it
                    gamesFrom = Screen.SPORTS
                    screen = Screen.GAMES
                } }
                Screen.TEAM_SPORTS -> MenuScreen("Which sport do you follow?", c?.sports.orEmpty().map { it.name to { sport = it; teamsFrom = Screen.TEAM_SPORTS; screen = Screen.TEAMS } }, top = 8.dp)
                Screen.TEAMS -> TeamsScreen(server, sport, c?.teams?.get(sport.key).orEmpty()) { code, on ->
                    config = config?.withTeam(sport, code, on)
                    server.saveTeam(sport, code, on)
                }
                Screen.GAMES -> key(jump) { GamesScreen(server, sport, lastGame, gamesFrom == Screen.SEARCH, onTeams = { teamsFrom = Screen.GAMES; screen = Screen.TEAMS }) { g ->
                    lastGame = g.id
                    playing = Playing.game(g)
                } }
                Screen.MOVIES -> key(library == null) {
                    TitlesScreen("Movies", library?.let { movieRows }, streaming.credit, library?.ok != false, libraryProblem, spotted, onList = { list(it) }, onPutAway = ::putAway) {
                        spotted = it
                        movieId = it.id
                        movieFrom = Screen.MOVIES
                        screen = Screen.MOVIE
                    }
                }
                Screen.SEARCH -> if (c != null) SearchScreen(
                    if (kids) emptyList() else remember(gamesFound) { gamesFound.orEmpty().flatMap { (sport, games) -> games.games.map { TeamGame(sport, it) } } },
                    c.all, guide ?: emptyMap(), withFound(library?.mine.orEmpty(), kidsTitles.filterIsInstance<Movie>()),
                    withFound(seriesLibrary?.mine.orEmpty(), kidsTitles.filterIsInstance<Series>()),
                    if (kids) emptyList() else found.rows.flatMap { it.titles }, foundFor,
                    more, moreFor, if (kids) null else { { favorite(it) } }, searched, searching.ifEmpty { moreSearching }, typed, picked, sent, onSent = { sent = null }, listening, onListening = { listening = false },
                    onType = { typed = it }, onPick = { picked = it }, onList = { list(it) },
                    onGame = { openGame(it, Screen.SEARCH) },
                    onChannel = { watch(it) },
                ) {
                    if (it is Series) openShow(it.id, Screen.SEARCH)
                    else {
                        movieId = it.id
                        movieFrom = Screen.SEARCH
                        screen = Screen.MOVIE
                    }
                }
                Screen.MOVIE -> {
                    val fromRow = streaming.movie(movieId) ?: found.movie(movieId) ?: book.titles.movie(movieId)
                    val movie = library?.movies?.find { it.id == movieId }?.let { it.copy(id4k = it.id4k ?: fromRow?.id4k) } ?: fromRow
                    if (movie == null) MenuScreen("Movies", emptyList(), "This movie is no longer in your list")
                    else key(movie.id) { MovieScreen(movie, onList = { list(movie) }, onLibrary = if (kids) null else { { share(movie) } }, onCast = castButton(castOf(movie)), like = likeThese(movie)) { feature, seconds -> start(Film(feature, seconds)) } }
                }
                Screen.SERIES -> key(seriesLibrary == null) {
                    TitlesScreen(
                        "Series", seriesLibrary?.let { seriesRows }, streaming.credit, seriesLibrary?.ok != false, seriesProblem, seriesSpotted,
                        onList = { list(it) }, onPutAway = ::putAway,
                    ) {
                        seriesSpotted = it
                        openShow(it.id, Screen.SERIES)
                    }
                }
                Screen.CAST -> {}                    // only a place to come from, see openFromCast
                Screen.SHOW, Screen.EPISODE -> {
                    val s = show
                    val episode = s?.episodes?.find { it.id == episodeId }
                    if (s == null) {
                        MenuScreen(seriesLibrary?.series?.find { it.id == showId }?.title ?: "Series", emptyList(), showProblem.ifEmpty { "Getting the episodes" })
                    } else if (screen == Screen.EPISODE && episode != null) {
                        EpisodeScreen(s, episode, onCast = castButton(castOf(s, episode)), onPlay = { start(s, episode, it) }) { watched ->
                            server.markEpisode(s.id, episode.id, watched)
                            showReads++
                        }
                    } else key(s.id) {
                        SeriesScreen(s, episode, onList = { list(s) }, onLibrary = if (kids) null else { { share(s) } }, onCast = castButton(castOf(s)), like = likeThese(s), onPlay = { e, seconds -> start(s, e, seconds) }) {
                            episodeId = it.id
                            screen = Screen.EPISODE
                        }
                    }
                }
            } }
            // Titles and updates have the whole screen. Without settings there is nothing to go to yet.
            val current = when (screen) {
                Screen.HOME -> HOME
                Screen.LIVE -> LIVE
                Screen.MOVIES -> MOVIES
                Screen.SERIES -> SERIES
                Screen.SPORTS, Screen.GAMES, Screen.TEAM_SPORTS, Screen.TEAMS -> SPORTS
                Screen.SEARCH -> SEARCH
                else -> null
            }
            if (book.view != null) castPages()
            else if (c == null || current == null) content()
            else BarPage(
                listOfNotNull(
                    Tab(HOME) { if (screen == Screen.HOME) homeVisit++ else screen = Screen.HOME },
                    if (!kids || c.all.isNotEmpty()) Tab(LIVE) { watched = false; screen = Screen.LIVE } else null,
                    if (!kids) Tab(SPORTS) { sportsSpot = null; screen = Screen.SPORTS } else null,
                    if (!kids || movieRows.isNotEmpty()) Tab(MOVIES) { screen = Screen.MOVIES } else null,
                    if (!kids || seriesRows.isNotEmpty()) Tab(SERIES) { screen = Screen.SERIES } else null,
                    if (kids && c.settings.kidsYouTube) Tab("YouTube", follows = false) { if (!context.openApp(YOUTUBE)) note = "This TV has no YouTube app" } else null,
                    Tab(SEARCH, follows = false) {
                        if (screen != Screen.SEARCH) {
                            listening = false
                            openSearch()
                        }
                    },
                ),
                current, within = screen in listOf(Screen.GAMES, Screen.TEAM_SPORTS, Screen.TEAMS), update, ProfileButton(person.name, person.picture?.let { address + it }, onSwitch),
            ) { content() }
        }
        if (note.isNotEmpty() && (!busy || book.view != null || noteOnTop)) Text(
            note, Modifier.align(Alignment.BottomCenter).padding(bottom = 32.dp)
                .background(Color(0xF01C2C3A), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp),
            white, 20.sp,
        )
        // The question whether anyone is still there can wait for a long time.
        Screensaver(
            idle, visible && playing == null && film == null && upNext?.ask != false && config?.settings?.screensaver != false,
            library?.mine.orEmpty() + seriesLibrary?.mine.orEmpty(),
        ) { if (kids) null else gameLine(teamGame(teamGames(), null, Instant.now()), Instant.now()) }
    } }
}

private fun Context.openApp(name: String): Boolean {
    val start = packageManager.getLeanbackLaunchIntentForPackage(name) ?: packageManager.getLaunchIntentForPackage(name) ?: return false
    startActivity(start)
    return true
}
