package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.Text

/** Where live channels come from. */
enum class Source(val label: String) { ANTENNA("Antenna"), IPTV("IPTV") }

/** The two ways to look at the channels of a source. */
enum class View(val label: String) { CHANNELS("Channels"), GUIDE("Guide") }

fun Config.channelsOf(source: Source) = if (source == Source.ANTENNA) antenna else channels

/** Only the sources that have channels. A home without an antenna has just IPTV, and the other way around. */
val Config.sources get() = Source.entries.filter { channelsOf(it).isNotEmpty() }

/** The source to show: the one the viewer chose last, or another one when that has no channels. Null when none has any. */
fun Config.source(saved: Source?) = saved.takeIf { it in sources } ?: sources.firstOrNull()

/**
 * All live channels. Each source has a button that opens a small menu with its channels and its guide. The
 * focus stays on the buttons until the viewer presses Down. Only coming back from the player, with the
 * channel that was playing in [back], puts it in the list. Back in the list returns to the buttons.
 */
@Composable
fun LiveTvScreen(
    config: Config, guide: Guide?, saved: Source?, view: View, back: String?, small: Boolean, empty: String, onSearch: (() -> Unit)?,
    onShow: (Source, View) -> Unit, onSmall: (Boolean) -> Unit,
    onFavorite: ((Channel) -> Unit)?, onOrder: (List<String>) -> Unit, onPick: (Channel) -> Unit,
) {
    val source = config.source(saved)
    if (source == null) {
        val focus = remember { FocusRequester() }
        val bar = LocalBar.current
        NoChannels(empty, onSearch, Modifier.focusRequester(focus))
        LaunchedEffect(Unit) { bar?.arrive(focus) ?: focus.requestSoon() }
        return
    }
    val list = config.channelsOf(source)
    val here = remember { FocusRequester() }
    var last by remember { mutableStateOf(back) }
    var asked by remember { mutableStateOf<Source?>(null) }         // the source whose menu is open
    var inside by remember { mutableStateOf(false) }                // the focus is in the list
    val leave = { here.requestFocus(); Unit }
    fun show(from: Source, how: View) {
        last = null
        onShow(from, how)
    }
    Column {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 48.dp, vertical = 4.dp).arriveOn(here),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            // With one source there is nothing to choose first, so its two views are the buttons.
            if (config.sources.size == 1) View.entries.forEach {
                ChoiceButton(it.label, it == view, if (it == view) Modifier.focusRequester(here) else Modifier) { show(source, it) }
            } else config.sources.forEach { from ->
                val on = from == source
                Box {
                    ChoiceButton(if (on) "${from.label}: ${view.label}  ▾" else "${from.label}  ▾", on, if (on) Modifier.focusRequester(here) else Modifier) { asked = from }
                    if (asked == from) ViewMenu(view, onClose = { asked = null }) { show(from, it) }
                }
            }
            if (view == View.CHANNELS) {
                Box(Modifier.weight(1f))
                BlocksButton("Large blocks", 2, !small) { onSmall(false) }
                BlocksButton("Small blocks", 4, small) { onSmall(true) }
            }
        }
        // A new key opens the list again, at the top.
        Box(Modifier.onFocusChanged { inside = it.hasFocus }) { key(source, view) {
            when {
                view == View.CHANNELS -> ChannelGrid(list, guide ?: emptyMap(), last, small, inside, leave, onFavorite, onOrder, onPick)
                guide == null -> Text("Getting the listings", Modifier.padding(horizontal = 48.dp, vertical = 12.dp), quiet, 22.sp)
                else -> GuideScreen(list, guide, last, inside, leave, onFavorite, onPick)
            }
        } }
    }
    val bar = LocalBar.current
    LaunchedEffect(Unit) { if (back == null) bar?.arrive(here) ?: here.requestSoon() }
}

/** Channels or guide, in a small menu right below the button of a source. Back closes it. */
@Composable
private fun ViewMenu(view: View, onClose: () -> Unit, onPick: (View) -> Unit) {
    val focus = remember { FocusRequester() }
    val below = with(LocalDensity.current) { 40.dp.roundToPx() }
    Popup(Alignment.TopStart, IntOffset(0, below), onClose, PopupProperties(focusable = true)) {
        TapsComeHere(onClose)
        Column(
            Modifier.background(Color(0xFF1C2C3A), RoundedCornerShape(16.dp)).border(1.dp, quiet, RoundedCornerShape(16.dp)).padding(10.dp),
            Arrangement.spacedBy(6.dp),
        ) {
            View.entries.forEach {
                ChoiceButton(if (it == view) "✓ ${it.label}" else it.label, false, Modifier.width(170.dp).then(if (it == view) Modifier.focusRequester(focus) else Modifier), 20.sp) {
                    onClose()
                    onPick(it)
                }
            }
        }
        LaunchedEffect(Unit) { focus.requestSoon() }
    }
}
