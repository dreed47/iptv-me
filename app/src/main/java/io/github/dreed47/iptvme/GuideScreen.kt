package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import java.time.Instant
import kotlinx.coroutines.delay

private const val ROWS = 4
private val nameWidth = 200.dp
private val rowHeight = 62.dp
private val halfHourWidth = 232.dp
private val onNow = Color(0xFF2B4257)
private val later = Color(0xFF1A2835)
private val dark = Color(0xFF0B1620)

/** Seconds since 1970, updated as each minute begins. */
@Composable
fun rememberNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis() / 1000) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000 + 50)
            now = System.currentTimeMillis() / 1000
        }
    }
    return now
}

/**
 * Channels down the side, times across the top. The whole grid is one focus target that keeps its own
 * place, because boxes of every width make the usual arrow-key guessing jump around. Only a new press of
 * Up on the first row leaves it, so holding Up stops there. Holding OK calls [onFavorite].
 */
@Composable
fun GuideScreen(all: List<Channel>, guide: Guide, last: String?, inside: Boolean, onLeave: () -> Unit, onFavorite: ((Channel) -> Unit)?, onPick: (Channel) -> Unit) {
    // Favorites come first, in the viewer's order. Of the others, those without listings go last, so they don't break up the ones that have some.
    val channels = remember(all, guide) { all.sortedBy { guide[it.key].isNullOrEmpty() }.favoritesFirst() }
    val now = rememberNow()
    var picked by remember { mutableStateOf(Spot.start(channels.indexOfFirst { it.key == last }.coerceAtLeast(0), now)) }
    var top by remember { mutableIntStateOf(picked.row - ROWS / 2) }
    val spot = picked.onTime(now).let { it.copy(row = it.row.coerceIn(channels.indices)) }
    val first = top.coerceIn(spot.row - ROWS + 1, spot.row).coerceIn(0, maxOf(0, channels.size - ROWS))
    val channel = channels[spot.row]
    val shows = guide[channel.key] ?: emptyList()
    val cell = spot.cell(shows, now)

    fun move(to: Spot) {
        picked = to
        top = first
    }
    fun rows(count: Int) = move(spot.copy(row = (spot.row + count).coerceIn(channels.indices)))

    BackToTop(inside) {
        onLeave()
        picked = spot.copy(row = 0)
        top = 0
    }

    var asked by remember { mutableStateOf<Channel?>(null) }        // the favorite whose menu is open
    asked?.let { c -> FavoriteMenu(c, onMove = null, onRemove = { onFavorite?.invoke(c) }, onClose = { asked = null }) }
    // A new favorite goes to the end of the favorites, and the viewer goes with it.
    fun hold() {
        if (channel.favorite) asked = channel
        else {
            val end = channels.count { it.favorite }
            picked = spot.copy(row = end)
            top = end - ROWS / 2
            onFavorite?.invoke(channel)
        }
    }

    val focus = remember { FocusRequester() }
    var pressed by remember { mutableStateOf(false) }               // OK is down, and not held yet
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().focusRequester(focus).onFocusChanged { focused = it.isFocused }.onKeyEvent { e ->
            val down = e.type == KeyEventType.KeyDown
            when (e.key) {
                Key.DirectionUp -> if (down) {
                    if (spot.row == 0 && e.nativeKeyEvent.repeatCount == 0) return@onKeyEvent false
                    rows(-1)
                }
                Key.DirectionDown -> if (down) rows(1)
                Key.ChannelUp, Key.PageUp -> if (down) rows(-ROWS)
                Key.ChannelDown, Key.PageDown -> if (down) rows(ROWS)
                Key.DirectionLeft -> if (down) move(spot.left(shows, now))
                Key.DirectionRight -> if (down) move(spot.right(shows, now))
                // On release, or the player would take the release as a press of its own.
                Key.DirectionCenter, Key.Enter -> when {
                    down && e.nativeKeyEvent.repeatCount == 0 -> pressed = true
                    down -> if (pressed && onFavorite != null) {
                        pressed = false
                        hold()
                    }
                    pressed -> {
                        pressed = false
                        if (cell.start <= now) onPick(channel)
                    }
                }
                else -> return@onKeyEvent false
            }
            true
        }.focusable().padding(start = 32.dp, end = 32.dp, top = 6.dp),
    ) {
        Details(cell, now, onFavorite != null)
        Row(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
            Text(clock(now), Modifier.width(nameWidth), white, 18.sp, fontWeight = FontWeight.Bold)
            repeat(3) { Text(clock(spot.from + it * Spot.HALF_HOUR), Modifier.width(halfHourWidth), quiet, 18.sp) }
        }
        for (row in first until minOf(first + ROWS, channels.size)) {
            val c = channels[row]
            key(c.key) {
                val lastFavorite = c.favorite && channels.getOrNull(row + 1)?.favorite == false
                Row(Modifier.drawBehind {
                    val y = size.height - 2.dp.toPx()
                    if (lastFavorite) drawLine(quiet, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                }.padding(bottom = 5.dp).height(rowHeight)) {
                    Row(Modifier.width(nameWidth).fillMaxHeight().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        ChannelPicture(c, 70.dp, 48.dp, c.favorite)
                        Column(Modifier.padding(start = 8.dp)) {
                            val top = c.number.ifEmpty { c.tag ?: "" }
                            if (top.isNotEmpty()) Text(top, color = white, fontSize = 16.sp, lineHeight = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Text(c.name, color = quiet, fontSize = 14.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    Box(Modifier.width(halfHourWidth * 3).fillMaxHeight()) {
                        val selected = if (row == spot.row) cell.show else null
                        cells(guide[c.key] ?: emptyList(), spot.from, spot.from + Spot.WINDOW).forEach {
                            // An empty stretch has no show to compare, so compare the time instead.
                            val here = row == spot.row && if (it.show != null) it.show == selected else spot.at in it.start until it.end
                            ShowBox(it, spot.from, here, focused, now)
                        }
                    }
                }
            }
        }
    }
    // Without a channel to go back to, the focus stays in the menus above.
    LaunchedEffect(Unit) { if (last != null) focus.requestSoon() }
}

@Composable
private fun ShowBox(cell: Cell, from: Long, selected: Boolean, focused: Boolean, now: Long) {
    fun width(seconds: Long) = halfHourWidth * (seconds.toFloat() / Spot.HALF_HOUR)
    val fill = if (selected && focused) white else if (cell.show != null && now in cell.start until cell.end) onNow else later
    Box(
        Modifier.offset(x = width(cell.start - from)).width(width(cell.end - cell.start)).fillMaxHeight()
            .padding(end = 4.dp).background(fill, RoundedCornerShape(8.dp))
            // The chosen show keeps an outline while the focus is in the menus above.
            .then(if (selected && !focused) Modifier.border(2.dp, accent, RoundedCornerShape(8.dp)) else Modifier).padding(horizontal = 10.dp),
        Alignment.CenterStart,
    ) {
        if (width(cell.end - cell.start) < 56.dp) return@Box     // too narrow to read: Details has the title
        val began = cell.show != null && cell.show.start < from
        Text(
            (if (began) "‹ " else "") + (cell.show?.title ?: "No listings"),
            color = if (selected && focused) dark else if (cell.show == null) quiet else white,
            fontSize = 18.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The selected show in full. Always the same height, so the grid never jumps. */
@Composable
private fun Details(cell: Cell, now: Long, favorites: Boolean) {
    val show = cell.show
    Column(Modifier.fillMaxWidth().height(tall(106)), Arrangement.spacedBy(3.dp)) {
        Text(show?.title ?: "No listings", color = white, fontSize = 26.sp, lineHeight = 30.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val until = show?.let { " to ${clock(it.end)}.  " } ?: ""
        val line = when {
            show == null -> if (cell.start <= now) "Press OK to watch this channel." else ""
            cell.start <= now -> "${clock(show.start)}${until}On now. Press OK to watch."
            else -> "${gameTime(Instant.ofEpochSecond(show.start), Instant.ofEpochSecond(now))}${until}Not on yet."
        }
        Text(marked(if (favorites) "$line  Hold OK for favorites ★".trim() else line), color = white, fontSize = 18.sp, maxLines = 1)
        val about = listOf(show?.episode ?: "", show?.about ?: "").filter { it.isNotEmpty() }.joinToString(". ")
        Text(about, color = quiet, fontSize = 17.sp, lineHeight = 21.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
