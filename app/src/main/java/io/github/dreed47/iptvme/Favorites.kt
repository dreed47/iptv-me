package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Button
import androidx.tv.material3.Text

/** Puts [key] a number of places further on. The others close the gap. It stops at both ends. */
fun List<String>.slide(key: String, by: Int): List<String> {
    val from = indexOf(key)
    if (from < 0) return this
    return (this - key).toMutableList().apply { add((from + by).coerceIn(0, size), key) }
}

/** One line up or down in a grid. In the first line, up does nothing. Down from above a short last line goes to its end. */
fun List<String>.slideLine(key: String, down: Boolean, columns: Int): List<String> {
    val from = indexOf(key)
    return when {
        down && from / columns < lastIndex / columns -> slide(key, columns)
        !down && from >= columns -> slide(key, -columns)
        else -> this
    }
}

/** A favorite on the move: the arrows slide it, and OK drops it. The caller handles Back with [cancel]. */
class Moving {
    var channel by mutableStateOf<Channel?>(null)
        private set
    var order by mutableStateOf<List<String>>(emptyList())
        private set
    private var pressed = false

    fun start(c: Channel, favorites: List<Channel>) {
        order = favorites.map { it.key }
        channel = c
        pressed = false
    }

    fun cancel() {
        channel = null
    }

    /** The channels as they stand during the move. */
    fun arrange(channels: List<Channel>): List<Channel> {
        if (channel == null) return channels
        val place = order.withIndex().associate { (i, key) -> key to i }
        return channels.sortedBy { place[it.key] ?: order.size }
    }

    /** Takes the arrows and OK during a move. OK drops on release, so that release can't open the channel. */
    fun press(e: KeyEvent, columns: Int?, beforeMove: () -> Unit, onDrop: (List<String>) -> Unit): Boolean {
        val c = channel ?: return false
        val down = e.type == KeyEventType.KeyDown
        when (e.key) {
            Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> if (down) {
                val next = when (e.key) {
                    Key.DirectionLeft -> order.slide(c.key, -1)
                    Key.DirectionRight -> order.slide(c.key, 1)
                    else -> if (columns == null) order else order.slideLine(c.key, e.key == Key.DirectionDown, columns)
                }
                if (next != order) {
                    beforeMove()
                    order = next
                }
            }
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                if (down) pressed = true
                else if (pressed) {
                    channel = null
                    onDrop(order)
                }
            }
            else -> return false
        }
        return true
    }

    val hint get() = channel?.let { "Moving ${it.name}. Arrows move it, OK drops it, Back cancels." }
}

/** A frame around the channel that is on the move. */
fun Modifier.held(on: Boolean) = if (on) border(4.dp, gold, RoundedCornerShape(12.dp)) else this

/** What to do with a favorite, after holding OK on it. */
@Composable
fun FavoriteMenu(c: Channel, onMove: (() -> Unit)?, onRemove: () -> Unit, onClose: () -> Unit) =
    HoldMenu(c.label, listOfNotNull(onMove?.let { "Move" to it }, "Remove favorite" to onRemove), onClose)

/** What to do with a title that the viewer is in the middle of, after holding OK on it. */
@Composable
fun ContinueMenu(t: Title, onRemove: () -> Unit, onList: () -> Unit, onClose: () -> Unit) = HoldMenu(
    t.title,
    listOf("Remove from this row" to onRemove, (if (t.listed > 0) "Take off your watchlist" else "Add to your watchlist") to onList), onClose,
)

/** The [choices] for whatever OK was held on, with Cancel below them. */
@Composable
private fun HoldMenu(name: String, choices: List<Pair<String, () -> Unit>>, onClose: () -> Unit) {
    val focus = remember { FocusRequester() }
    Dialog(onClose) {
        TapsComeHere(onClose)
        val focusManager = LocalFocusManager.current
        // OK is still down from the hold. Letting go must not choose the first button.
        val leaving = remember { Leaving(focusManager).apply { hold() } }
        Column(
            Modifier.background(Color(0xFF1C2C3A), RoundedCornerShape(16.dp)).padding(28.dp).onPreviewKeyEvent(leaving::swallow),
            Arrangement.spacedBy(12.dp),
        ) {
            Text(name, Modifier.width(360.dp), white, 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            (choices + ("Cancel" to {})).forEachIndexed { i, (label, action) ->
                Button({ onClose(); action() }, Modifier.width(360.dp).then(if (i == 0) Modifier.focusRequester(focus) else Modifier)) {
                    Text(label, Modifier.padding(vertical = 4.dp), fontSize = 22.sp)
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestSoon() }
    }
}
