package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.tv.material3.Button
import androidx.tv.material3.Text

private const val CHANNELS = "channels"
private const val CONTINUE = "continue"
private const val WATCHLIST = "watchlist"
private const val MOST_CONTINUED = 20

/** The favorites in the viewer's order. The channel watched last goes first when it isn't one of them. */
fun homeChannels(config: Config, last: String?): List<Channel> =
    listOfNotNull(config.all.find { it.key == last && !it.favorite }) + config.favorites

/** Movies and series that were left part way, the latest first. */
fun continueWatching(movies: List<Movie>, series: List<Series>): List<Title> =
    (movies + series).filter { it.watched > 0 }.sortedByDescending { it.watched }.take(MOST_CONTINUED)

/** What this viewer put on their watchlist, the latest first. */
fun watchlist(movies: List<Movie>, series: List<Series>): List<Title> = (movies + series).filter { it.listed > 0 }.sortedByDescending { it.listed }

/** A movie and a series can have the same number. */
val Title.homeKey get() = (if (this is Series) "s:" else "m:") + id

/**
 * The first screen: the viewer's channels, then what they were watching, then their watchlist, then the
 * streaming services. Above them come a [problem], if any, and [notices], buttons such as the one to change the address. It always opens at the top.
 * Back further down goes to the menu bar and calls [onTop].
 * A viewer without any channels gets the [empty] text and a button for [onSearch] in their place.
 * At the end is a button that looks for a newer version with [onCheck], which returns what to tell the viewer.
 * Holding OK on a title calls [onList], and in "Continue watching" it asks first, because there it can also call [onPutAway]. After a favorite moves, [onOrder] gets the new order.
 */
@Composable
fun HomeScreen(
    notices: List<Pair<String, () -> Unit>>, problem: String, config: Config, guide: Guide, lastChannel: String?, titles: List<Title>,
    listed: List<Title>, streaming: Streaming, helps: List<Help>, address: String, empty: String, onSearch: (() -> Unit)?,
    onTop: () -> Unit, onChannel: (Channel) -> Unit, onFavorite: ((Channel) -> Unit)?, onOrder: (List<String>) -> Unit, onList: (Title) -> Unit,
    onPutAway: (Title) -> Unit,
    onTeams: () -> Unit, onHide: (Help) -> Unit, onCheck: (suspend () -> String)?, onTitle: (Title) -> Unit,
) {
    val moving = remember { Moving() }
    var asked by remember { mutableStateOf<Channel?>(null) }        // the favorite whose menu is open
    // During a move, only the favorites show, so every place in the row is one to drop it.
    val channels = if (moving.channel == null) homeChannels(config, lastChannel) else moving.arrange(config.favorites)
    val focusManager = LocalFocusManager.current
    val leaving = remember { Leaving(focusManager) }
    val now = rememberNow()
    // Decided once: rows that arrive later must not move the viewer.
    val first = remember { (channels.find { it.key == lastChannel } ?: channels.firstOrNull())?.key }
    val focus = remember { FocusRequester() }

    val state = rememberLazyListState()
    val row = rememberLazyListState(channels.indexOfFirst { it.key == first }.coerceAtLeast(0))
    val bar = LocalBar.current
    BackHandler(state.canScrollBackward && bar?.inPage != false) {
        bar?.goUp()
        onTop()
    }
    BackHandler(moving.channel != null) {
        val back = homeChannels(config, lastChannel).indexOfFirst { it.key == moving.channel?.key }
        moving.cancel()
        row.requestScrollToItem((back - 1).coerceAtLeast(0))
    }
    LaunchedEffect(moving.channel, moving.order) {
        // Keep a neighbor in view on both sides.
        moving.channel?.let { row.animateScrollToItem((moving.order.indexOf(it.key) - 1).coerceAtLeast(0)) }
    }
    asked?.let { c ->
        val i = channels.indexOfFirst { it.key == c.key }
        FavoriteMenu(
            c, onMove = if (config.favorites.size > 1) { { moving.start(c, config.favorites) } } else null,
            onRemove = {
                leaving.leave(i, channels.size)
                onFavorite?.invoke(c)
            },
            onClose = { asked = null },
        )
    }

    var going by remember { mutableStateOf<Title?>(null) }          // the title whose menu is open
    going?.let { t ->
        ContinueMenu(
            t, onRemove = {
                leaving.leave(titles.indexOfFirst { it.homeKey == t.homeKey }, titles.size)
                onPutAway(t)
            },
            onList = { onList(t) }, onClose = { going = null },
        )
    }

    @Composable
    fun Posters(row: String, posters: List<Title>, badge: (Title) -> String?) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(posters, key = { _, t -> t.homeKey }) { i, t ->
                val hold = {
                    if (row == WATCHLIST) leaving.leave(i, posters.size)
                    if (row == CONTINUE) going = t else onList(t)
                }
                Poster(t, badge = badge(t), onHold = hold) { onTitle(t) }
            }
        }
    }

    fun LazyListScope.help(help: Help) {
        if (help in helps) item(key = help) {
            HelpBlock(help, address, Modifier.wholeInView(), onTeams.takeIf { help == Help.TEAMS }) {
                leaving.leaveRow()
                onHide(help)
            }
        }
    }

    val preview = remember {
        val title = titles.firstOrNull() ?: listed.firstOrNull() ?: streaming.rows.firstOrNull()?.titles?.first()
        Preview(if (config.all.isEmpty()) null else channels.find { it.key == first } ?: title)
    }
    CompositionLocalProvider(LocalPreview provides preview) { Column(Modifier.fillMaxSize()) {
    DetailsStrip(preview, guide, now)
    LazyColumn(
        Modifier.weight(1f).onPreviewKeyEvent(leaving::swallow), state,
        PaddingValues(top = 6.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = CHANNELS) {
            val any = config.all.any { it.favorite }
            // The notices share this item, so one that arrives late pushes the channels down instead of hiding above them.
            Column(Modifier.wholeInView()) {
                if (notices.isNotEmpty() || problem.isNotEmpty()) Row(
                    Modifier.padding(start = 48.dp, end = 48.dp, bottom = 14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    notices.forEach { (label, action) -> Button(action) { Text(label, fontSize = 18.sp) } }
                    if (problem.isNotEmpty()) Text(problem, color = quiet, fontSize = 18.sp)
                }
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(if (any || channels.isEmpty()) "Your channels" else "Last channel", color = white, fontSize = 22.sp)
                    if (onFavorite != null && config.all.isNotEmpty()) Text(
                        moving.hint ?: if (any) "Hold OK on a favorite to move or remove it" else "Hold OK on any channel to keep it here",
                        Modifier.padding(start = 20.dp), if (moving.channel == null) quiet else white, 18.sp, maxLines = 1,
                    )
                }
                if (config.all.isEmpty()) NoChannels(empty, onSearch, Modifier.focusRequester(focus))
                if (channels.isNotEmpty()) LazyRow(
                    Modifier.onPreviewKeyEvent { e ->
                        moving.press(e, null, { row.requestScrollToItem(row.firstVisibleItemIndex, row.firstVisibleItemScrollOffset) }, onOrder)
                    }, row,
                    contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(channels, key = { it.key }) { c ->
                        val hold: (() -> Unit)? = onFavorite?.let { { if (c.favorite) asked = c else it(c) } }
                        val moves = if (moving.channel == null) Modifier else Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null)
                        SmallChannelTile(
                            c, guide, now, Modifier.width(230.dp).then(if (c.key == first) Modifier.focusRequester(focus) else Modifier).then(moves).held(c.key == moving.channel?.key), onHold = hold,
                        ) { onChannel(c) }
                    }
                }
            }
        }
        if (titles.isNotEmpty()) item(key = CONTINUE) {
            Column {
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(CONTINUE_WATCHING, color = white, fontSize = 22.sp)
                    Text("Hold OK on a title to remove it", Modifier.padding(start = 20.dp), quiet, 18.sp)
                }
                Posters(CONTINUE, titles) { checked(it.badge, it) }
            }
        }
        if (listed.isNotEmpty()) item(key = WATCHLIST) {
            Column(Modifier.wholeInView()) {
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(YOUR_WATCHLIST, color = white, fontSize = 22.sp)
                    Text("Hold OK on a title to take it off", Modifier.padding(start = 20.dp), quiet, 18.sp)
                }
                Posters(WATCHLIST, listed, ::mixedBadge)
            }
        }
        help(Help.WATCHLIST)
        help(Help.TEAMS)
        itemsIndexed(streaming.rows, key = { _, r -> r.name }) { i, row ->
            Column(Modifier.wholeInView()) {
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(row.name, color = white, fontSize = 22.sp)
                    if (i == 0) Text("Hold OK on a title to add it to your watchlist", Modifier.padding(start = 20.dp), quiet, 18.sp)
                }
                Posters(row.name, row.titles, ::mixedBadge)
                if (i == streaming.rows.lastIndex) Text(streaming.credit, Modifier.padding(horizontal = 48.dp), quiet, 14.sp)
            }
        }
        help(Help.STREAMING)
        if (onCheck != null) item(key = "check") { CheckForUpdates(onCheck) }
    }
    } }
    LaunchedEffect(Unit) { bar?.arrive(focus) ?: focus.requestSoon() }
}

