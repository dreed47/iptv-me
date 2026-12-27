package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Button
import androidx.tv.material3.Text

/** What is on: one channel, or a game (which has a [title]) with several places to find it. */
data class Playing(val options: List<Option>, val index: Int = 0, val title: String? = null) {
    data class Option(val channel: Channel, val note: String = "")

    val option get() = options[index]
    val next get() = options[(index + 1) % options.size]
    val isGame get() = title != null
    val heading get() = title ?: option.channel.label

    companion object {
        /** Games on IPTV share one number, so they share one Fast/Balanced/Smooth choice and one history name. */
        const val GAME = "Game"

        fun channel(c: Channel) = Playing(listOf(Option(c)))

        /** The antenna comes first: it leaves the one IPTV stream free. */
        fun game(g: Game) = Playing(
            g.antenna.map { Option(it, "Antenna ${it.number} ${it.name}" + if (g.antennaOther) OTHER_GAME else "") } +
                g.options.map { Option(Channel(GAME, g.title, it.path), "IPTV: ${it.label}" + if (it.otherGame) OTHER_GAME else "") },
            title = g.title,
        )

        private const val OTHER_GAME = " (may show a different game)"
    }
}

@Composable
fun PlayerScreen(
    playing: Playing, config: Config, preset: Preset, server: Server, shows: List<Show>,
    onPreset: (Preset) -> Unit, captions: Boolean, onCaptions: (Boolean) -> Unit, onFavorite: (() -> Unit)?, onOther: () -> Unit, onClose: () -> Unit, onStep: (Int) -> Unit,
) {
    val context = LocalContext.current
    val channel = playing.option.channel
    var restarts by remember(channel) { mutableIntStateOf(0) }
    var menu by remember(channel) { mutableStateOf(false) }
    val live = remember(channel, preset, restarts) {
        val url = channel.url(config.managerUrl, config.settings.seconds.getValue(preset))
        LivePlayer(context, url, channel, preset, config.settings, captions) { id, s -> server.saveSession(id, channel, preset, s) }
    }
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
                Text(playing.heading, color = white, fontSize = 26.sp)
                val (show, next) = shows.nowAndNext(rememberNow())
                if (show != null) Text("Now: ${show.title}, until ${clock(show.end)}", color = white, fontSize = 20.sp)
                if (next != null) Text("Next: ${next.title}, at ${clock(next.start)}", color = white, fontSize = 20.sp)
                if (playing.option.note.isNotEmpty()) Text(playing.option.note, color = white, fontSize = 20.sp)
                Text(
                    "Held ready: %.0f seconds.  Stops: %d in %.0f minutes (%.0f seconds in all)."
                        .format(s.aheadSeconds, s.stops, s.watchedSeconds / 60, s.stoppedSeconds),
                    color = white, fontSize = 20.sp,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Preset.entries.forEach { p ->
                        Button(
                            onClick = {
                                onPreset(p)
                                menu = false
                            },
                            if (p == preset) Modifier.focusRequester(focus) else Modifier,
                        ) { Text(if (p == preset) "✓ ${p.label}" else p.label, fontSize = 20.sp) }
                    }
                    Button(onClick = { restarts++; menu = false }) { Text("Restart stream", fontSize = 20.sp) }
                    Button({
                        live.showCaptions(!captions)
                        onCaptions(!captions)
                        menu = false
                    }) { Text(if (captions) "Captions off" else "Captions on", fontSize = 20.sp) }
                    if (!playing.isGame && onFavorite != null) {
                        // The menu stays open, so the new words on the button show that it worked.
                        val on = config.all.any { it.key == channel.key && it.favorite }
                        Button(onClick = onFavorite) { Text(if (on) "\u2605 Remove favorite" else "\u2606 Add favorite", fontSize = 20.sp) }
                    }
                    if (playing.options.size > 1) {
                        Button(onClick = { menu = false; onOther() }) { Text("Try another channel", fontSize = 20.sp) }
                    }
                }
                Text(preset.hint, color = white, fontSize = 18.sp)
                if (playing.options.size > 1) Text("Other channel: ${playing.next.note}", color = white, fontSize = 18.sp)
            }
            LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        }
    }
}
