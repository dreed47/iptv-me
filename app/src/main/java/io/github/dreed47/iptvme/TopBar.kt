package io.github.dreed47.iptvme

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

private val chosen = Color(0xFF2F6FB0)

/** One entry of the menu bar. */
data class Tab(val name: String, val open: () -> Unit)

/** The viewer's name in the menu bar. Choosing it runs [open]. */
class ProfileButton(val name: String, val picture: String?, val open: () -> Unit)

/** A button that is one of several choices. The one that is [on] stays blue. The one with the focus is white. */
@Composable
fun ChoiceButton(label: String, on: Boolean, modifier: Modifier = Modifier, size: TextUnit = 18.sp, onPick: () -> Unit) {
    Button(
        onPick, modifier.height(if (size > 18.sp) 40.dp else 34.dp),
        scale = ButtonDefaults.scale(focusedScale = 1.04f),
        colors = ButtonDefaults.colors(
            containerColor = if (on) chosen else Color.Transparent, contentColor = white,
            focusedContainerColor = white, focusedContentColor = page,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
    ) { Text(label, fontSize = size, maxLines = 1) }
}

/** A row where the focus always arrives on [first], wherever it comes from. */
fun Modifier.arriveOn(first: FocusRequester): Modifier = focusProperties { onEnter = { first.requestFocus() } }.focusGroup()

/**
 * A main page under the menu bar, which marks the tab named [current]. When nothing on the page can take
 * the focus, for example while a list loads, the bar takes it, so the remote always does something.
 */
@Composable
fun BarPage(tabs: List<Tab>, current: String, profile: ProfileButton?, content: @Composable () -> Unit) {
    val here = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().onFocusChanged { focused = it.hasFocus }) {
        Row(
            Modifier.fillMaxWidth().padding(start = 32.dp, end = 48.dp, top = 20.dp, bottom = 8.dp).arriveOn(here),
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            tabs.forEach { tab ->
                val on = tab.name == current
                ChoiceButton(tab.name, on, if (on) Modifier.focusRequester(here) else Modifier, 20.sp) {
                    if (on) focus.moveFocus(FocusDirection.Down)        // the page is already open: go to it
                    tab.open()
                }
            }
            if (profile != null) {
                Box(Modifier.weight(1f))
                Button(
                    profile.open, Modifier.height(40.dp), scale = ButtonDefaults.scale(focusedScale = 1.04f),
                    contentPadding = PaddingValues(start = if (profile.picture == null) 16.dp else 6.dp, end = 16.dp),
                ) {
                    profile.picture?.let {
                        AsyncImage(rememberPicture(it), null, Modifier.padding(end = 8.dp).size(28.dp).clip(CircleShape).background(chosen), contentScale = ContentScale.Crop)
                    }
                    Text(profile.name, Modifier.widthIn(max = 170.dp), fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Box(Modifier.weight(1f)) { content() }
    }
    LaunchedEffect(focused, current) {
        if (!focused) {
            delay(300)
            runCatching { here.requestFocus() }
        }
    }
}
