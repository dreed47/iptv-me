package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

val page = Color(0xFF0B1620)
val accent = Color(0xFF6FC3FF)

/** Where the viewer was in the rows, so coming back from a title lands on the same poster. */
data class Spotted(val row: String, val id: String)

/** Movies or series, as [name] says, in rows of posters. [rows] is null until the list arrives. [credit] goes under the last row. */
@Composable
fun <T : Title> TitlesScreen(name: String, rows: List<TitleRow<T>>?, credit: String, ok: Boolean, problem: String, last: Spotted?, onList: (T) -> Unit, onPutAway: (T) -> Unit, onPick: (Spotted) -> Unit) {
    if (rows.isNullOrEmpty()) {
        val note = problem.ifEmpty {
            when {
                rows == null -> "Getting your ${name.lowercase()}"
                !ok -> "Can't reach IPTV Manager. Still trying."
                else -> "No ${name.lowercase()} yet. Pick some on the Library page in IPTV Manager."
            }
        }
        Text(note, Modifier.padding(horizontal = 48.dp, vertical = 12.dp), quiet, 22.sp)
        return
    }
    // A new key opens the page again at the top, with every row at its start.
    var visit by remember { mutableIntStateOf(0) }
    key(visit) { TitleRows(rows, credit, problem, if (visit == 0) last else null, { visit++ }, onList, onPutAway, onPick) }
}

@Composable
private fun <T : Title> TitleRows(
    rows: List<TitleRow<T>>, credit: String, problem: String, last: Spotted?, onTop: () -> Unit,
    onList: (T) -> Unit, onPutAway: (T) -> Unit, onPick: (Spotted) -> Unit,
) {
    // Decided once, by name: a background refresh or a row that arrives late must not move the viewer.
    val first = remember { last?.takeIf { l -> rows.any { r -> r.name == l.row && r.titles.any { it.id == l.id } } } ?: Spotted(rows[0].name, rows[0].titles[0].id) }
    val focus = remember { FocusRequester() }
    val state = rememberLazyListState(remember { rows.indexOfFirst { it.name == first.row }.let { if (it == 0) 0 else it + 1 } })
    val bar = LocalBar.current
    BackHandler(state.canScrollBackward && bar?.inPage != false) {
        bar?.goUp()
        onTop()
    }
    val focusManager = LocalFocusManager.current
    val leaving = remember { Leaving(focusManager) }
    fun leave(row: String, t: T) {
        val titles = rows.find { it.name == row }?.titles.orEmpty()
        leaving.leave(titles.indexOfFirst { it.id == t.id }, titles.size)
    }
    var going by remember { mutableStateOf<T?>(null) }              // the title in "Continue watching" whose menu is open
    going?.let { t ->
        ContinueMenu(
            t, onRemove = {
                leave(CONTINUE_WATCHING, t)
                onPutAway(t)
            },
            onList = { onList(t) }, onClose = { going = null },
        )
    }
    val preview = remember { Preview(rows.first { it.name == first.row }.titles.find { it.id == first.id }) }
    CompositionLocalProvider(LocalPreview provides preview) { Column(Modifier.fillMaxSize()) {
    DetailsStrip(preview)
    LazyColumn(
        Modifier.weight(1f).onPreviewKeyEvent(leaving::swallow), state,
        PaddingValues(top = 6.dp, bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "top") {
            Text(problem.ifEmpty { "Hold OK on a title to add it to your watchlist, or to take it off" }, Modifier.padding(horizontal = 48.dp), quiet, 18.sp)
        }
        itemsIndexed(rows, key = { _, r -> r.name }) { i, row ->
            val here = row.name == first.row
            val at = if (here) row.titles.indexOfFirst { it.id == first.id }.coerceAtLeast(0) else 0
            Column(Modifier.wholeInView()) {
                Row(Modifier.padding(horizontal = 48.dp), verticalAlignment = Alignment.Bottom) {
                    Text(row.name, color = white, fontSize = 22.sp)
                    if (row.name == CONTINUE_WATCHING) Text("Hold OK on a title to remove it", Modifier.padding(start = 20.dp), quiet, 18.sp)
                }
                LazyRow(
                    state = rememberLazyListState((at - 1).coerceAtLeast(0)),
                    contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(row.titles, key = { _, m -> m.id }) { j, m ->
                        Poster(m, if (here && j == at) Modifier.focusRequester(focus) else Modifier, checked(m.badge, m), {
                            if (row.name == CONTINUE_WATCHING) going = m
                            else {
                                if (row.name == YOUR_WATCHLIST) leave(YOUR_WATCHLIST, m)
                                onList(m)
                            }
                        }) { onPick(Spotted(row.name, m.id)) }
                    }
                }
                if (i == rows.lastIndex && credit.isNotEmpty()) Text(credit, Modifier.padding(horizontal = 48.dp), quiet, 14.sp)
            }
        }
    }
    } }
    LaunchedEffect(Unit) { bar?.arrive(focus) ?: focus.requestSoon() }
}