@Composable
private fun CheckForUpdates(onCheck: suspend () -> String) {
    var said by remember { mutableStateOf("You have version ${BuildConfig.VERSION_NAME}") }
    var checking by remember { mutableStateOf(false) }
    if (checking) LaunchedEffect(Unit) {
        said = "Checking…"
        said = onCheck()
        checking = false
    }
    Row(Modifier.padding(horizontal = 48.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        // It stays enabled while it works: a button that turns off loses the focus.
        Button({ checking = true }) { Text("Check for updates", fontSize = 18.sp) }
        Text(said, color = quiet, fontSize = 18.sp)
    }
}

/**
 * Moves the focus to a neighbor before a tile goes away, or the focus would be lost. The button is still down then, so its
 * repeats and its release must not reach the neighbor, which would take them as a press of its own.
 */
class Leaving(private val focus: FocusManager) {
    private var held = false

    /** For a caller that moves the focus itself. */
    fun hold() {
        held = true
    }

    fun leave(index: Int, count: Int) {
        hold()
        when {
            index < count - 1 -> focus.moveFocus(FocusDirection.Right)
            index > 0 -> focus.moveFocus(FocusDirection.Left)
            else -> leaveRow()
        }
    }

    fun leaveRow() {
        hold()
        focus.moveFocus(FocusDirection.Down) || focus.moveFocus(FocusDirection.Up)
    }

    fun swallow(e: KeyEvent): Boolean {
        val mine = held
        if (e.type == KeyEventType.KeyUp) held = false
        else if (e.nativeKeyEvent.repeatCount == 0) {
            held = false
            return false
        }
        return mine
    }
}

/** When something inside takes the focus, scroll to show all of this, not only the button. Keeps titles from being cut off. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.wholeInView(): Modifier = composed {
    val responder = remember {
        object : BringIntoViewResponder {
            var size = Size.Zero
            override fun calculateRectForParent(localRect: Rect) = Rect(Offset.Zero, size)
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
        }
    }
    onSizeChanged { responder.size = it.toSize() }.bringIntoViewResponder(responder)
}
