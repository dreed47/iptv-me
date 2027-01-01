package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant

private const val TYPING_PAUSE_MILLIS = 350L
private const val ASSISTANT_MILLIS = 500L

/** What the last search found. It outlives the page, so coming back shows the same results at once. */
class SearchMemory {
    var results by mutableStateOf(SearchResults())

    /** Added channels that lost their star in this search. They stay in sight, so the star can go back on. */
    var dropped by mutableStateOf(emptyList<Channel>())

    /** Goes up with each [clear], so searching for the same words again fills the results again. */
    var round by mutableIntStateOf(0)
        private set

    fun clear() {
        results = SearchResults()
        dropped = emptyList()
        round++
    }
}

private class Results(val name: String, val keys: List<String>, val tile: @Composable (Int, Modifier) -> Unit)

/**
 * One search for everything: games, channels, what is on them, movies and series. [games] is empty for kids. [movies] and [series] are the viewer's own titles,
 * [others] is what the provider has for the words [othersFor], and [status] says how that search is going. [more] and [moreFor]
 * are the same for channels from outside the house list. [onFavorite] is null for kids. [typed] follows the
 * text box after a short pause. [last] is the result that was open, so coming back lands on it. [onPick] gets the key of a
 * result before it opens. [sent] holds words that came from the phone, until [onSent]. [listen] empties the text box and opens the keyboard, where the mic button types what it hears.
 */
