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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/**
 * Up and Down change the channel, Left opens the list of channels, and OK opens the menu. The picture keeps playing under
 * both. Live TV can't wait, so the sound goes on while the screen is [covered] by the Cast pages.
 */
@Composable
fun PlayerScreen(
    playing: Playing, channel: Channel, config: Config, preset: Preset, server: Server, shows: List<Show>, guide: Guide,
    onPreset: (Preset?) -> Unit, captions: Boolean, onCaptions: (Boolean) -> Unit, onFavorite: (() -> Unit)?, onOther: () -> Unit, onClose: () -> Unit,
    onStep: (Int) -> Unit, onPick: (Channel) -> Unit, covered: Boolean, onCast: ((Show) -> Unit)?,
) {
    val context = LocalContext.current
    val opened = playing.option            // stays the same when only the picture mode of the channel changes
    var restarts by remember(opened) { mutableIntStateOf(0) }
    var menu by remember(opened) { mutableStateOf(false) }
    var more by remember(opened, menu) { mutableStateOf(false) }          // the second part of the menu
    var wasMore by remember(opened, menu) { mutableStateOf(false) }       // Back from there goes to its button
    var list by remember(opened) { mutableStateOf(false) }
    val channels = config.beside(channel)
    val now = rememberNow()
    val url = channel.url(config.managerUrl, config.settings.seconds.getValue(preset))
    val live = remember(opened, url, preset, restarts) {
        LivePlayer(context, url, channel, preset, config.settings, captions) { id, s -> server.saveSession(id, channel, preset, s) }
    }
    DisposableEffect(live) { onDispose { live.release() } }

    val screen = remember { FocusRequester() }
    BackHandler {
        when {
            list -> list = false
            more -> more = false
            menu -> menu = false
            else -> onClose()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
            update = { it.player = live.player },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().focusRequester(screen).onKeyEvent { e ->
                if (menu || list || covered || e.type != KeyEventType.KeyUp) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.Menu -> { menu = true; true }
                    Key.DirectionUp, Key.ChannelUp -> { onStep(1); true }
                    Key.DirectionDown, Key.ChannelDown -> { onStep(-1); true }
                    Key.DirectionLeft -> { list = channels.isNotEmpty(); true }
                    else -> false
                }
            }.focusable(!menu && !list && !covered)
        )
        LaunchedEffect(menu, list, channel, covered) { if (!menu && !list && !covered) runCatching { screen.requestFocus() } }

        val s = live.status
        if (s.message.isNotEmpty()) {
            Text(
                s.message, Modifier.align(Alignment.TopCenter).padding(top = 40.dp)
                    .background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(horizontal = 24.dp, vertical = 12.dp),
                white, 24.sp,
            )
        }
        if (list) ChannelList(channels, channel.key, guide) { c ->
            list = false
            if (c.key != channel.key) onPick(c)
        }
        if (menu) PlayerPanel(Modifier.align(Alignment.BottomCenter)) {
            val (show, next) = shows.nowAndNext(now)
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!playing.isGame) ChannelPicture(channel, 108.dp, 72.dp)
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    if (show != null) Text(playing.heading, color = quiet, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(show?.title ?: playing.heading, color = white, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (playing.option.note.isNotEmpty()) Text(playing.option.note, color = quiet, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (next != null) Text("Next at ${clock(next.start)}: ${next.title}", color = quiet, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (show != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(clock(show.start), color = white, fontSize = 18.sp)
                TimeBar((now - show.start) / (show.end - show.start).coerceAtLeast(1).toFloat(), Modifier.weight(1f).clip(RoundedCornerShape(4.dp)), 8)
                Text(clock(show.end), color = white, fontSize = 18.sp)
            }
            if (more) MoreButtons(channel, preset, s, onPreset = { onPreset(it); menu = false }) { restarts++; menu = false }
            else {
                val first = remember { FocusRequester() }
                val last = remember { FocusRequester() }
                // The words on this button change when it is pressed, and it stays open to show that.
                val favorite = config.all.any { it.key == channel.key && it.favorite }
                val canFavorite = !playing.isGame && onFavorite != null
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (canFavorite) PlayerButton(if (favorite) "★ Remove favorite" else "☆ Add favorite", Modifier.focusRequester(first)) { onFavorite?.invoke() }
                    PlayerButton(if (captions) "Turn captions off" else "Turn captions on", if (canFavorite) Modifier else Modifier.focusRequester(first)) {
                        live.showCaptions(!captions)
                        onCaptions(!captions)
                        menu = false
                    }
                    if (show != null && onCast != null) PlayerButton("Cast") { menu = false; onCast(show) }
                    if (playing.options.size > 1) PlayerButton("Try another channel") { menu = false; onOther() }
                    PlayerButton("More", Modifier.focusRequester(last)) { more = true; wasMore = true }
                }
                Text(
                    if (playing.options.size > 1) "Other channel: ${playing.next.note}"
                    else "While you watch: Left opens the channel list. Up and Down change the channel.",
                    color = quiet, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                LaunchedEffect(Unit) { (if (wasMore) last else first).requestSoon() }
            }
        }
    }
}

/** What Auto does on this channel, or nothing when somebody chose a picture mode. */
fun Channel.autoHint(preset: Preset): String? = when {
    this.preset != null || antenna || number == Playing.GAME -> null
    feed > 0 -> "Auto: this channel kept stopping, so it uses ${preset.label} and tries another feed first."
    auto != null -> "Auto: this channel kept stopping, so it uses ${preset.label}."
    else -> "Auto: uses ${preset.label}, and changes by itself if this channel keeps stopping."
}

/** What viewers seldom need: how smoothly the channel plays, and a fresh start for it. */
@Composable
private fun MoreButtons(channel: Channel, preset: Preset, s: Status, onPreset: (Preset?) -> Unit, onRestart: () -> Unit) {
    val focus = remember { FocusRequester() }
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        // A game has one picture mode for all games, and the antenna needs no help.
        val canAuto = channel.number != Playing.GAME && !channel.antenna
        val auto = canAuto && channel.preset == null
        if (canAuto) PlayerButton("Auto", if (auto) Modifier.focusRequester(focus) else Modifier, auto) { onPreset(null) }
        Preset.entries.forEach { p ->
            val on = !auto && p == preset
            PlayerButton(p.label, if (on) Modifier.focusRequester(focus) else Modifier, on) { onPreset(p) }
        }
        PlayerButton("Restart stream", onPick = onRestart)
    }
    Text(channel.autoHint(preset) ?: "${preset.label}: ${preset.hint}", color = quiet, fontSize = 16.sp)
    Text(
        "Held ready: %.0f seconds.  Stops: %d in %.0f min (%.0f seconds in all)."
            .format(s.aheadSeconds, s.stops, s.watchedSeconds / 60, s.stoppedSeconds),
        color = quiet, fontSize = 16.sp,
    )
    LaunchedEffect(Unit) { focus.requestSoon() }
}
