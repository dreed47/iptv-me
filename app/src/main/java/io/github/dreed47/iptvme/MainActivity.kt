package io.github.dreed47.iptvme

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.darkColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException

class MainActivity : ComponentActivity() {
    /** Lets a test start a channel directly: am start ... --es channel 72 --es preset SMOOTH */
    private var request by mutableStateOf<Pair<String, String?>?>(null)
    private var onScreen by mutableStateOf(true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        readRequest(intent)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { App(request, onScreen) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        readRequest(intent)
    }

    override fun onStart() { super.onStart(); onScreen = true }

    /** Leaving the app closes the stream, which frees the provider connection for Plex and Jellyfin. */
    override fun onStop() { onScreen = false; super.onStop() }

    private fun readRequest(intent: Intent) {
        intent.getStringExtra("channel")?.let { request = it to intent.getStringExtra("preset") }
    }
}

private val white = Color(0xFFF2F2F2)

@Composable
private fun App(request: Pair<String, String?>?, visible: Boolean) {
    val prefs = LocalContext.current.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var channels by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var problem by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var playing by remember { mutableStateOf<Channel?>(null) }
    var last by remember { mutableStateOf(prefs.getString("last", null)) }

    LaunchedEffect(attempt) {
        problem = ""
        while (channels.isEmpty()) {                 // the TV's network can take a while after it wakes
            try {
                channels = withContext(Dispatchers.IO) { Server.channels() }
            } catch (e: IOException) {
                problem = "Can't reach IPTV Manager. Still trying."
            } catch (e: JSONException) {
                problem = "IPTV Manager sent a channel list this app can't read. Still trying."
            } catch (e: IllegalStateException) {
                problem = "${e.message}. Still trying."
            }
            if (channels.isEmpty()) delay(4_000)
        }
    }
    LaunchedEffect(request, channels) {
        request?.let { (number, preset) ->
            channels.find { it.number == number }?.let { ch ->
                preset?.let { prefs.edit().putString("preset.${ch.number}", it).apply() }
                playing = ch
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B1620))) {
        val now = playing
        when {
            now != null -> if (visible) {
                PlayerScreen(now, onClose = { playing = null }) { step ->
                    val i = channels.indexOfFirst { it.number == now.number }
                    playing = channels[(i + step).mod(channels.size)]
                    last = playing!!.number
                    prefs.edit().putString("last", last).apply()
                }
            }
            channels.isEmpty() && problem.isNotEmpty() -> Column(
                Modifier.align(Alignment.Center), Arrangement.spacedBy(24.dp), Alignment.CenterHorizontally,
            ) {
                val focus = remember { FocusRequester() }
                Text(problem, color = white, fontSize = 28.sp)
                Button(onClick = { attempt++ }, Modifier.focusRequester(focus)) { Text("Try now", fontSize = 22.sp) }
                LaunchedEffect(Unit) { focus.requestFocus() }
            }
            channels.isEmpty() -> Text("Loading channels", Modifier.align(Alignment.Center), white, 28.sp)
            else -> ChannelGrid(channels, last) {
                last = it.number
                prefs.edit().putString("last", it.number).apply()
                playing = it
            }
        }
    }
}

@Composable
private fun ChannelGrid(channels: List<Channel>, last: String?, onPick: (Channel) -> Unit) {
    val start = channels.indexOfFirst { it.number == last }.coerceAtLeast(0)
    val state = rememberLazyGridState(initialFirstVisibleItemIndex = (start / 3 - 1).coerceAtLeast(0) * 3)
    val focus = remember { FocusRequester() }
    Column(Modifier.padding(start = 48.dp, end = 48.dp, top = 28.dp)) {
        Text("Live TV", color = white, fontSize = 32.sp)
        LazyVerticalGrid(
            GridCells.Fixed(3), Modifier.fillMaxSize(), state,
            PaddingValues(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            itemsIndexed(channels, key = { _, c -> c.number }) { i, c ->
                Button(
                    onClick = { onPick(c) },
                    if (i == start) Modifier.focusRequester(focus) else Modifier,
                ) {
                    Text(c.number, Modifier.width(56.dp), fontSize = 20.sp)
                    Text(c.name, Modifier.weight(1f), fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}

@Composable
private fun PlayerScreen(channel: Channel, onClose: () -> Unit, onStep: (Int) -> Unit) {
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var preset by remember(channel) {
        val saved = prefs.getString("preset.${channel.number}", null)
        mutableStateOf(Preset.entries.find { it.name == saved } ?: Preset.SMOOTH)
    }
    var restarts by remember(channel) { mutableIntStateOf(0) }
    var menu by remember(channel) { mutableStateOf(false) }
    val live = remember(channel, preset, restarts) { LivePlayer(context, channel, preset) }
    DisposableEffect(live) { onDispose { live.release() } }

    val screen = remember { FocusRequester() }
    BackHandler { if (menu) menu = false else onClose() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
            update = { it.player = live.player },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().focusRequester(screen).onKeyEvent { e ->
                if (menu || e.type != KeyEventType.KeyUp) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.Menu -> { menu = true; true }
                    Key.DirectionUp, Key.ChannelUp -> { onStep(1); true }
                    Key.DirectionDown, Key.ChannelDown -> { onStep(-1); true }
                    else -> false
                }
            }.focusable(!menu)
        )
        LaunchedEffect(menu, channel) { if (!menu) runCatching { screen.requestFocus() } }

        val s = live.status
        if (s.message.isNotEmpty()) {
            Text(
                s.message, Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp),
                white, 24.sp,
            )
        }
        if (menu) {
            val focus = remember { FocusRequester() }
            Column(
                Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp)
                    .background(Color(0xE60B1620), RoundedCornerShape(16.dp)).padding(24.dp),
                Arrangement.spacedBy(14.dp),
            ) {
                Text("${channel.number}  ${channel.name}", color = white, fontSize = 26.sp)
                Text(
                    "Saved up: %.0f seconds.  Stops: %d in %.0f minutes (%.0f seconds in all)."
                        .format(s.aheadSeconds, s.stops, s.watchedSeconds / 60, s.stoppedSeconds),
                    color = white, fontSize = 20.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Preset.entries.forEach { p ->
                        Button(
                            onClick = {
                                prefs.edit().putString("preset.${channel.number}", p.name).apply()
                                preset = p
                                menu = false
                            },
                            if (p == preset) Modifier.focusRequester(focus) else Modifier,
                        ) { Text(if (p == preset) "✓ ${p.label}" else p.label, fontSize = 20.sp) }
                    }
                    Button(onClick = { restarts++; menu = false }) { Text("Restart stream", fontSize = 20.sp) }
                }
                Text(preset.hint, color = white, fontSize = 18.sp)
            }
            LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        }
    }
}