@Composable
fun Poster(m: Title, modifier: Modifier = Modifier, badge: String? = m.badge, onHold: (() -> Unit)? = null, onPick: () -> Unit) {
    Button(
        onPick, modifier.previewed(m).width(140.dp).height(205.dp + tall(45)), onLongClick = onHold,
        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)), scale = ButtonDefaults.scale(focusedScale = 1.05f),
        contentPadding = PaddingValues(5.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(195.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF46525E)), Alignment.Center) {
                var loaded by remember(m.poster) { mutableStateOf(false) }
                if (!loaded) Text(m.title, Modifier.padding(8.dp), white, 16.sp, textAlign = TextAlign.Center, maxLines = 5)
                m.poster?.let { url -> AsyncImage(
                    rememberPicture(url), null, Modifier.fillMaxSize(), onSuccess = { loaded = true }, contentScale = ContentScale.Crop,
                ) }
                badge?.let { Text(marked(it), Modifier.align(Alignment.TopEnd).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 2.dp), white, 15.sp) }
                if (m.new) NewBadge(Modifier.align(Alignment.TopStart))
                if (m.part > 0) TimeBar(m.part, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), 6)
            }
            Text(m.title, Modifier.padding(top = 4.dp), fontSize = 14.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun NewBadge(modifier: Modifier) {
    Text("NEW", modifier.background(gold).padding(horizontal = 6.dp, vertical = 2.dp), color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.Bold)
}

@Composable
fun TimeBar(part: Float, modifier: Modifier, height: Int) {
    Box(modifier.height(height.dp).background(Color(0xFF5A6773))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(accent))
    }
}

