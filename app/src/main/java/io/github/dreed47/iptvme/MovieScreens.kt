package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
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

/** Movies or series, as [name] says, in rows of posters. [titles] is null until the list arrives. */
@Composable
fun <T : Title> TitlesScreen(name: String, titles: List<T>?, ok: Boolean, problem: String, last: Spotted?, onSearch: (() -> Unit)?, onPick: (Spotted) -> Unit) {
    val rows = remember(titles) { titleRows(titles ?: emptyList(), "All ${name.lowercase()}") }
    if (rows.isEmpty()) {
        val note = problem.ifEmpty {
            when {
                titles == null -> "Getting your ${name.lowercase()}"
                !ok -> "Can't reach IPTV Manager. Still trying."
                else -> "No ${name.lowercase()} yet. Pick some on the Library page in IPTV Manager."
            }
        }
        MenuScreen(name, emptyList(), note)
        return
    }
    // Decided once: a background refresh must not move the viewer.
    val first = remember {
        rows.withIndex().firstOrNull { (_, r) -> r.name == last?.row && r.titles.any { it.id == last.id } }?.let { (i, _) -> i to last!!.id }
            ?: (0 to rows[0].titles[0].id)
    }
    val focus = remember { FocusRequester() }
    LazyColumn(
        Modifier.fillMaxSize(), rememberLazyListState(if (first.first == 0) 0 else first.first + 1),
        PaddingValues(vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "top") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f), white, 32.sp)
                if (problem.isNotEmpty()) Text(problem, Modifier.padding(end = 20.dp), quiet, 18.sp)
                if (onSearch != null) Button(onSearch) { Text("Search", fontSize = 22.sp) }
            }
        }
        itemsIndexed(rows, key = { _, r -> r.name }) { i, row ->
            val here = i == first.first
            val at = if (here) row.titles.indexOfFirst { it.id == first.second }.coerceAtLeast(0) else 0
            Column {
                Text(row.name, Modifier.padding(start = 48.dp), white, 22.sp)
                LazyRow(
                    state = rememberLazyListState((at - 1).coerceAtLeast(0)),
                    contentPadding = PaddingValues(horizontal = 48.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(row.titles, key = { _, m -> m.id }) { j, m ->
                        Poster(m, if (here && j == at) Modifier.focusRequester(focus) else Modifier) { onPick(Spotted(row.name, m.id)) }
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; withFrameNanos { }; runCatching { focus.requestFocus() } }
}

@Composable
fun Poster(m: Title, modifier: Modifier = Modifier, badge: String? = m.badge, onHold: (() -> Unit)? = null, onPick: () -> Unit) {
    Button(
        onPick, modifier.width(140.dp).height(250.dp), onLongClick = onHold,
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
                badge?.let { Text(it, Modifier.align(Alignment.TopEnd).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 2.dp), white, 13.sp) }
                if (m.part > 0) TimeBar(m.part, Modifier.align(Alignment.BottomCenter).fillMaxWidth(), 6)
            }
            Text(m.title, Modifier.padding(top = 4.dp), fontSize = 14.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun TimeBar(part: Float, modifier: Modifier, height: Int) {
    Box(modifier.height(height.dp).background(Color(0xFF5A6773))) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(accent))
    }
}

/** [titles] are the viewer's own. [others] is what the provider has for [typed], and [status] says how that search is going. */
@Composable
fun <T : Title> TitleSearchScreen(
    name: String, titles: List<T>, others: List<T>, status: String, typed: String, last: String?,
    onType: (String) -> Unit, onAdd: (T) -> Unit, onPick: (T) -> Unit,
) {
    val found = remember(titles, others, typed) { withFound(searchTitles(titles, typed), others) }
    val box = remember { FocusRequester() }
    val result = remember { FocusRequester() }
    val back = remember { found.indexOfFirst { it.id == last } }      // set when returning from a title
    var listed by remember { mutableIntStateOf(back.coerceAtLeast(0)) }
    Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 28.dp)) {
        Text("Search ${name.lowercase()}", color = white, fontSize = 32.sp)
        BasicTextField(
            typed, { listed = 0; onType(it) },
            Modifier.padding(top = 14.dp).width(700.dp).background(Color(0xFF1C2C3A), RoundedCornerShape(10.dp)).padding(16.dp).focusRequester(box),
            textStyle = TextStyle(white, 26.sp), cursorBrush = SolidColor(white), singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions { defaultKeyboardAction(ImeAction.Done); runCatching { result.requestFocus() } },
        )
        Text(
            status.ifEmpty { if (found.isEmpty()) "Nothing matches" else "✓ is in your library. To add another, hold OK on it." },
            Modifier.padding(top = 14.dp), quiet, 20.sp,
        )
        LazyVerticalGrid(
            GridCells.Adaptive(140.dp), Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(found, key = { _, m -> m.id }) { i, m ->
                Poster(m, if (i == listed) Modifier.focusRequester(result) else Modifier, searchBadge(m), { onAdd(m) }) { onPick(m) }
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { (if (back >= 0) result else box).requestFocus() } }
}

/** One movie: what it is about, and where to start it. */
@Composable
fun MovieScreen(m: Movie, onAdd: (() -> Unit)?, onPlay: (Feature, startSeconds: Int) -> Unit) {
    val focus = remember { FocusRequester() }
    // A button that takes focus while the page is still appearing keeps its unfocused look, so hold focus back.
    var ready by remember(m.id) { mutableStateOf(false) }
    val button = Modifier.focusProperties { canFocus = ready }
    val offer = remember(m.id) { !m.picked }                // the button stays after adding, so the focus does too
    Box(Modifier.fillMaxSize()) {
        if (m.backdrop != null) {
            AsyncImage(rememberPicture(m.backdrop), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.45f)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(page, page.copy(alpha = 0.75f), Color.Transparent))))
        }
        Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 40.dp), Arrangement.spacedBy(36.dp)) {
            if (m.poster != null) AsyncImage(
                rememberPicture(m.poster), null, Modifier.size(200.dp, 300.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
            )
            Column(Modifier.width(560.dp), Arrangement.spacedBy(14.dp)) {
                Text(m.title, color = white, fontSize = 34.sp, lineHeight = 40.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (m.facts.isNotEmpty()) Text(m.facts, color = quiet, fontSize = 18.sp)
                if (m.plot.isNotEmpty()) Text(m.plot, color = white, fontSize = 19.sp, lineHeight = 26.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(16.dp)) {
                    if (m.position > 0) {
                        Button({ onPlay(m.feature, m.position) }, button.focusRequester(focus)) { Text("Resume at ${clockTime(m.position.toLong())}", fontSize = 22.sp) }
                        Button({ onPlay(m.feature, 0) }, button) { Text("Start over", fontSize = 22.sp) }
                    } else {
                        Button({ onPlay(m.feature, 0) }, button.focusRequester(focus)) { Text("Play", Modifier.padding(horizontal = 20.dp), fontSize = 22.sp) }
                    }
                }
                if (m.feature4k != null || (offer && onAdd != null)) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    m.feature4k?.let { f ->
                        Button({ onPlay(f, m.position) }, button) { Text(if (m.position > 0) "Resume in 4K" else "Play in 4K", fontSize = 22.sp) }
                    }
                    if (offer && onAdd != null) AddButton(m.picked, button, onAdd)
                }
            }
        }
    }
    LaunchedEffect(m.id, m.position > 0) {
        repeat(3) { withFrameNanos { } }
        ready = true
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
}

