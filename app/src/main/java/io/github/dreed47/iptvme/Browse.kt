package io.github.dreed47.iptvme

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException

val white = Color(0xFFF2F2F2)
val quiet = Color(0xFFB4C0CA)
val gold = Color(0xFFFFC83D)

/** The mark on a favorite. Its own dark backing keeps it bright on a tile with the focus, which is light. */
@Composable
fun Star(modifier: Modifier = Modifier) {
    Text("★", modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xE6101418)).padding(horizontal = 4.dp), gold, 17.sp, lineHeight = 20.sp)
}

/** [text] with each star and check mark in gold, for text on a dark background. */
fun marked(text: String) = buildAnnotatedString {
    text.forEach { if (it == '★' || it == '✓') withStyle(SpanStyle(gold, fontWeight = FontWeight.Bold)) { append(it) } else append(it) }
}

/** While the viewer is [away] from the top of a long page, Back runs [toTop]. At the top, Back leaves the page as usual. */
@Composable
fun BackToTop(away: Boolean, toTop: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    BackHandler(away) { scope.launch { toTop() } }
}

/** Gives the focus to the item for this requester as soon as its list has drawn it. Gives up after about a second. */
suspend fun FocusRequester.requestSoon() {
    repeat(2) { withFrameNanos { } }
    repeat(60) {
        if (runCatching { requestFocus() }.getOrDefault(false)) return
        withFrameNanos { }
    }
}

/** The [height] of a box with lines of text in it, for the text size that the viewer chose. */
@Composable
fun tall(height: Int): Dp = (height * LocalDensity.current.fontScale.coerceAtLeast(1f)).dp