@Composable
fun SearchScreen(
    games: List<TeamGame>, channels: List<Channel>, guide: Guide, movies: List<Movie>, series: List<Series>, others: List<Title>, othersFor: String?,
    more: List<Channel>, moreFor: String?, onFavorite: ((Channel) -> Unit)?, memory: SearchMemory, status: String, typed: String, last: String?, sent: ButtonPress?, onSent: () -> Unit, listen: Boolean, onListening: () -> Unit, onType: (String) -> Unit, onPick: (String) -> Unit, onList: (Title) -> Unit,
    onGame: (TeamGame) -> Unit, onChannel: (Channel) -> Unit, onTitle: (Title) -> Unit,
) {
    val now = rememberNow()
    var text by remember { mutableStateOf(typed) }
    val words = typed.trim()
    var index by remember { mutableStateOf<SearchIndex?>(null) }
    LaunchedEffect(games, channels, memory.dropped, guide, movies, series) {
        val all = channels + memory.dropped.filter { d -> channels.none { it.key == d.key } }
        index = withContext(Dispatchers.Default) { SearchIndex(all, guide, movies, series, games) }
    }
    LaunchedEffect(index, words, others, othersFor, more, moreFor, now, memory.round) {
        val from = index ?: return@LaunchedEffect
        memory.results = withContext(Dispatchers.Default) {
            val own = from.search(words, now)
            // Until the provider answers, what it had for the words before is still good where it fits.
            val titles = if (othersFor == words) others else searchTitles(others, words)
            val beyond = if (moreFor == words) more else searchChannels(more, words)
            val there = beyond.map { it.key }.toSet()           // one that was just added stays where it is
            own.copy(
                channels = own.channels.filter { it.key !in there }, more = beyond,
                movies = withFound(own.movies, titles.filterIsInstance<Movie>()), series = withFound(own.series, titles.filterIsInstance<Series>()),
            )
        }
    }
    LaunchedEffect(text) {
        if (text == typed) return@LaunchedEffect
        delay(TYPING_PAUSE_MILLIS)
        memory.dropped = emptyList()
        onType(text)
    }
    val results = memory.results
    val airings = results.airings

    fun titles(name: String, found: List<Title>) = Results(name, found.map { it.homeKey }) { i, modifier ->
        val t = found[i]
        Poster(t, modifier, searchBadge(t), { onList(t) }) {
            onPick(t.homeKey)
            onTitle(t)
        }
    }
    fun channels(name: String, found: List<Channel>) = Results(name, found.map { "c:" + it.key }) { i, modifier ->
        // The star follows the viewer's own list, which changes before the results do.
        val c = channels.find { it.key == found[i].key } ?: found[i].copy(favorite = false)
        val hold = onFavorite?.let { change ->
            {
                if (c.added && c.favorite) memory.dropped = memory.dropped.filter { it.key != c.key } + c.copy(favorite = false)
                change(c)
            }
        }
        ChannelTile(c, guide, now, modifier.width(350.dp), hold) {
            onPick("c:" + c.key)
            onChannel(c)
        }
    }
    val rows = listOf(
        Results("Games", results.games.map { it.key }) { i, modifier ->
            val g = results.games[i]
            GameTile(g, now, modifier.width(350.dp)) {
                onPick(g.key)
                onGame(g)
            }
        },
        channels("Channels", results.channels), channels("More channels", results.more),
        Results("On now or later today", airings.map { it.key }) { i, modifier ->
            val a = airings[i]
            AiringTile(a, now, modifier.width(350.dp)) {
                onPick(a.key)
                onChannel(a.channel)
            }
        },
        titles("Movies", results.movies), titles("Series", results.series),
    ).filter { it.keys.isNotEmpty() }

    val box = remember { FocusRequester() }
    val result = remember { FocusRequester() }
    var picked by remember { mutableStateOf(last) }              // until the viewer types something else
    val target = picked?.takeIf { p -> rows.any { p in it.keys } } ?: rows.firstOrNull()?.keys?.first()
    val back = remember { picked != null && target == picked }
    val state = rememberLazyListState(if (back) rows.indexOfFirst { target in it.keys } else 0)
    val bar = LocalBar.current
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val idle = LocalIdle.current
    var typing by remember { mutableStateOf(false) }
    var going by remember { mutableStateOf(false) }              // to the results, as soon as they are the ones for this text
    val ready = results.words == text.trim() && rows.isNotEmpty()
    LaunchedEffect(going, ready) {
        if (!going || !ready) return@LaunchedEffect
        going = false
        state.scrollToItem(0)
        runCatching { result.requestFocus() }
    }
    LaunchedEffect(Unit) {                                      // a row that comes in above the others must not end up out of sight
        snapshotFlow { memory.results }.drop(1).collect { if (typing) state.requestScrollToItem(0) }
    }
    fun go() {
        onType(text)
        going = true
    }
    LaunchedEffect(sent) {
        if (sent == null) return@LaunchedEffect
        text = sent.words
        picked = null
        box.requestFocus()                                      // in case nothing matches
        go()
        onSent()
    }
    val window = LocalWindowInfo.current
    val view = LocalView.current
    LaunchedEffect(listen) {
        if (!listen) return@LaunchedEffect
        val open = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        if (!open) {                                            // with the keyboard open, the mic button already types
            text = ""
            picked = null
            going = false
            state.scrollToItem(0)
        }
        delay(ASSISTANT_MILLIS)                                 // the TV's assistant covers the page first, and may stay
        snapshotFlow { window.isWindowFocused }.first { it }
        box.requestFocus()
        keyboard?.show()
        onListening()
    }
    BackHandler(state.canScrollBackward && bar?.inPage != false) {
        bar?.here?.requestFocus()
        scope.launch { state.scrollToItem(0) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.padding(start = 48.dp, end = 48.dp, top = 6.dp, bottom = 12.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
            BasicTextField(
                text, {
                    idle.typed()
                    if (it != text) {
                        picked = null
                        going = false
                    }
                    text = it
                },
                Modifier.width(480.dp).background(Color(0xFF1C2C3A), RoundedCornerShape(10.dp))
                    .border(3.dp, if (typing) white else Color.Transparent, RoundedCornerShape(10.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp).focusRequester(box).onFocusChanged { typing = it.isFocused }
                    .onPreviewKeyEvent {             // a text box keeps the arrows and OK for itself, also when the keyboard is closed
                        val act = when (it.key) {
                            Key.DirectionDown -> { { go() } }
                            Key.DirectionUp -> {
                                {
                                    going = false
                                    bar?.here?.requestFocus()
                                }
                            }
                            Key.DirectionCenter, Key.Enter -> { { keyboard?.show() } }
                            else -> null
                        }
                        if (act != null && it.type == KeyEventType.KeyDown) act()
                        act != null
                    },
                textStyle = TextStyle(white, 24.sp), cursorBrush = SolidColor(white), singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions {
                    defaultKeyboardAction(ImeAction.Done)
                    go()
                },
            )
            Text(status.ifEmpty { if (rows.isEmpty() && results.words == text.trim()) "Nothing matches" else "" }, Modifier.weight(1f), quiet, 18.sp, maxLines = 2)
        }
        LazyColumn(Modifier.weight(1f), state, PaddingValues(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(rows, key = { _, r -> r.name }) { _, row ->
                Column {
                    Text(row.name, Modifier.padding(start = 48.dp), white, 22.sp)
                    val along = rememberLazyListState((row.keys.indexOf(target) - 1).coerceAtLeast(0))
                    LaunchedEffect(Unit) {           // other words give other results, so the row starts again at its first one
                        snapshotFlow { memory.results.words }.drop(1).collect { along.requestScrollToItem(0) }
                    }
                    LazyRow(
                        state = along,
                        contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        itemsIndexed(row.keys, key = { _, k -> k }) { i, k -> row.tile(i, if (k == target) Modifier.focusRequester(result) else Modifier) }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        val to = if (back) result else box
        bar?.arrive(to) ?: to.requestSoon()
    }
}

/** A game in the results. One that isn't on yet says when it starts. */
@Composable
private fun GameTile(g: TeamGame, now: Long, modifier: Modifier, onPick: () -> Unit) {
    Button(
        onPick, modifier.height(tall(100)),
        shape = ButtonDefaults.shape(RoundedCornerShape(12.dp)), scale = ButtonDefaults.scale(focusedScale = 1.03f), contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.fillMaxSize(), Arrangement.Center) {
            Text(g.game.title, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val time = if (g.game.live) "Live now" else gameTime(g.game.start, Instant.ofEpochSecond(now))
            Text(time, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
            val where = if (g.game.playable) g.game.networks else "No channel yet"
            Text(listOf(g.sport.name, where).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A show in the results. A later one says when it starts. */
@Composable
private fun AiringTile(a: Airing, now: Long, modifier: Modifier, onPick: () -> Unit) {
    Button(
        onPick, modifier.height(tall(100)),
        shape = ButtonDefaults.shape(RoundedCornerShape(12.dp)), scale = ButtonDefaults.scale(focusedScale = 1.03f), contentPadding = PaddingValues(8.dp),
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            ChannelPicture(a.channel, 96.dp, 64.dp)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(a.show.title, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (a.show.episode.isNotEmpty()) Text(a.show.episode, fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val time = if (a.show.start <= now) "On now, until ${clock(a.show.end)}" else "Starts at ${clock(a.show.start)}"
                Text(time, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(a.channel.label, fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
