package io.github.dreed47.iptvme

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import androidx.tv.material3.Button
import androidx.tv.material3.Text

private const val MENU = "menu"
private const val CHANNELS = "channels"
private const val CONTINUE = "continue"
private const val MOST_CONTINUED = 20

/** The channel watched last, then the favorites. [kept] stay for now, so a tile doesn't vanish while it has the focus. */
fun homeChannels(config: Config, last: String?, kept: Set<String> = emptySet()): List<Channel> =
    listOfNotNull(config.all.find { it.key == last }) +
        config.all.filter { it.key != last && (it.favorite || it.key in kept) }

/** Movies and series that were left part way, the latest first. */
fun continueWatching(movies: List<Movie>, series: List<Series>): List<Title> =
    (movies + series).filter { it.watched > 0 }.sortedByDescending { it.watched }.take(MOST_CONTINUED)

/** A movie and a series can have the same number. */
val Title.homeKey get() = (if (this is Series) "s:" else "m:") + id

/**
 * The first screen: big buttons, then the viewer's channels, then what they were watching, then the streaming
 * services. [last] is what they picked here before, and comes back through [onSpot]. Holding OK on a title calls [onAdd].
 */
@Composable
fun HomeScreen(
    title: String, menu: List<Pair<String, () -> Unit>>, problem: String, config: Config, guide: Guide, lastChannel: String?, titles: List<Title>,
    streaming: Streaming, last: Spotted?,
    onSpot: (Spotted) -> Unit, onChannel: (Channel) -> Unit, onFavorite: ((Channel) -> Unit)?, onAdd: ((Title) -> Unit)?,
    onTitle: (Title) -> Unit,
) {
    var kept by remember { mutableStateOf(emptySet<String>()) }
    val channels = homeChannels(config, lastChannel, kept)
    val now = rememberNow()
    // Decided once: rows that arrive later must not move the viewer.
    val first = remember {
        when {
            last?.row == MENU && menu.any { it.first == last.id } -> last
            last?.row == CONTINUE && titles.any { it.homeKey == last.id } -> last
            streaming.rows.any { r -> r.name == last?.row && r.titles.any { it.homeKey == last.id } } -> last!!
            channels.isNotEmpty() -> Spotted(CHANNELS, channels[0].key)      // what they just watched is first
            else -> Spotted(MENU, menu[0].first)
        }
    }
    val focus = remember { FocusRequester() }
    fun Modifier.spot(row: String, id: String) = if (first.row == row && first.id == id) focusRequester(focus) else this

    val rowsAbove = if (titles.isEmpty()) 2 else 3
    val top = remember {
        val i = streaming.rows.indexOfFirst { it.name == first.row }
        if (i >= 0) rowsAbove + i else if (first.row == CONTINUE) 2 else 0
    }

    @Composable
    fun Posters(row: String, posters: List<Title>, badge: (Title) -> String?) {
        val at = if (first.row == row) posters.indexOfFirst { it.homeKey == first.id } else 0
        LazyRow(
            state = rememberLazyListState((at - 1).coerceAtLeast(0)),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(posters, key = { _, t -> t.homeKey }) { _, t ->
                Poster(t, Modifier.spot(row, t.homeKey), badge(t), onHold = onAdd?.let { { it(t) } }) {
                    onSpot(Spotted(row, t.homeKey))
                    onTitle(t)
                }
            }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(), rememberLazyListState(top),
        PaddingValues(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = MENU) {
            Column(Modifier.wholeInView()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.padding(start = 48.dp, end = 12.dp), white, 28.sp)
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        itemsIndexed(menu, key = { _, m -> m.first }) { _, (label, action) ->
                            Button({ onSpot(Spotted(MENU, label)); action() }, Modifier.spot(MENU, label)) { Text(label, fontSize = 20.sp) }
                        }
                    }
                }
                if (problem.isNotEmpty()) Text(problem, Modifier.padding(start = 48.dp, top = 6.dp), quiet, 18.sp)
            }
        }
        item(key = CHANNELS) {
            val any = config.all.any { it.favorite }
            Column {
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(if (any || channels.isEmpty()) "Your channels" else "Last channel", color = white, fontSize = 22.sp)
                    if (!any && onFavorite != null) Text("Hold OK on any channel to keep it here", Modifier.padding(start = 20.dp), quiet, 18.sp)
                }
                if (channels.isNotEmpty()) LazyRow(
                    contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(channels, key = { _, c -> c.key }) { _, c ->
                        ChannelTile(c, guide, now, Modifier.width(350.dp).spot(CHANNELS, c.key), onHold = onFavorite?.let { { kept = kept + c.key; it(c) } }) {
                            onSpot(Spotted(CHANNELS, c.key))
                            onChannel(c)
                        }
                    }
                }
            }
        }
        if (titles.isNotEmpty()) item(key = CONTINUE) {
            Column {
                Text("Continue watching", Modifier.padding(start = 48.dp), white, 22.sp)
                Posters(CONTINUE, titles) { it.badge }
            }
        }
        itemsIndexed(streaming.rows, key = { _, r -> r.name }) { i, row ->
            Column(Modifier.wholeInView()) {
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(row.name, color = white, fontSize = 22.sp)
                    if (i == 0 && onAdd != null) Text("Hold OK on a title to add it to your library", Modifier.padding(start = 20.dp), quiet, 18.sp)
                }
                Posters(row.name, row.titles, ::mixedBadge)
                if (i == streaming.rows.lastIndex) Text(streaming.credit, Modifier.padding(horizontal = 48.dp), quiet, 14.sp)
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; withFrameNanos { }; runCatching { focus.requestFocus() } }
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