@Composable
fun AddButton(picked: Boolean, modifier: Modifier, onAdd: () -> Unit) =
    Button(onAdd, modifier) { Text(if (picked) "✓ In your library" else "Add to my library", fontSize = 22.sp) }

/** OK pauses and opens the menu. Left goes back 10 seconds and right goes forward 30. */
@Composable
fun MoviePlayerScreen(feature: Feature, startSeconds: Int, managerUrl: String, language: String, onPlace: (Int, Int) -> Unit, onEnd: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val film = remember(feature.id, startSeconds) { MoviePlayer(context, managerUrl, language, feature, startSeconds, onPlace, onEnd) }
    DisposableEffect(film) { onDispose { film.release() } }
    var menu by remember { mutableStateOf(false) }
    var presses by remember { mutableIntStateOf(0) }
    var bar by remember { mutableStateOf(false) }
    val screen = remember { FocusRequester() }
    val s = film.status

    fun openMenu() { film.pause(); menu = true }
    fun closeMenu() { menu = false; film.play() }
    fun skip(seconds: Int) { film.skip(seconds); presses++ }
    BackHandler { if (menu) closeMenu() else onClose() }
    LaunchedEffect(presses) { if (presses > 0) { bar = true; delay(4_000); bar = false } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
            update = { it.player = film.player },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().focusRequester(screen).onKeyEvent { e ->
                if (menu) return@onKeyEvent false
                val down = e.type == KeyEventType.KeyDown
                when (e.key) {
                    // Holding left or right keeps skipping.
                    Key.DirectionLeft, Key.MediaRewind -> { if (down) skip(-10); true }
                    Key.DirectionRight, Key.MediaFastForward -> { if (down) skip(30); true }
                    Key.DirectionUp, Key.DirectionDown -> { if (down) presses++; true }
                    Key.DirectionCenter, Key.Enter, Key.Menu, Key.MediaPlayPause, Key.MediaPause -> { if (!down) openMenu(); true }
                    else -> false
                }
            }.focusable(!menu)
        )
        LaunchedEffect(menu) { if (!menu) runCatching { screen.requestFocus() } }

        if (s.message.isNotEmpty()) {
            Text(
                s.message, Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp),
                white, 24.sp,
            )
        }
        if (menu || bar || s.skipping) {
            val focus = remember { FocusRequester() }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp).width(820.dp)
                    .background(Color(0xE60B1620), RoundedCornerShape(16.dp)).padding(24.dp),
                Arrangement.spacedBy(14.dp),
            ) {
                Text(feature.title, color = white, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text(clockTime(s.position), color = white, fontSize = 20.sp)
                    TimeBar(if (s.length > 0) s.position / s.length.toFloat() else 0f, Modifier.weight(1f).clip(RoundedCornerShape(5.dp)), 10)
                    Text(clockTime(s.length), color = white, fontSize = 20.sp)
                }
                if (menu) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Button({ closeMenu() }, Modifier.focusRequester(focus)) { Text("Play", fontSize = 20.sp) }
                        if (s.hasSubtitles) Button({ film.showSubtitles(!s.subtitlesOn); closeMenu() }) {
                            Text(if (s.subtitlesOn) "Turn subtitles off" else "Turn subtitles on", fontSize = 20.sp)
                        }
                        Button({ menu = false; film.startOver() }) { Text("Start over", fontSize = 20.sp) }
                        Button(onClose) { Text("Stop watching", fontSize = 20.sp) }
                    }
                    if (!s.hasSubtitles) Text("No ${languageName(language)} subtitles in this ${feature.noun}", color = quiet, fontSize = 18.sp)
                    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
                }
            }
        }
    }
}