/** One movie: what it is about, and where to start it. */
@Composable
fun MovieScreen(m: Movie, onList: () -> Unit, onLibrary: (() -> Unit)?, onCast: (() -> Unit)?, like: LikeThese, onPlay: (Feature, startSeconds: Int) -> Unit) {
    val focus = remember { FocusRequester() }
    // A button that takes focus while the page is still appearing keeps its unfocused look, so hold focus back.
    var ready by remember(m.id) { mutableStateOf(false) }
    val button = Modifier.focusProperties { canFocus = ready }
    val back = like.titles.any { it.homeKey == like.back }
    val row = remember { FocusRequester() }
    val state = rememberLazyListState()
    BackToTop(state.canScrollBackward) {
        state.scrollToItem(0)
        focus.requestSoon()
    }
    Box(Modifier.fillMaxSize()) {
        if (m.backdrop != null) {
            AsyncImage(rememberPicture(m.backdrop), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.45f)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(page, page.copy(alpha = 0.75f), Color.Transparent))))
        }
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(bottom = 28.dp)) { item(key = "top") { Row(
            // Leaves the top of the next row in view, so there is something to go down to.
            Modifier.wholeInView().fillMaxWidth().heightIn(min = 470.dp).padding(start = 48.dp, end = 48.dp, top = 40.dp, bottom = 16.dp), Arrangement.spacedBy(36.dp),
        ) {
            if (m.poster != null) AsyncImage(
                rememberPicture(m.poster), null, Modifier.size(200.dp, 300.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
            )
            Column(Modifier.weight(1f), Arrangement.spacedBy(14.dp)) {
                Text(m.title, color = white, fontSize = 34.sp, lineHeight = 40.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (m.facts.isNotEmpty()) Text(m.facts, color = quiet, fontSize = 18.sp)
                if (m.plot.isNotEmpty()) Text(m.plot, color = white, fontSize = 19.sp, lineHeight = 26.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                FlowRow(Modifier.padding(top = 8.dp), Arrangement.spacedBy(16.dp), Arrangement.spacedBy(10.dp)) {
                    if (m.position > 0) {
                        Button({ onPlay(m.feature, m.position) }, button.focusRequester(focus)) { Text("Resume at ${clockTime(m.position.toLong())}", fontSize = 20.sp) }
                        Button({ onPlay(m.feature, 0) }, button) { Text("Start over", fontSize = 20.sp) }
                    } else {
                        Button({ onPlay(m.feature, 0) }, button.focusRequester(focus)) { Text("Play", Modifier.padding(horizontal = 20.dp), fontSize = 20.sp) }
                    }
                    m.feature4k?.let { f ->
                        Button({ onPlay(f, m.position) }, button) { Text(if (m.position > 0) "Resume in 4K" else "Play in 4K", fontSize = 20.sp) }
                    }
                }
                ListButtons(m, button, onList, onLibrary, onCast)
            }
        } }
        if (like.titles.isNotEmpty()) item(key = "like") { LikeRow(like, button, row) } }
    }
    LaunchedEffect(m.id, m.position > 0) {
        repeat(3) { withFrameNanos { } }
        ready = true
        withFrameNanos { }
        if (back) {
            state.scrollToItem(1)
            row.requestSoon()
        } else runCatching { focus.requestFocus() }
    }
}

/** Titles like the one that is open. [back] is the one that was opened from here, by [homeKey]. */
class LikeThese(val titles: List<Title>, val back: String?, val onList: (Title) -> Unit, val onPick: (Title) -> Unit)

fun likeKey(series: Boolean, id: String) = if (series) Series(id, "").homeKey else Movie(id, "").homeKey

/** [focus] goes to the title that was opened from here, or else to the first one. */
@Composable
fun LikeRow(like: LikeThese, modifier: Modifier, focus: FocusRequester) {
    val start = like.titles.indexOfFirst { it.homeKey == like.back }.coerceAtLeast(0)
    Column(Modifier.wholeInView().padding(top = 4.dp)) {
        Text("More like this", Modifier.padding(start = 48.dp), white, 22.sp)
        LazyRow(
            state = rememberLazyListState((start - 2).coerceAtLeast(0)), horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp),
        ) {
            itemsIndexed(like.titles, key = { _, t -> t.homeKey }) { i, t ->
                Poster(t, modifier.then(if (i == start) Modifier.focusRequester(focus) else Modifier), onHold = { like.onList(t) }) { like.onPick(t) }
            }
        }
    }
}

/** Who is in it, the viewer's own watchlist, then the library that everyone shares. The buttons stay after a press, so the focus does too. */
@Composable
fun ListButtons(t: Title, modifier: Modifier, onList: () -> Unit, onLibrary: (() -> Unit)?, onCast: (() -> Unit)?) = FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
    if (onCast != null) Button(onCast, modifier) { Text("Cast", fontSize = 18.sp) }
    Button(onList, modifier) { Text(if (t.listed > 0) "Remove from watchlist" else "Add to watchlist", fontSize = 18.sp) }
    if (onLibrary != null) Button(onLibrary, modifier) { Text(if (t.picked) "Remove from shared library" else "Add to shared library", fontSize = 18.sp) }
}

/**
 * OK pauses and opens the menu. Left goes back 10 seconds and right goes forward 30. While [covered] by the Cast pages it
 * waits, and it plays on afterwards.
 */
