package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONException

const val PER_LINE = 7

/** A page with headings and lines of pictures under them. */
data class Section<T>(val name: String, val lines: List<List<T>>)

/** Where to start the list so that the line with [found] shows with its heading or the line before it. The page has one item above the first heading. */
fun <T> List<Section<T>>.startAt(found: (T) -> Boolean): Int {
    var item = 1
    for (s in this) {
        val line = s.lines.indexOfFirst { it.any(found) }
        if (line >= 0) return if (this[0] === s && line == 0) 0 else item + line
        item += 1 + s.lines.size
    }
    return 0
}

/** Who is in what's on, and what else they were in. Covers the whole screen, also over a paused movie. */
@Composable
fun CastPages(book: CastBook, server: Server, onOpen: (Title) -> Unit, onList: (Title) -> Unit, onMissing: (Title) -> Unit) {
    val v = book.view ?: return
    Box(Modifier.fillMaxSize().background(page)) {
        key(v.of, v.person) { if (v.person.isEmpty()) CastPage(book, v, server) else ActorPage(book, v, server, onOpen, onList, onMissing) }
    }
}

/** Reads until it works, unless it is [here] already. Returns what to show meanwhile. */
@Composable
private fun <T> reading(here: Boolean, what: String, read: () -> T, keep: (T) -> Unit): String {
    var message by remember { mutableStateOf("Getting $what") }
    LaunchedEffect(Unit) {
        while (!here) {
            try {
                keep(withContext(Dispatchers.IO) { read() })
                break
            } catch (e: IOException) {
                message = "Can't get $what right now. Still trying."
            } catch (e: JSONException) {
                message = "The settings server sent an answer this app can't read. Still trying."
            }
            delay(5_000)
        }
    }
    return message
}

