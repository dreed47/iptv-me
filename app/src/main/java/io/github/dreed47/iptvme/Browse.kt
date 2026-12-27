package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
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
import kotlinx.coroutines.withContext
import org.json.JSONException

val white = Color(0xFFF2F2F2)
val quiet = Color(0xFFB4C0CA)

/** One screen of big buttons in a column. [note] tells the viewer about a problem. */
@Composable
fun MenuScreen(title: String, items: List<Pair<String, () -> Unit>>, note: String = "", start: Int = 0) {
    val focus = remember { FocusRequester() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 48.dp, vertical = 28.dp), Arrangement.spacedBy(12.dp)) {
        Text(title, color = white, fontSize = 32.sp)
        if (note.isNotEmpty()) Text(note, color = quiet, fontSize = 22.sp)
        items.forEachIndexed { i, (label, action) ->
            Button(onClick = action, Modifier.width(520.dp).then(if (i == start) Modifier.focusRequester(focus) else Modifier)) {
                Text(label, Modifier.padding(vertical = 6.dp), fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}

@Composable
fun ChannelGrid(
    title: String, all: List<Channel>, guide: Guide, last: String?, small: Boolean, onSmall: (Boolean) -> Unit,
    onFavorite: ((Channel) -> Unit)?, onPick: (Channel) -> Unit,
) {
    // The order stays while the list is open, so a new favorite doesn't jump away from under the focus.
    val order = remember(all.map { it.key }) { all.favoritesFirst().map { it.key } }
    val byKey = all.associateBy { it.key }
    val channels = order.mapNotNull { byKey[it] }
    val columns = if (small) 4 else 2
    val start = channels.indexOfFirst { it.key == last }.coerceAtLeast(0)
    val state = rememberLazyGridState(initialFirstVisibleItemIndex = (start / columns - 1).coerceAtLeast(0) * columns)
    val now = rememberNow()
    val focus = remember { FocusRequester() }
    Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 28.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = white, fontSize = 32.sp)
            Text(if (onFavorite == null) "" else "Hold OK on a channel to add or remove a favorite \u2605", Modifier.padding(horizontal = 24.dp).weight(1f), quiet, 18.sp, maxLines = 1)
            Button({ onSmall(!small) }) { Text(if (small) "Large blocks" else "Small blocks", fontSize = 18.sp) }
        }
        LazyVerticalGrid(
            GridCells.Fixed(columns), Modifier.fillMaxSize().padding(top = 10.dp), state,
            PaddingValues(top = 10.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(if (small) 10.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(if (small) 10.dp else 18.dp),
        ) {
            itemsIndexed(channels, key = { _, c -> c.key }) { i, c ->
                val modifier = if (i == start) Modifier.focusRequester(focus) else Modifier
                if (small) SmallChannelTile(c, guide, now, modifier, onHold = onFavorite?.let { { it(c) } }) { onPick(c) }
                else ChannelTile(c, guide, now, modifier, onHold = onFavorite?.let { { it(c) } }) { onPick(c) }
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}

/** One channel: its picture, and what is on now and next. A star marks a favorite. */
@Composable
fun ChannelTile(c: Channel, guide: Guide, now: Long, modifier: Modifier, onHold: (() -> Unit)?, onPick: () -> Unit) {
    Button(
        onClick = onPick, modifier.height(100.dp), onLongClick = onHold,
        shape = ButtonDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ButtonDefaults.scale(focusedScale = 1.03f),
        contentPadding = PaddingValues(8.dp),
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            ChannelPicture(c, 96.dp, 64.dp)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                val (show, next) = (guide[c.key] ?: emptyList()).nowAndNext(now)
                Text("${if (c.favorite && onHold != null) "\u2605  " else ""}${c.label}", fontSize = 16.sp, lineHeight = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (show != null) {
                    Text(show.title, fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Until ${clock(show.end)}", fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1)
                }
                if (next != null) {
                    // With nothing on now, there is no "Until" above to say when this starts.
                    val at = if (show?.end == next.start) "" else " at ${clock(next.start)}"
                    Text("Next$at: ${next.title}", fontSize = 15.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** One channel in less room: no times, and nothing about what is next. */
@Composable
fun SmallChannelTile(c: Channel, guide: Guide, now: Long, modifier: Modifier, onHold: (() -> Unit)?, onPick: () -> Unit) {
    Button(
        onClick = onPick, modifier.height(60.dp).fillMaxWidth(), onLongClick = onHold,
        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
        scale = ButtonDefaults.scale(focusedScale = 1.04f),
        contentPadding = PaddingValues(6.dp),
    ) {
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            ChannelPicture(c, 54.dp, 40.dp)
            Column(Modifier.padding(start = 8.dp).weight(1f)) {
                val (show, _) = (guide[c.key] ?: emptyList()).nowAndNext(now)
                Text(
                    "${if (c.favorite && onHold != null) "\u2605 " else ""}${c.label}", fontSize = 14.sp, lineHeight = 17.sp,
                    maxLines = if (show == null) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
                if (show != null) Text(show.title, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The channel's logo or poster, whole, on a tile of one size. Shows the network or a letter until it loads. */
@Composable
fun ChannelPicture(c: Channel, width: Dp, height: Dp) {
    var loaded by remember(c.image) { mutableStateOf(false) }
    Box(Modifier.size(width, height).clip(RoundedCornerShape(8.dp)).background(Color(0xFF46525E)), Alignment.Center) {
        if (!loaded) Text(c.badge, color = white, fontSize = 22.sp, maxLines = 1)
        if (c.image != null) {
            AsyncImage(rememberPicture(c.image), null, Modifier.fillMaxSize().padding(3.dp), onSuccess = { loaded = true })
        }
    }
}

/** Some picture hosts refuse anything that doesn't look like a browser. */
@Composable
fun rememberPicture(url: String): ImageRequest {
    val context = LocalContext.current
    return remember(url) {
        ImageRequest.Builder(context).data(url)
            .httpHeaders(NetworkHeaders.Builder().set("User-Agent", "Mozilla/5.0").build()).build()
    }
}

/** Reads the schedule again every minute, so "Live now" stays true while the list is open. */
@Composable
fun GamesScreen(server: Server, sport: Sport, last: String?, onPick: (Game) -> Unit) {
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
    val start = list.indexOfFirst { it.id == last }.coerceAtLeast(0)
    val focus = remember { FocusRequester() }
    Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 28.dp)) {
        Text("${sport.name} games", color = white, fontSize = 32.sp)
        when {
            problem.isNotEmpty() -> Text(problem, Modifier.padding(top = 12.dp), quiet, 22.sp)
            games == null -> Text("Finding games", Modifier.padding(top = 12.dp), quiet, 22.sp)
            list.isEmpty() -> Text("No games in the next few days", Modifier.padding(top = 12.dp), quiet, 22.sp)
        }
        if (list.isNotEmpty()) {
            LazyColumn(
                Modifier.fillMaxSize(), rememberLazyListState((start - 2).coerceAtLeast(0)),
                PaddingValues(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(list, key = { _, g -> g.id }) { i, g ->
                    Button(
                        onClick = { if (g.playable) onPick(g) },
                        Modifier.fillMaxWidth().then(if (i == start) Modifier.focusRequester(focus) else Modifier),
                    ) {
                        Text(if (g.mine) "★" else "", Modifier.width(36.dp), fontSize = 22.sp)
                        Text(g.title, Modifier.weight(1f), fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (g.live) "Live now" else gameTime(g.start, Instant.now()), Modifier.width(230.dp), fontSize = 20.sp)
                        Text(if (!g.playable) "No channel yet" else g.networks, Modifier.width(170.dp), fontSize = 20.sp, maxLines = 1)
                    }
                }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        }
    }
}

/** Asks for the settings server address. It is saved only after that server answers. */
@Composable
fun AddressScreen(first: String, onSave: (address: String) -> Unit) {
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
    Column(Modifier.padding(horizontal = 48.dp, vertical = 28.dp), Arrangement.spacedBy(18.dp)) {
        Text("Settings server address", color = white, fontSize = 32.sp)
        Text("Type it once. Example: 192.168.1.20", color = quiet, fontSize = 22.sp)
        BasicTextField(
            typed, { typed = it },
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
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}
