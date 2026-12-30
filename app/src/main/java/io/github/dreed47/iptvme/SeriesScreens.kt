package io.github.dreed47.iptvme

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val COUNTDOWN_SECONDS = 10

private fun seasonName(season: Int) = if (season == 0) "Specials" else "Season $season"

/** One series: the button for the next episode, then the seasons and their episodes. [last] is the episode just looked at. */
@Composable
fun SeriesScreen(show: Series, last: Episode?, onList: () -> Unit, onLibrary: (() -> Unit)?, onCast: (() -> Unit)?, like: LikeThese, onPlay: (Episode, startSeconds: Int) -> Unit, onOpen: (Episode) -> Unit) {
    val seasons = show.seasons
    var season by remember(show.id) { mutableIntStateOf(last?.season ?: show.next?.season ?: seasons.firstOrNull() ?: 1) }
    val episodes = remember(show, season) { show.episodes.filter { it.season == season } }
    val top = remember { FocusRequester() }
    val row = remember { FocusRequester() }
    val back = remember { episodes.indexOfFirst { it.id == last?.id } }
    var ready by remember { mutableStateOf(false) }         // see MovieScreen
    val button = Modifier.focusProperties { canFocus = ready }

    val state = rememberLazyListState(if (back >= 0) back + 1 else 0)
    val likeRow = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    suspend fun toLike() {
        state.scrollToItem(1 + if (episodes.isEmpty()) 0 else 1 + episodes.size)
        likeRow.requestSoon()
    }
    BackToTop(state.canScrollBackward) {
        state.scrollToItem(0)
        top.requestSoon()
    }

    Box(Modifier.fillMaxSize()) {
        Backdrop(show.backdrop)
        LazyColumn(
            Modifier.fillMaxSize(), state,
            PaddingValues(horizontal = 48.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "top") {
                Row(Modifier.wholeInView().fillMaxWidth().padding(bottom = 10.dp), Arrangement.spacedBy(28.dp)) {
                    if (show.poster != null) AsyncImage(
                        rememberPicture(show.poster), null, Modifier.size(150.dp, 225.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
                    )
                    Column(Modifier.width(620.dp), Arrangement.spacedBy(10.dp)) {
                        Text(show.title, color = white, fontSize = 32.sp, lineHeight = 38.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (show.facts.isNotEmpty()) Text(show.facts, color = quiet, fontSize = 17.sp)
                        show.latest()?.let { Text("Latest episode: ${airDate(it)}", color = quiet, fontSize = 17.sp) }
                        if (show.plot.isNotEmpty()) Text(show.plot, color = white, fontSize = 17.sp, lineHeight = 23.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        val next = show.next
                        val first = show.episodes.firstOrNull()
                        FlowRow(Modifier.padding(top = 4.dp), Arrangement.spacedBy(16.dp), Arrangement.spacedBy(10.dp)) {
                            if (next != null) {
                                Button({ onPlay(next, next.position) }, button.focusRequester(top)) {
                                    Text("${if (next.position > 0) "Resume" else "Play"} ${next.code}", fontSize = 22.sp)
                                }
                                if (next.position > 0) Button({ onPlay(next, 0) }, button) { Text("Start over", fontSize = 22.sp) }
                            } else if (first != null) {
                                Button({ onPlay(first, 0) }, button.focusRequester(top)) { Text("Watch again from ${first.code}", fontSize = 22.sp) }
                            }
                            // The row itself is below the episodes, which can be a long way down.
                            if (like.titles.isNotEmpty()) Button({ scope.launch { toLike() } }, button) { Text("More like this", fontSize = 22.sp) }
                        }
                        ListButtons(show, button, onList, onLibrary, onCast)
                        if (next != null && next.name.isNotEmpty()) Text(next.name, color = quiet, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (first == null) Text("The provider sent no episodes for this series. Try again later.", color = quiet, fontSize = 20.sp)
                    }
                }
            }
            if (episodes.isNotEmpty()) item(key = "seasons") {
                Column {
                    LazyRow(state = rememberLazyListState((seasons.indexOf(season) - 2).coerceAtLeast(0)), modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp)) {
                        items(seasons, key = { it }) { s ->
                            // Without this, Right on the last season jumps up to the buttons above.
                            val end = if (s == seasons.last()) Modifier.focusProperties { right = FocusRequester.Cancel } else Modifier
                            Button({ season = s }, button.then(end), scale = ButtonDefaults.scale(focusedScale = 1.04f)) {
                                Text(seasonName(s), Modifier.underlined(s == season), fontSize = 18.sp, fontWeight = weight(s == season))
                                Text("(${show.count(s)})", Modifier.padding(start = 8.dp).alpha(0.75f), fontSize = 13.sp)
                            }
                        }
                    }
                    show.missing(season)?.let { Text(it, Modifier.padding(start = 4.dp, bottom = 4.dp), quiet, 16.sp) }
                }
            }
            items(episodes, key = { it.id }) { e ->
                Button(
                    { onOpen(e) }, button.fillMaxWidth().then(if (e.id == last?.id) Modifier.focusRequester(row) else Modifier),
                    shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)), scale = ButtonDefaults.scale(focusedScale = 1.02f),
                    contentPadding = PaddingValues(8.dp),
                ) {
                    EpisodePicture(e)
                    Column(Modifier.padding(start = 16.dp).weight(1f)) {
                        Text(e.line, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (e.plot.isNotEmpty()) Text(e.plot, Modifier.alpha(0.8f), fontSize = 15.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (e.new) NewBadge(Modifier.padding(horizontal = 14.dp))
                    if (e.watched) Text("✓ Watched", Modifier.padding(horizontal = 14.dp), fontSize = 16.sp)
                    if (e.aired != null || e.seconds >= 60) Column(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(4.dp), Alignment.End) {
                        e.aired?.let { Text(airDate(it), fontSize = 16.sp) }
                        if (e.seconds >= 60) Text(spokenLength(e.seconds), fontSize = 16.sp)
                    }
                }
            }
            if (like.titles.isNotEmpty()) item(key = "like") { LikeRow(like, button, likeRow) }
        }
    }
    LaunchedEffect(show.id) {
        repeat(3) { withFrameNanos { } }
        ready = true
        withFrameNanos { }
        if (back < 0 && like.titles.any { it.homeKey == like.back }) toLike()
        else runCatching { (if (back >= 0) row else top).requestFocus() }
    }
}

/** A scene from the episode, with a bar when it was left part way. */
@Composable
private fun EpisodePicture(e: Episode) {
    Box(Modifier.size(142.dp, 80.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF46525E))) {
        e.picture?.let { AsyncImage(rememberPicture(it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (e.position > 0 && e.seconds > 0) TimeBar(e.position / e.seconds.toFloat(), Modifier.align(Alignment.BottomCenter).fillMaxWidth(), 6)
    }
}

@Composable
private fun Backdrop(url: String?) {
    if (url == null) return
    AsyncImage(rememberPicture(url), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.3f)
    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(page, page.copy(alpha = 0.75f), page.copy(alpha = 0.3f)))))
}

/** One episode: what it is about, where to start it, and whether it counts as watched. */
@Composable
fun EpisodeScreen(show: Series, e: Episode, onCast: (() -> Unit)?, onPlay: (startSeconds: Int) -> Unit, onMark: (Boolean) -> Unit) {
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }         // see MovieScreen
    val button = Modifier.focusProperties { canFocus = ready }
    Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 40.dp), Arrangement.spacedBy(36.dp)) {
        Column(Modifier.weight(1f), Arrangement.spacedBy(14.dp)) {
            Text(show.title, color = quiet, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(e.name.ifEmpty { e.code }, color = white, fontSize = 34.sp, lineHeight = 40.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(e.code, e.aired?.let(::airDate), if (e.seconds >= 60) spokenLength(e.seconds) else null, if (e.watched) "✓ Watched" else null).joinToString("  ·  "), color = quiet, fontSize = 18.sp)
            if (e.plot.isNotEmpty()) Text(e.plot, color = white, fontSize = 19.sp, lineHeight = 26.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
            Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(16.dp)) {
                Button({ onPlay(e.position) }, button.focusRequester(focus)) {
                    Text(if (e.position > 0) "Resume at ${clockTime(e.position.toLong())}" else "Play", fontSize = 22.sp)
                }
                if (e.position > 0) Button({ onPlay(0) }, button) { Text("Start over", fontSize = 22.sp) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (onCast != null) Button(onCast, button) { Text("Cast", fontSize = 22.sp) }
                Button({ onMark(!e.watched) }, button) { Text(if (e.watched) "Mark as not watched" else "Mark as watched", fontSize = 22.sp) }
            }
        }
        if (e.picture != null) AsyncImage(
            rememberPicture(e.picture), null, Modifier.size(320.dp, 180.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
        )
    }
    LaunchedEffect(Unit) {
        repeat(3) { withFrameNanos { } }
        ready = true
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
}

/** Between two episodes. With [ask] it waits for an answer, otherwise the next one starts by itself. Nothing streams meanwhile. */
@Composable
fun UpNextScreen(show: Series, next: Episode, ask: Boolean, onPlay: () -> Unit, onStop: () -> Unit) {
    var left by remember { mutableIntStateOf(COUNTDOWN_SECONDS) }
    val focus = remember { FocusRequester() }
    BackHandler(onBack = onStop)
    Column(Modifier.fillMaxSize().padding(48.dp), Arrangement.spacedBy(18.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Text(if (ask) "Still watching?" else "Next episode in $left", color = white, fontSize = 38.sp)
        if (next.picture != null) AsyncImage(
            rememberPicture(next.picture), null, Modifier.size(320.dp, 180.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop,
        )
        Text(show.title, color = quiet, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOf(next.code, next.name).filter { it.isNotEmpty() }.joinToString("  ·  "), color = white, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Button(onPlay, Modifier.focusRequester(focus)) { Text(if (ask) "Keep watching" else "Play now", fontSize = 22.sp) }
            Button(onStop) { Text("Stop", fontSize = 22.sp) }
        }
    }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { focus.requestFocus() }
        if (ask) return@LaunchedEffect
        while (left > 0) {
            delay(1000)
            left--
        }
        onPlay()
    }
}
