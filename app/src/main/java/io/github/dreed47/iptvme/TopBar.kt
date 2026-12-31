package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

val chosen = Color(0xFF2F6FB0)

/** One entry of the menu bar. */
data class Tab(val name: String, val open: () -> Unit)

/** The tab that shows as a magnifying glass. */
const val SEARCH = "Search"

/** The viewer's name in the menu bar. Choosing it runs [open]. */
class ProfileButton(val name: String, val picture: String?, val open: () -> Unit)

/** The menu bar, for the page below it. */
class Bar {
    val here = FocusRequester()
    var inPage by mutableStateOf(false)         // the focus is below the bar
    private var stays = false                   // the page that opens next leaves the focus on the bar

    /** Back: the focus goes up to the bar, and stays there while the page opens again at the top. */
    fun goUp() {
        stays = true
        here.requestFocus()
    }

    fun stayFor(open: () -> Unit) {
        stays = true
        open()
    }

    /** A page that opens calls this to get the focus on [first]. */
    suspend fun arrive(first: FocusRequester) {
        val to = if (stays) here else first
        stays = false
        to.requestSoon()
    }
}

/** Null on a page that has the whole screen. */
val LocalBar = staticCompositionLocalOf<Bar?> { null }

/**
 * A blue line under a button's text: this is the page or list that is open. It stays when the focus
 * moves on, so the only filled button on a page is always the one with the focus.
 */
