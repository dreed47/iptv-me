package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text

/** Dark enough to read on any picture, and the picture still shows a little. */
private val panel = Color(0xEB0B1620)

/** What lies over the bottom of the picture while the viewer chooses something. Channels and movies share it. */
@Composable
fun PlayerPanel(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.padding(bottom = 28.dp).width(864.dp).background(panel, RoundedCornerShape(16.dp)).padding(horizontal = 24.dp, vertical = 20.dp),
    Arrangement.spacedBy(14.dp), content = content,
)

/**
 * The [on] choice has a check mark. The button with the focus is white. A button takes the focus only after it has been
 * drawn: a focus that arrives sooner, when the button before it goes away, does not turn it white.
 */
@Composable
fun PlayerButton(label: String, modifier: Modifier = Modifier, on: Boolean = false, onPick: () -> Unit) {
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withFrameNanos { }; ready = true }
    Button(
        onPick, modifier.focusProperties { canFocus = ready }.height(tall(44)),
        scale = ButtonDefaults.scale(focusedScale = 1.04f),
        colors = ButtonDefaults.colors(
            containerColor = Color(0x29FFFFFF), contentColor = white,
            focusedContainerColor = white, focusedContentColor = page,
        ),
        contentPadding = PaddingValues(horizontal = 20.dp),
    ) { Text(if (on) "✓ $label" else label, Modifier.fillMaxHeight().wrapContentHeight(), fontSize = 20.sp, fontWeight = weight(on), maxLines = 1) }
}

/** The channels next to the one playing: its own source, with the favorites at the top. */
fun Config.beside(c: Channel) = listOf(c).favoritesFirst()

/** All channels in a list over the left of the picture, which keeps playing. It opens on channel [playing]. */
@Composable
fun ChannelList(channels: List<Channel>, playing: String, guide: Guide, onPick: (Channel) -> Unit) {
    val favorites = channels.count { it.favorite }
    val at = channels.indexOfFirst { it.key == playing }.coerceAtLeast(0)
    val state = rememberLazyListState((gridStart(at, favorites, channels.size, 1) - 1).coerceAtLeast(0))
    val focus = remember { FocusRequester() }
    val now = rememberNow()
    LazyColumn(
        Modifier.width(430.dp).fillMaxHeight().background(panel).focusGroup(), state,
        PaddingValues(start = 28.dp, end = 16.dp, top = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        fun part(list: List<Channel>) = items(list, key = { it.key }) { c ->
            ChannelLine(c, guide, now, c.key == playing, if (c.key == channels[at].key) Modifier.focusRequester(focus) else Modifier) { onPick(c) }
        }
        if (favorites in 1 until channels.size) {
            item(key = "favorites") { Text("Favorites", color = quiet, fontSize = 18.sp) }
            part(channels.take(favorites))
            item(key = "others") {
                Column(Modifier.padding(top = 4.dp)) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(quiet))
                    Text("All channels", Modifier.padding(top = 8.dp), quiet, 18.sp)
                }
            }
            part(channels.drop(favorites))
        } else part(channels)
    }
    LaunchedEffect(Unit) { focus.requestSoon() }
}

@Composable
private fun ChannelLine(c: Channel, guide: Guide, now: Long, playing: Boolean, modifier: Modifier, onPick: () -> Unit) = Button(
    onPick, modifier.fillMaxWidth().height(tall(76)),
    shape = ButtonDefaults.shape(RoundedCornerShape(10.dp)),
    scale = ButtonDefaults.scale(focusedScale = 1.02f),
    colors = ButtonDefaults.colors(
        containerColor = Color.Transparent, contentColor = white,
        focusedContainerColor = white, focusedContentColor = page,
    ),
    contentPadding = PaddingValues(6.dp),
) {
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        ChannelPicture(c, 72.dp, 52.dp)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            val (show, next) = (guide[c.key] ?: emptyList()).nowAndNext(now)
            Text(if (playing) "✓ ${c.label}  (watching)" else c.label, fontWeight = weight(playing), fontSize = 14.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (show != null) Text(show.title, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (next != null) Text("${clock(next.start)}  ${next.title}", fontSize = 14.sp, lineHeight = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
