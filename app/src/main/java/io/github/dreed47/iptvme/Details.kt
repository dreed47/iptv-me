package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

private const val DETAILS_PAUSE_MILLIS = 500L
private const val DETAILS_HEIGHT = 128

/** What the strip above the rows is about: the [Title] or [Channel] that has, or last had, the focus. */
class Preview(first: Any?) {
    var wanted by mutableStateOf(first)
}

/** Null on a page without a strip of details. */
val LocalPreview = staticCompositionLocalOf<Preview?> { null }

private fun nameOf(thing: Any?) = when (thing) {
    is Title -> thing.homeKey
    is Channel -> "c:" + thing.key
    else -> null
}

/** The strip above the rows tells about [thing] while this has the focus, also when [thing] itself changes meanwhile. */
@Composable
fun Modifier.previewed(thing: Any): Modifier {
    val preview = LocalPreview.current ?: return this
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(focused, thing) { if (focused) preview.wanted = thing }
    return onFocusChanged { focused = it.isFocused }
}

/** The line under the name of a show that is on: "Until 8:00 PM  ·  25 min left". */
fun timeLeft(show: Show, now: Long): String {
    val left = ((show.end - now + 59) / 60).coerceAtLeast(1).toInt() * 60
    return "Until ${clock(show.end)}  ·  ${spokenLength(left)} left"
}

/** Follows the focus after a short pause, so moving fast along a row stays smooth. The remote can't go into it. */
@Composable
fun DetailsStrip(preview: Preview, guide: Guide = emptyMap(), now: Long = 0) {
    val wanted = preview.wanted
    var shown by remember { mutableStateOf(wanted) }
    LaunchedEffect(wanted) {
        if (shown != null && nameOf(shown) != nameOf(wanted)) delay(DETAILS_PAUSE_MILLIS)
        shown = wanted
    }
    Box(Modifier.fillMaxWidth().height(DETAILS_HEIGHT.dp)) {
        when (val it = shown) {
            is Title -> TitleDetails(it)
            is Channel -> ChannelDetails(it, guide, now)
        }
    }
}

@Composable
private fun TitleDetails(t: Title) {
    t.backdrop?.let { url ->
        Box(Modifier.fillMaxSize(), Alignment.CenterEnd) {
            Box(Modifier.fillMaxHeight().aspectRatio(2.2f)) {
                AsyncImage(rememberPicture(url), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = 0.8f)
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to page, 0.5f to Color.Transparent)))
            }
        }
    }
    Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 4.dp), Arrangement.spacedBy(18.dp)) {
        if (t.backdrop == null) t.poster?.let {
            AsyncImage(rememberPicture(it), null, Modifier.fillMaxHeight().aspectRatio(2 / 3f).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        }
        Lines(t.title, t.facts, t.plot, Modifier.fillMaxWidth(if (t.backdrop == null) 1f else 0.7f))
    }
}

@Composable
private fun ChannelDetails(c: Channel, guide: Guide, now: Long) {
    val (show, next) = (guide[c.key] ?: emptyList()).nowAndNext(now)
    Row(Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 4.dp), Arrangement.spacedBy(18.dp)) {
        ChannelPicture(c, 160.dp, 106.dp)
        val later = next?.let { "Next at ${clock(it.start)}: ${it.title}" }.orEmpty()
        if (show == null) Lines(c.label, "", later.ifEmpty { "No TV listings for this channel" }, Modifier)
        else {
            val about = listOf(show.episode, show.about).filter { it.isNotEmpty() }.joinToString("  ·  ")
            Lines(show.title, "${c.label}  ·  ${timeLeft(show, now)}", about, Modifier, later)
        }
    }
}

@Composable
private fun Lines(name: String, facts: String, about: String, modifier: Modifier, last: String = "") {
    Column(modifier) {
        Text(name, color = white, fontSize = 25.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (facts.isNotEmpty()) Text(facts, Modifier.padding(top = 2.dp), quiet, 17.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (about.isNotEmpty()) Text(
            about, Modifier.padding(top = 4.dp), white, 17.sp, lineHeight = 22.sp, maxLines = if (last.isEmpty()) 2 else 1, overflow = TextOverflow.Ellipsis,
        )
        if (last.isNotEmpty()) Text(last, Modifier.padding(top = 4.dp), quiet, 17.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