@Composable
private fun CastPage(book: CastBook, v: CastView, server: Server) {
    BackHandler { book.view = null }
    val cast = book.casts[v.of]
    val message = reading(cast != null, "the cast", { server.cast(v.of) }) { book.casts[v.of] = it }
    val heading: @Composable () -> Unit = {
        Text("Cast of ${v.of.title}", Modifier.padding(top = 32.dp), white, 30.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (cast == null) Text(message, Modifier.padding(top = 20.dp), quiet, 20.sp)
        else if (cast.groups.isEmpty()) Text("No cast found for this title. Press Back to return.", Modifier.padding(top = 20.dp), quiet, 20.sp)
    }
    val sections = remember(cast) { cast?.groups.orEmpty().map { Section(it.name, it.faces.chunked(PER_LINE)) } }
    Sections(sections, cast?.credit.orEmpty(), { it.id == v.face }, heading) { face, modifier ->
        Tile(face.name, face.character, face.photo, modifier) { book.view = v.copy(person = face.id, face = face.id, role = "") }
    }
}

@Composable
private fun ActorPage(book: CastBook, v: CastView, server: Server, onOpen: (Title) -> Unit, onList: (Title) -> Unit, onMissing: (Title) -> Unit) {
    BackHandler { book.view = v.copy(person = "") }
    val actor = book.actors[v.person]
    val face = remember { book.casts[v.of]?.groups?.firstNotNullOfOrNull { g -> g.faces.find { it.id == v.person } } }
    val name = actor?.name ?: face?.name ?: ""
    val message = reading(actor != null, "their roles", { server.actor(v.person) }) { book.actors[v.person] = it }
    val heading: @Composable () -> Unit = {
        Row(Modifier.padding(top = 28.dp), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
            Box(Modifier.size(90.dp, 120.dp).clip(RoundedCornerShape(10.dp)).background(Color(0xFF46525E))) {
                (actor?.photo ?: face?.photo)?.let { AsyncImage(rememberPicture(it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, color = white, fontSize = 30.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!actor?.facts.isNullOrEmpty()) Text(actor!!.facts, color = quiet, fontSize = 18.sp)
                Text(
                    when {
                        actor == null -> message
                        actor.groups.isEmpty() -> "No roles found. Press Back to return."
                        actor.groups.any { g -> g.roles.any { it.owned } } -> "▶ You can watch it here. OK opens it. Hold OK for your watchlist."
                        else -> "None of these are available here"
                    },
                    color = quiet, fontSize = 18.sp,
                )
            }
        }
    }
    val sections = remember(actor) { actor?.groups.orEmpty().map { Section(it.name, it.roles.chunked(PER_LINE)) } }
    Sections(sections, actor?.credit.orEmpty(), { it.key == v.role }, heading) { role, modifier ->
        val t = role.title
        Tile(
            listOfNotNull(t.title, t.year?.let { "($it)" }).joinToString(" "), role.character, t.poster, modifier,
            badge = if (role.owned) checked("▶", t) else null, dim = !role.owned, onHold = if (role.owned) { { onList(t) } } else null,
        ) {
            if (role.owned) {
                book.view = v.copy(role = role.key)
                onOpen(t)
            } else onMissing(t)
        }
    }
}

/** The focus starts on the tile that was opened [last], or on the first one. */
@Composable
private fun <T> Sections(sections: List<Section<T>>, credit: String, last: (T) -> Boolean, heading: @Composable () -> Unit, tile: @Composable (T, Modifier) -> Unit) {
    val top = remember { FocusRequester() }
    val back = remember { FocusRequester() }
    // The page can appear before its people do, so the place is found when they arrive.
    key(sections.isEmpty()) {
        val state = rememberLazyListState(remember { sections.startAt(last) })
        val spot = remember { sections.indices.firstNotNullOfOrNull { s ->
            sections[s].lines.indices.firstNotNullOfOrNull { l -> sections[s].lines[l].indexOfFirst(last).takeIf { it >= 0 }?.let { Triple(s, l, it) } }
        } }
        // The first line of tiles pushes the heading up a little. That doesn't count as away from the top.
        val away by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
        BackToTop(away) {
            state.scrollToItem(0)
            top.requestSoon()
        }
        LazyColumn(Modifier.fillMaxSize(), state, PaddingValues(start = 48.dp, end = 48.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { Column { heading() } }
            sections.forEachIndexed { s, section ->
                item { Text(section.name, Modifier.padding(top = 10.dp), white, 22.sp) }
                itemsIndexed(section.lines) { l, line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        line.forEachIndexed { i, one ->
                            val here = Triple(s, l, i)
                            var modifier: Modifier = Modifier
                            if (here == Triple(0, 0, 0)) modifier = modifier.focusRequester(top)
                            if (here == spot) modifier = modifier.focusRequester(back)
                            tile(one, modifier)
                        }
                    }
                }
            }
            if (credit.isNotEmpty() && sections.isNotEmpty()) item { Text(credit, Modifier.padding(top = 12.dp), quiet, 14.sp) }
        }
        LaunchedEffect(Unit) { if (sections.isNotEmpty()) (if (spot != null) back else top).requestSoon() }
    }
}

/** A person with their part, or a title with the part in it. */
@Composable
private fun Tile(
    name: String, part: String, picture: String?, modifier: Modifier, badge: String? = null, dim: Boolean = false,
    onHold: (() -> Unit)? = null, onPick: () -> Unit,
) {
    Button(
        onPick, modifier.wholeInView().width(116.dp).height(165.dp + tall(73)), onLongClick = onHold,
        shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)), scale = ButtonDefaults.scale(focusedScale = 1.05f), contentPadding = PaddingValues(5.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxWidth().height(155.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF46525E)), Alignment.Center) {
                var loaded by remember(picture) { mutableStateOf(false) }
                if (!loaded) Text(name, Modifier.padding(6.dp), white, 14.sp, textAlign = TextAlign.Center, maxLines = 5)
                if (picture != null) AsyncImage(
                    rememberPicture(picture), null, Modifier.fillMaxSize(), onSuccess = { loaded = true }, contentScale = ContentScale.Crop, alpha = if (dim) 0.5f else 1f,
                )
                badge?.let { Text(marked(it), Modifier.align(Alignment.TopEnd).background(Color(0xCC000000)).padding(horizontal = 6.dp, vertical = 2.dp), white, 15.sp) }
            }
            Text(name, Modifier.padding(top = 4.dp), fontSize = 14.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (part.isNotEmpty()) Text(part, color = LocalContentColor.current.copy(alpha = 0.7f), fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