@Composable
fun MoviePlayerScreen(
    feature: Feature, startSeconds: Int, managerUrl: String, language: String, covered: Boolean, onCast: (() -> Unit)?,
    onPlace: (Int, Int) -> Unit, onEnd: () -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val film = remember(feature.id, startSeconds) { MoviePlayer(context, managerUrl, language, feature, startSeconds, onPlace, onEnd) }
    DisposableEffect(film) { onDispose { film.release() } }
    var menu by remember { mutableStateOf(false) }
    var presses by remember { mutableIntStateOf(0) }
    var more by remember { mutableStateOf(false) }         // the second page of the menu
    var wasMore by remember { mutableStateOf(false) }
    var bar by remember { mutableStateOf(false) }
    val screen = remember { FocusRequester() }
    val s = film.status

    fun openMenu() { film.pause(); more = false; wasMore = false; menu = true }
    fun closeMenu() { menu = false; film.play() }
    fun skip(seconds: Int) { film.skip(seconds); presses++ }
    BackHandler { if (menu && more) more = false else if (menu) closeMenu() else onClose() }
    LaunchedEffect(presses) { if (presses > 0) { bar = true; delay(4_000); bar = false } }

    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
        // The button that paused the movie also plays it again.
        if (!menu || covered || (e.key != Key.MediaPlayPause && e.key != Key.MediaPlay)) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyUp) closeMenu()
        true
    }) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
            update = { it.player = film.player },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().focusRequester(screen).onKeyEvent { e ->
                if (menu || covered) return@onKeyEvent false
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    // Holding left or right keeps skipping.
                    Key.DirectionLeft, Key.MediaRewind -> { if (down) skip(-10); true }
                    Key.DirectionRight, Key.MediaFastForward -> { if (down) skip(30); true }
                    Key.DirectionUp, Key.DirectionDown -> { if (down) presses++; true }
                    Key.DirectionCenter, Key.Enter, Key.Menu, Key.MediaPlayPause, Key.MediaPause -> { if (!down) openMenu(); true }
                    else -> false
                }
            }.focusable(!menu && !covered)
        )
        LaunchedEffect(menu, covered) { if (!menu && !covered) runCatching { screen.requestFocus() } }
        var waiting by remember { mutableStateOf(false) }
        LaunchedEffect(film, covered) {
            if (covered) film.pause() else if (waiting) film.play()
            waiting = covered
        }

        if (s.message.isNotEmpty()) {
            Text(
                s.message, Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp),
                white, 24.sp,
            )
        }
        if (!covered && (menu || bar || s.skipping)) {
            val focus = remember { FocusRequester() }
            PlayerPanel(Modifier.align(Alignment.BottomCenter)) {
                Text(feature.title, color = white, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(clockTime(s.position), color = white, fontSize = 20.sp)
                    TimeBar(if (s.length > 0) s.position / s.length.toFloat() else 0f, Modifier.weight(1f).clip(RoundedCornerShape(5.dp)), 10)
                    Text(timeLeft(s.position, s.length), color = white, fontSize = 20.sp)
                }
                if (menu && more) {
                val restart = remember { FocusRequester() }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        PlayerButton("Restart stream", Modifier.focusRequester(restart)) { menu = false; film.restart() }
                    }
                    Text("The ${feature.noun} loads up to a minute ahead by itself, so there is nothing to set here.", color = quiet, fontSize = 16.sp)
                    Text("Held ready: ${s.ahead} seconds.  Stops: ${s.stops}.", color = quiet, fontSize = 16.sp)
                    LaunchedEffect(Unit) { restart.requestSoon() }
                } else if (menu) {
                    val last = remember { FocusRequester() }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        PlayerButton("Play", Modifier.focusRequester(focus)) { closeMenu() }
                        if (s.hasSubtitles) PlayerButton(if (s.subtitlesOn) "Turn subtitles off" else "Turn subtitles on") {
                            film.showSubtitles(!s.subtitlesOn)
                            closeMenu()
                        }
                        if (onCast != null) PlayerButton("Cast") { menu = false; onCast() }
                        PlayerButton("Start over") { menu = false; film.startOver() }
                        PlayerButton("Stop watching", onPick = onClose)
                        PlayerButton("More", Modifier.focusRequester(last)) { more = true; wasMore = true }
                    }
                    if (!s.hasSubtitles) Text("No ${languageName(language)} subtitles in this ${feature.noun}", color = quiet, fontSize = 18.sp)
                    LaunchedEffect(Unit) { (if (wasMore) last else focus).requestSoon() }
                }
            }
        }
    }
}