/** One screen of big buttons in a column. [note] tells the viewer about a problem. */
@Composable
fun MenuScreen(title: String, items: List<Pair<String, () -> Unit>>, note: String = "", start: Int = 0, top: Dp = 28.dp) {
    val focus = remember { FocusRequester() }
    val firstButton = remember { FocusRequester() }
    val state = rememberScrollState()
    BackToTop(state.canScrollBackward) {
        state.scrollTo(0)
        firstButton.requestSoon()
    }
    Column(Modifier.fillMaxSize().verticalScroll(state).padding(start = 48.dp, end = 48.dp, top = top, bottom = 28.dp), Arrangement.spacedBy(12.dp)) {
        Text(title, color = white, fontSize = 32.sp)
        if (note.isNotEmpty()) Text(note, color = quiet, fontSize = 22.sp)
        items.forEachIndexed { i, (label, action) ->
            Button(onClick = action, Modifier.width(520.dp).then(if (i == start) Modifier.focusRequester(focus) else Modifier).then(if (i == 0) Modifier.focusRequester(firstButton) else Modifier)) {
                Text(label, Modifier.padding(vertical = 6.dp), fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    // A lone button can get the focus before it can show it. Letting go first makes it light up.
    val manager = LocalFocusManager.current
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (items.size == 1) manager.clearFocus(true)
        focus.requestSoon()
    }
}

/** What a viewer without channels reads, and what to do about it. */
fun noChannels(managerOk: Boolean, kids: Boolean, address: String) = when {
    kids -> "No channels yet. A grown-up can add them: open $address and choose Preferences."
    managerOk -> "No channels yet. Search for a channel to start. Hold OK on one to keep it."
    else -> "IPTV Manager doesn't answer. To check its address, open $address and choose Preferences, then System."
}

/** What Home explains now. First things first: nothing before there is a channel. Each goes away when it is in use. */
fun helpsNow(config: Config, listed: Boolean, streaming: Boolean): List<Help> = if (config.all.isEmpty()) emptyList() else config.helps.filter {
    when (it) {
        Help.WATCHLIST -> !listed
        Help.STREAMING -> !streaming
        Help.TEAMS -> config.teams.values.all { codes -> codes.isEmpty() }
    }
}

/** A block on Home that explains something, until the viewer hides it. [onOpen] goes to the place where they can do it. */
@Composable
fun HelpBlock(help: Help, address: String, modifier: Modifier, onOpen: (() -> Unit)?, onHide: () -> Unit) {
    val (title, text) = when (help) {
        Help.WATCHLIST -> "Your watchlist" to "Want to save a movie or series for later? Hold OK on it. It then waits for you here."
        Help.STREAMING -> "Popular on Netflix, Prime Video and others" to
            "Rows with what's popular can show here. They need a free key. On your phone, open $address, choose Preferences, then TV app, and find Streaming rows."
        Help.TEAMS -> "Your teams" to "Tell IPTV Me which teams you follow. Their games then come first on the Sports page."
    }
    Row(
        modifier.padding(horizontal = 48.dp).fillMaxWidth().background(Color(0xFF1C2C3A), RoundedCornerShape(14.dp)).padding(horizontal = 24.dp, vertical = 16.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = white, fontSize = 22.sp)
            Text(text, Modifier.padding(top = 4.dp), quiet, 18.sp)
        }
        if (onOpen != null) Button(onOpen) { Text("Choose teams", fontSize = 18.sp) }
        Button(onHide) { Text(if (onOpen == null) "OK, hide this" else "Hide this", fontSize = 18.sp) }
    }
}

/** In place of the channels when there are none: the [text], and a way to find the first one. */
@Composable
fun NoChannels(text: String, onSearch: (() -> Unit)?, button: Modifier) {
    Column(Modifier.padding(horizontal = 48.dp, vertical = 10.dp), Arrangement.spacedBy(14.dp)) {
        Text(text, color = quiet, fontSize = 22.sp)
        if (onSearch != null) Button(onSearch, button) { Text("Search for a channel", Modifier.padding(vertical = 4.dp), fontSize = 20.sp) }
    }
}

@Composable
fun ChannelGrid(
    all: List<Channel>, guide: Guide, last: String?, small: Boolean,
    inside: Boolean, onLeave: () -> Unit,
    onFavorite: ((Channel) -> Unit)?, onOrder: (List<String>) -> Unit, onPick: (Channel) -> Unit,
) {
    val moving = remember { Moving() }
    var asked by remember { mutableStateOf<Channel?>(null) }        // the favorite whose menu is open
    val channels = moving.arrange(all.favoritesFirst())
    val favorites = all.count { it.favorite }
    val columns = if (small) 4 else 2
    // The channel that gets the focus: first the one watched last, later the neighbor of one that moved away.
    var aim by remember { mutableStateOf((channels.find { it.key == last } ?: channels[0]).key) }
    val state = rememberLazyGridState(gridStart(channels.indexOfFirst { it.key == aim }.coerceAtLeast(0), favorites, channels.size, columns))
    val focusManager = LocalFocusManager.current
    val leaving = remember { Leaving(focusManager) }
    val now = rememberNow()
    val focus = remember { FocusRequester() }
    BackToTop(inside) {
        onLeave()
        state.scrollToItem(0)
    }
    BackHandler(moving.channel != null) {
        val back = all.favoritesFirst().indexOfFirst { it.key == moving.channel?.key }.coerceAtLeast(0)
        moving.cancel()
        state.requestScrollToItem(gridStart(back, favorites, channels.size, columns))
    }
    LaunchedEffect(moving.channel, moving.order) {
        moving.channel?.let { state.animateScrollToItem(gridStart(moving.order.indexOf(it.key), favorites, channels.size, columns)) }
    }
    var added by remember { mutableIntStateOf(0) }
    fun stay() = state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
    // The channel moves to the other part right away. The list and the focus go with a new favorite, to the
    // end of the favorites. After a favorite leaves, they stay where they are.
    fun change(c: Channel) {
        if (!c.favorite) {
            aim = c.key
            added++
            state.requestScrollToItem(gridStart(favorites, favorites + 1, channels.size, columns))
            onFavorite?.invoke(c)
            return
        }
        val part = channels.filter { it.favorite == c.favorite }
        val i = part.indexOfFirst { it.key == c.key }
        (part.getOrNull(i + 1) ?: part.getOrNull(i - 1) ?: channels.find { it.key != c.key })?.let { aim = it.key }
        stay()
        onFavorite?.invoke(c)
    }
    asked?.let { c ->
        FavoriteMenu(
            c, onMove = if (favorites > 1) { { aim = c.key; moving.start(c, channels.take(favorites)) } } else null,
            onRemove = { change(c) }, onClose = { asked = null },
        )
    }
    Column(Modifier.padding(horizontal = 48.dp)) {
        if (onFavorite != null) Text(
            marked(moving.hint ?: "Hold OK on a channel to add, move or remove a favorite ★"),
            Modifier.padding(top = 2.dp), if (moving.channel == null) quiet else white, 16.sp, maxLines = 1,
        )
        LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.fillMaxSize()
                .onPreviewKeyEvent { moving.press(it, columns, ::stay, onOrder) || leaving.swallow(it) },
            state,
            PaddingValues(top = 10.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (small) 10.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(if (small) 10.dp else 18.dp),
        ) {
            fun part(list: List<Channel>) = items(list, key = { it.key }) { c ->
                val moves = if (moving.channel == null) Modifier else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                val modifier = (if (c.key == aim) Modifier.focusRequester(focus) else Modifier).then(moves).held(c.key == moving.channel?.key)
                val hold: (() -> Unit)? = if (onFavorite == null) null else {
                    {
                        if (c.favorite) asked = c
                        else {
                            leaving.hold()
                            change(c)
                        }
                    }
                }
                if (small) SmallChannelTile(c, guide, now, modifier, hold) { onPick(c) }
                else ChannelTile(c, guide, now, modifier, hold) { onPick(c) }
            }
            if (split(favorites, channels.size)) {
                item(key = "favorites", span = { GridItemSpan(maxLineSpan) }) { Text("Favorites", color = quiet, fontSize = 20.sp) }
                part(channels.take(favorites))
                item(key = "others", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.padding(top = 6.dp)) {
                        Box(Modifier.fillMaxWidth().height(1.dp).background(quiet))
                        Text("All channels", Modifier.padding(top = 10.dp), quiet, 20.sp)
                    }
                }
                part(channels.drop(favorites))
            } else part(channels)
        }
    }
    // A list that opens under the menus, with no channel to go back to, leaves the focus there.
    var wait by remember { mutableStateOf(last == null) }
    LaunchedEffect(aim, added) { if (wait) wait = false else focus.requestSoon() }
}

/** Headings help only when there are both favorites and other channels. */
private fun split(favorites: Int, all: Int) = favorites in 1 until all

/** The first item to show, so channel [start] is on the second line. Each heading is an item too. */
fun gridStart(start: Int, favorites: Int, all: Int, columns: Int): Int {
    val split = split(favorites, all)
    val other = split && start >= favorites
    val column = (if (other) start - favorites else start) % columns
    val item = start - column + (if (split) 1 else 0) + (if (other) 1 else 0)
    return (item - 1).coerceAtLeast(0)
}

/** What a tile says when nothing is known to be on. An added channel whose listings are still on their way has no entry in the guide. */
fun Channel.underName(guide: Guide) = listOfNotNull(tag, "No guide".takeIf { added && guide[key]?.isEmpty() == true }).joinToString(" · ")

/** One channel: its picture, and what is on now and next. A star marks a favorite. */
@Composable
fun ChannelTile(c: Channel, guide: Guide, now: Long, modifier: Modifier, onHold: (() -> Unit)?, onPick: () -> Unit) {
    Button(
        onClick = onPick, modifier.previewed(c).height(tall(100)), onLongClick = onHold,
        shape = ButtonDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ButtonDefaults.scale(focusedScale = 1.03f),
        contentPadding = PaddingValues(8.dp),
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            ChannelPicture(c, 96.dp, 64.dp, c.favorite && onHold != null)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                val (show, next) = (guide[c.key] ?: emptyList()).nowAndNext(now)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(c.label, Modifier.weight(1f, fill = false), fontSize = 16.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    PoorMark(c)
                }
                if (show != null) {
                    Text(show.title, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Until ${clock(show.end)}", fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1)
                } else if (c.underName(guide).isNotEmpty()) Text(c.underName(guide), fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (next != null) {
                    // With nothing on now, there is no "Until" above to say when this starts.
                    val at = if (show?.end == next.start) "" else " at ${clock(next.start)}"
                    Text("Next$at: ${next.title}", fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

val Grade.Level.color get() = when (this) {
    Grade.Level.GOOD -> Color(0xFF4CC26A)
    Grade.Level.FAIR -> Color(0xFFF2C230)
    Grade.Level.POOR -> Color(0xFFFF6B57)
    Grade.Level.NONE -> quiet
}

/** Warns before a viewer picks a channel that keeps stopping. The other grades are on the player's More menu. */
@Composable
private fun PoorMark(c: Channel) {
    if (c.grade?.level != Grade.Level.POOR) return
    Text(
        Grade.Level.POOR.label, Modifier.padding(start = 8.dp).clip(RoundedCornerShape(5.dp)).background(Color(0xFFB3261E)).padding(horizontal = 6.dp),
        color = white, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1,
    )
}

/** One channel in less room: no times, and nothing about what is next. */
@Composable
fun SmallChannelTile(c: Channel, guide: Guide, now: Long, modifier: Modifier, onHold: (() -> Unit)?, onPick: () -> Unit) {
    Button(
        onClick = onPick, modifier.previewed(c).height(tall(60)).fillMaxWidth(), onLongClick = onHold,
        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ButtonDefaults.scale(focusedScale = 1.04f),
        contentPadding = PaddingValues(6.dp),
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            ChannelPicture(c, 54.dp, 40.dp, c.favorite && onHold != null)
            Column(Modifier.padding(start = 8.dp).weight(1f)) {
                val (show, _) = (guide[c.key] ?: emptyList()).nowAndNext(now)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        c.label, Modifier.weight(1f, fill = false), fontSize = 14.sp, lineHeight = 17.sp,
                        maxLines = if (show == null) 2 else 1, overflow = TextOverflow.Ellipsis,
                    )
                    PoorMark(c)
                }
                if (show != null) Text(show.title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The channel's logo or poster, whole, on a tile of one size. Shows the network or a letter until it loads. */
@Composable
fun ChannelPicture(c: Channel, width: Dp, height: Dp, star: Boolean = false) {
    var loaded by remember(c.image) { mutableStateOf(false) }
    Box(Modifier.size(width, height).clip(RoundedCornerShape(8.dp)).background(Color(0xFF46525E)), Alignment.Center) {
        if (!loaded) Text(c.badge, color = white, fontSize = 22.sp, maxLines = 1)
        if (c.image != null) {
            AsyncImage(rememberPicture(c.image), null, Modifier.fillMaxSize().padding(3.dp), onSuccess = { loaded = true })
        }
        if (star) Star(Modifier.align(Alignment.TopStart))
    }
}

/** Some picture hosts refuse anything that doesn't look like a browser. */
@Composable
fun rememberPicture(url: String): ImageRequest {
    val context = LocalContext.current
    return remember(url) { pictureRequest(context, url) }
}

fun pictureRequest(context: Context, url: String): ImageRequest = ImageRequest.Builder(context).data(url)
    .httpHeaders(NetworkHeaders.Builder().set("User-Agent", "Mozilla/5.0").build()).build()

/**
 * Reads the schedule again every minute, so "Live now" stays true while the list is open.
 * With [found], a game from the search opened the page, and Back returns to the search at once.
 */
@Composable
fun GamesScreen(server: Server, sport: Sport, last: String?, found: Boolean, onTeams: () -> Unit, onPick: (Game) -> Unit) {
    var games by remember { mutableStateOf<Games?>(null) }
    var problem by remember { mutableStateOf("") }
    LaunchedEffect(server, sport) {
        while (true) {
            try {
                games = withContext(Dispatchers.IO) { server.games(sport) }
                problem = games?.problem ?: ""
            } catch (e: IOException) {
                problem = "Can't reach the settings server. Still trying."
            } catch (e: JSONException) {
                problem = "The settings server sent a game list this app can't read."
            }
            delay(if (games == null) 5_000 else 60_000)
        }
    }
    val list = games?.games ?: emptyList()
    val idle = games?.idle ?: emptyList()
    val mine = list.count { it.mine }           // these come first, then the favorite teams with no game today
    val rows = list.take(mine) + idle + list.drop(mine)
    val start = rows.indexOfFirst { it is Game && it.id == last }.coerceAtLeast(0)
    val focus = remember { FocusRequester() }
    Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 8.dp)) {
        val teams = remember { FocusRequester() }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("${sport.name} games", color = white, fontSize = 26.sp)
            Button(onTeams, Modifier.focusRequester(teams)) { Text("Choose your teams", fontSize = 18.sp) }
        }
        val alone = rows.isEmpty() && (games != null || problem.isNotEmpty())
        LaunchedEffect(alone) { if (alone) teams.requestSoon() }
        when {
            problem.isNotEmpty() -> Text(problem, Modifier.padding(top = 12.dp), quiet, 22.sp)
            games == null -> Text("Finding games", Modifier.padding(top = 12.dp), quiet, 22.sp)
            list.isEmpty() -> Text("No games in the next few days", Modifier.padding(top = 12.dp), quiet, 22.sp)
        }
        if (rows.isNotEmpty()) {
            val top = remember { FocusRequester() }
            val state = rememberLazyListState((start - 2).coerceAtLeast(0))
            BackToTop(state.canScrollBackward && !found) {
                state.scrollToItem(0)
                top.requestSoon()
            }
            LazyColumn(
                Modifier.fillMaxSize(), state,
                PaddingValues(top = 12.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(rows, key = { _, r -> if (r is Game) r.id else "idle $r" }) { i, g ->
                    val modifier = Modifier.fillMaxWidth().then(if (i == start) Modifier.focusRequester(focus) else Modifier).then(if (i == 0) Modifier.focusRequester(top) else Modifier)
                    if (g !is Game) Button({}, modifier) {
                        Box(Modifier.width(36.dp)) { Star() }
                        Text("$g", Modifier.weight(1f), fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("No game today", Modifier.width(400.dp), fontSize = 20.sp)
                    } else GameButton(g, modifier, { Box(Modifier.width(36.dp)) { if (g.mine) Star() } }) { if (g.playable) onPick(g) }
                }
            }
            LaunchedEffect(Unit) { focus.requestSoon() }
        }
    }
}

/** One game in a list, after what [before] shows. */
@Composable
private fun GameButton(g: Game, modifier: Modifier, before: @Composable () -> Unit, onPick: () -> Unit) {
    Button(onPick, modifier) {
        before()
        Text(g.title, Modifier.weight(1f), fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (g.live) "Live now" else gameTime(g.start, Instant.now()), Modifier.width(230.dp), fontSize = 20.sp)
        Text(if (!g.playable) "No channel yet" else g.networks, Modifier.width(170.dp), fontSize = 20.sp, maxLines = 1)
    }
}

private const val FIRST_GAMES_MILLIS = 2_000L

/** The place of "Choose your teams" on the Sports page. */
const val TEAMS_SPOT = "choose teams"

/**
 * The games of the favorite teams in every sport, then the sports. [found] is null until the games arrive, and [follows]
 * says whether there are favorite teams. [last] is the game, sport or [TEAMS_SPOT] that the viewer chose before, to come
 * back to.
 */
@Composable
fun SportsScreen(
    sports: List<Sport>, found: Map<Sport, Games>?, follows: Boolean, last: String?,
    onTeams: () -> Unit, onGame: (TeamGame) -> Unit, onSport: (Sport) -> Unit,
) {
    val games = remember(found) { teamGames(found.orEmpty()) }
    val idle = found.orEmpty().values.flatMap { it.idle }.sorted()
    val ready by rememberUpdatedState(found != null || !follows)
    // Decided when the games are there, or when they take too long. After that, nothing moves the viewer.
    var first by remember { mutableStateOf<String?>(null) }
    val now by rememberUpdatedState(games.map { it.key } + sports.map { it.key } + TEAMS_SPOT)
    val focus = remember { FocusRequester() }
    val top = remember { FocusRequester() }
    val state = rememberLazyListState()
    val bar = LocalBar.current
    LaunchedEffect(Unit) {
        withTimeoutOrNull(FIRST_GAMES_MILLIS) { snapshotFlow { ready }.first { it } }
        first = last?.takeIf { it in now } ?: now.firstOrNull()
        if (bar?.inPage != true) bar?.arrive(focus) ?: focus.requestSoon()
    }
    BackToTop(state.canScrollBackward) {
        state.scrollToItem(0)
        top.requestSoon()
    }
    fun at(key: String) = if (key == first) Modifier.focusRequester(focus) else Modifier
    LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(start = 48.dp, end = 48.dp, top = 8.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item(key = "teams") {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text("Your teams", color = white, fontSize = 26.sp)
                Button(onTeams, Modifier.focusRequester(top).then(at(TEAMS_SPOT))) { Text("Choose your teams", fontSize = 18.sp) }
            }
        }
        val note = when {
            !follows -> "Choose the teams you follow. Their games then show here."
            found == null -> "Finding your teams' games"
            games.isEmpty() && idle.isEmpty() -> "No games in the next few days"
            else -> null
        }
        if (note != null) item(key = "note") { Text(note, color = quiet, fontSize = 20.sp) }
        items(games, key = { it.key }) { g ->
            GameButton(g.game, Modifier.fillMaxWidth().then(at(g.key)), { Text(g.sport.name, Modifier.width(160.dp), fontSize = 18.sp, maxLines = 1) }) { onGame(g) }
        }
        if (idle.isNotEmpty()) item(key = "idle") {
            Text("No game today: ${idle.joinToString(", ")}", color = quiet, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        item(key = "sports") {
            Column(Modifier.padding(top = 10.dp)) {
                Text("All games by sport", color = white, fontSize = 26.sp)
                FlowRow(Modifier.padding(top = 12.dp), Arrangement.spacedBy(14.dp), Arrangement.spacedBy(12.dp)) {
                    sports.forEach { s -> Button({ onSport(s) }, at(s.key)) { Text(s.name, Modifier.padding(vertical = 4.dp), fontSize = 22.sp) } }
                }
            }
        }
    }
}

/** The teams of one sport, to choose from. The [chosen] ones come first when the page opens, and then stay where they are. */
@Composable
fun TeamsScreen(server: Server, sport: Sport, chosen: List<String>, onTeam: (code: String, on: Boolean) -> Unit) {
    var teams by remember { mutableStateOf<List<Team>?>(null) }
    var problem by remember { mutableStateOf("") }
    LaunchedEffect(server, sport) {
        while (teams == null) {
            try {
                teams = withContext(Dispatchers.IO) { server.teams(sport) }.sortedBy { it.code !in chosen }
            } catch (e: IOException) {
                problem = "Can't reach the settings server. Still trying."
                delay(5_000)
            } catch (e: JSONException) {
                problem = "The settings server sent a team list this app can't read."
                break
            }
        }
    }
    Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 8.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("Your ${sport.name} teams", color = white, fontSize = 26.sp)
            Text("OK adds a team or takes it off. Everyone here shares them.", Modifier.padding(start = 20.dp), quiet, 18.sp, maxLines = 1)
        }
        val list = teams ?: return@Column Text(problem.ifEmpty { "Finding teams" }, Modifier.padding(top = 12.dp), quiet, 22.sp)
        val first = remember { FocusRequester() }
        val state = rememberLazyGridState()
        BackToTop(state.canScrollBackward) {
            state.scrollToItem(0)
            first.requestSoon()
        }
        LazyVerticalGrid(
            GridCells.Fixed(3), Modifier.fillMaxSize(), state, PaddingValues(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(list, key = { it.code }) { t ->
                val on = t.code in chosen
                Button({ onTeam(t.code, !on) }, Modifier.fillMaxWidth().then(if (t == list[0]) Modifier.focusRequester(first) else Modifier)) {
                    Text((if (on) "✓ " else "") + t.name, fontSize = 20.sp, fontWeight = if (on) FontWeight.Bold else null, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        LaunchedEffect(Unit) { first.requestSoon() }
    }
}

/** Finds the settings server on the home network. [current] is the one in use, or empty. Typing is the way out. */
@Composable
fun AddressScreen(current: String, onSave: (address: String) -> Unit) {
    var typing by remember { mutableStateOf(false) }
    var search by remember { mutableIntStateOf(0) }
    var network by remember { mutableStateOf(true) }
    var found by remember { mutableStateOf<List<Found>?>(null) }     // null while looking
    LaunchedEffect(search) {
        found = null
        found = withContext(Dispatchers.IO) {
            val own = ownAddresses()
            network = own.isNotEmpty()
            findServers(neighbors(own))
        }
    }
    if (typing) {
        BackHandler { typing = false }
        TypeAddress(current, onSave)
        return
    }
    val list = found
    val servers = list.orEmpty().map { server -> ((if (server.address == current) "✓ " else "") + server.label) to { onSave(server.address) } }
    val again = if (list == null) emptyList() else listOf("Look again" to { search++; Unit })
    key(list == null) {
        MenuScreen(
            "Connect to IPTV Me", servers + again + listOf("Type the address" to { typing = true }),
            when {
                list == null -> "Looking for your IPTV Me server on the home network. This takes a few seconds."
                !network -> "This TV isn't on your home network. Connect it in the TV's settings, then look again."
                list.isEmpty() -> "No server found. Check that the computer with IPTV Me is on, and on the same network as this TV."
                list.size == 1 -> "Found it. Press OK to connect."
                else -> "Found more than one. Pick yours."
            },
        )
    }
}

/** Asks for the settings server address. It is saved only after that server answers. */
@Composable
private fun TypeAddress(first: String, onSave: (address: String) -> Unit) {
    var typed by remember { mutableStateOf(first.ifEmpty { "http://" }) }
    var problem by remember { mutableStateOf("") }
    var trying by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(trying) {
        val address = trying ?: return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) { parsePeople(Server(address).people()) }
            onSave(address)
        } catch (e: IOException) {
            problem = "No answer from $address. Check the address and try again."
        } catch (e: JSONException) {
            problem = "$address is not an IPTV Me settings server."
        }
        trying = null
    }
    val idle = LocalIdle.current
    Column(Modifier.padding(horizontal = 48.dp, vertical = 28.dp), Arrangement.spacedBy(18.dp)) {
        Text("Settings server address", color = white, fontSize = 32.sp)
        Text("Type it once. Example: 192.168.1.20", color = quiet, fontSize = 22.sp)
        BasicTextField(
            typed, { typed = it; idle.typed() },
            Modifier.width(700.dp).background(Color(0xFF1C2C3A), RoundedCornerShape(10.dp)).padding(16.dp).focusRequester(focus),
            textStyle = TextStyle(white, 26.sp), cursorBrush = SolidColor(white), singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { trying = fullAddress(typed) },
        )
        Button(onClick = { problem = ""; trying = fullAddress(typed) }) {
            Text(if (trying == null) "Connect" else "Connecting", fontSize = 24.sp)
        }
        if (problem.isNotEmpty()) Text(problem, color = white, fontSize = 22.sp)
    }
    LaunchedEffect(Unit) { focus.requestSoon() }
}