@Composable
fun Modifier.underlined(on: Boolean): Modifier {
    if (!on) return this
    val color = if (LocalContentColor.current.luminance() < 0.5f) chosen else accent
    return drawBehind {
        drawRoundRect(color, Offset(0f, size.height + 0.5.dp.toPx()), Size(size.width, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
    }
}

/** The weight of a choice's text: bold for the one that is [on]. */
fun weight(on: Boolean) = if (on) FontWeight.Bold else FontWeight.Normal

/** A button that opens a page or list. The one that is [on] has a blue line. The one with the focus is white. */
@Composable
fun ChoiceButton(label: String, on: Boolean, modifier: Modifier = Modifier, size: TextUnit = 18.sp, onPick: () -> Unit) {
    ChoiceButton(modifier, size, onPick) {
        Text(label, Modifier.underlined(on), fontSize = size, fontWeight = weight(on), maxLines = 1)
    }
}

/** A choice of block size: a picture of [columns] blocks side by side. */
@Composable
fun BlocksButton(label: String, columns: Int, on: Boolean, onPick: () -> Unit) {
    ChoiceButton(Modifier.semantics { contentDescription = label }, 18.sp, onPick) {
        val color = LocalContentColor.current
        Canvas(Modifier.underlined(on).padding(bottom = 2.dp).size(26.dp, 18.dp)) {
            val gap = 2.5.dp.toPx()
            val rows = if (columns > 2) 3 else 2
            val block = Size((size.width - gap * (columns - 1)) / columns, (size.height - gap * (rows - 1)) / rows)
            repeat(rows) { y ->
                repeat(columns) { x ->
                    drawRoundRect(color, Offset(x * (block.width + gap), y * (block.height + gap)), block, CornerRadius(1.dp.toPx()))
                }
            }
        }
    }
}

/** The tab for the search page: a magnifying glass. */
@Composable
private fun SearchButton(on: Boolean, modifier: Modifier, onPick: () -> Unit) {
    ChoiceButton(modifier.semantics { contentDescription = SEARCH }, 20.sp, onPick) {
        val color = LocalContentColor.current
        Canvas(Modifier.underlined(on).padding(bottom = 1.dp).size(22.dp)) {
            val line = 2.8.dp.toPx()
            val radius = size.width * 0.33f
            val middle = Offset(radius + line / 2, radius + line / 2)
            drawCircle(color, radius, middle, style = Stroke(line))
            val edge = middle + Offset(radius, radius) * 0.72f
            drawLine(color, edge, Offset(size.width - line / 2, size.height - line / 2), line * 1.2f, StrokeCap.Round)
        }
    }
}

@Composable
private fun ChoiceButton(modifier: Modifier, size: TextUnit, onPick: () -> Unit, content: @Composable () -> Unit) {
    Button(
        onPick, modifier.height(if (size > 18.sp) 40.dp else 34.dp),
        scale = ButtonDefaults.scale(focusedScale = 1.04f),
        colors = ButtonDefaults.colors(
            containerColor = Color.Transparent, contentColor = white,
            focusedContainerColor = white, focusedContentColor = page,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) { content() }
}

/** A row where the focus always arrives on [first], wherever it comes from. */
fun Modifier.arriveOn(first: FocusRequester): Modifier = focusProperties { onEnter = { first.requestFocus() } }.focusGroup()

/**
 * A main page under the menu bar, which marks the tab named [current]. When nothing on the page can take
 * the focus, for example while a list loads, the bar takes it, so the remote always does something.
 *
 * Back goes from the page to the bar, then to Home, unless the page itself has a step back first. A page
 * [within] another one of the same tab has its step back in the app.
 *
 * An [update], or what's new in this version, is a button with a blue edge at the right of the bar, so every page shows it.
 */
@Composable
fun BarPage(tabs: List<Tab>, current: String, within: Boolean, update: Pair<String, () -> Unit>?, profile: ProfileButton?, content: @Composable () -> Unit) {
    val bar = remember { Bar() }
    val here = bar.here
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    // The handlers of the page come later, so they go before these.
    BackHandler(bar.inPage && !within) { here.requestFocus() }
    BackHandler(!bar.inPage && current != HOME) { tabs.find { it.name == HOME }?.let { bar.stayFor(it.open) } }
    Column(Modifier.fillMaxSize().onFocusChanged { focused = it.hasFocus }) {
        Row(
            Modifier.fillMaxWidth().padding(start = 32.dp, end = 48.dp, top = 20.dp, bottom = 8.dp).arriveOn(here),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val on = tab.name == current
                val button = if (on) Modifier.focusRequester(here) else Modifier
                val pick = {
                    if (on) focus.moveFocus(FocusDirection.Down)        // the page is already open: go to it
                    tab.open()
                }
                if (tab.name == SEARCH) SearchButton(on, button, pick) else ChoiceButton(tab.name, on, button, 20.sp, pick)
            }
            Box(Modifier.weight(1f))
            update?.let { (label, open) ->
                Button(
                    open, Modifier.padding(end = 6.dp).height(tall(40)), scale = ButtonDefaults.scale(focusedScale = 1.04f),
                    colors = ButtonDefaults.colors(
                        containerColor = Color.Transparent, contentColor = accent,
                        focusedContainerColor = white, focusedContentColor = page,
                    ),
                    border = ButtonDefaults.border(Border(BorderStroke(2.dp, accent), shape = CircleShape)),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) { Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1) }
            }
            if (profile != null) {
                Button(
                    profile.open, Modifier.height(tall(40)), scale = ButtonDefaults.scale(focusedScale = 1.04f),
                    contentPadding = PaddingValues(start = if (profile.picture == null) 16.dp else 6.dp, end = 16.dp),
                ) {
                    Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
                        profile.picture?.let {
                            AsyncImage(rememberPicture(it), null, Modifier.padding(end = 8.dp).size(28.dp).clip(CircleShape).background(chosen), contentScale = ContentScale.Crop)
                        }
                        Text(profile.name, Modifier.widthIn(max = 170.dp), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Box(Modifier.weight(1f).onFocusChanged { bar.inPage = it.hasFocus }) {
            CompositionLocalProvider(LocalBar provides bar, content)
        }
    }
    LaunchedEffect(focused, current) {
        if (!focused) {
            delay(300)
            runCatching { here.requestFocus() }
        }
    }
}
