package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.tv.material3.Text
import kotlinx.coroutines.delay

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
 * both, also while the screen is [covered] by the Cast pages. Play/Pause pauses. After a pause the picture is behind live:
 * then Left goes back and Right goes ahead, until the viewer goes to live.
 */
@OptIn(ExperimentalLayoutApi::class)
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
    val url = channel.url(config.managerUrl, config.settings.seconds.getValue(preset))
    val live = remember(opened, url, preset, restarts) {
        LivePlayer(context, url, channel, preset, config.settings, captions) { id, s -> server.saveSession(id, channel, preset, s) }
    }
    DisposableEffect(live) { onDispose { live.release() } }
    val s = live.status
    val now = rememberNow() - s.behindSeconds            // behind live, an earlier show may still be on
    var presses by remember(live) { mutableIntStateOf(0) }
    var bar by remember(live) { mutableStateOf(false) }   // how far behind live, for a moment
    LaunchedEffect(live, presses) { if (presses > 0) { bar = true; delay(4_000); bar = false } }
    fun play() { live.play(); presses++ }
    fun skip(seconds: Int) { live.skip(seconds); presses++ }

    val screen = remember { FocusRequester() }
    BackHandler {
        when {
            s.paused -> play()
            list -> list = false
            more -> more = false
            menu -> menu = false
            else -> onClose()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
        val up = e.type == KeyEventType.KeyUp
        when {
            covered -> false
            e.key == Key.MediaPlayPause || e.key == (if (s.paused) Key.MediaPlay else Key.MediaPause) -> {
                if (up && s.paused) play() else if (up) { menu = false; list = false; live.pause() }
                true
            }
            s.paused && e.key == Key.ChannelUp -> { if (up) onStep(1); true }
            s.paused && e.key == Key.ChannelDown -> { if (up) onStep(-1); true }
            else -> false
        }
    }) {
        AndroidView(
            factory = { PlayerView(it).apply { useController = false; isFocusable = false; setKeepContentOnPlayerReset(true) } },
            update = { it.player = live.player },
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.fillMaxSize().focusRequester(screen).onKeyEvent { e ->
                if (menu || list || covered || s.paused) return@onKeyEvent false
                if (s.canGoBack) {                       // holding the button keeps skipping
                    val seconds = when (e.key) {
                        Key.DirectionLeft, Key.MediaRewind -> -10
                        Key.DirectionRight, Key.MediaFastForward -> 30
                        else -> 0
                    }
                    if (seconds != 0) { if (e.type == KeyEventType.KeyDown) skip(seconds); return@onKeyEvent true }
                }
                if (e.type != KeyEventType.KeyUp) return@onKeyEvent false
                when (e.key) {
                    Key.DirectionCenter, Key.Enter, Key.Menu -> { menu = true; true }
                    Key.DirectionUp, Key.ChannelUp -> { onStep(1); true }
                    Key.DirectionDown, Key.ChannelDown -> { onStep(-1); true }
                    Key.DirectionLeft -> { list = channels.isNotEmpty(); true }
                    else -> false
                }
            }.focusable(!menu && !list && !covered && !s.paused)
        )
        LaunchedEffect(menu, list, channel, covered, s.paused) { if (!menu && !list && !covered && !s.paused) runCatching { screen.requestFocus() } }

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
        if (s.paused && !covered) PlayerPanel(Modifier.align(Alignment.BottomCenter)) {
            val first = remember { FocusRequester() }
            val show = shows.nowAndNext(now).first
            Text(show?.title ?: playing.heading, color = white, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (s.behindSeconds < 1) "Paused" else "Paused, ${behindLive(s.behindSeconds)}", color = white, fontSize = 20.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                PlayerButton("Play", Modifier.focusRequester(first)) { play() }
                PlayerButton("Go to live") { live.goLive() }
            }
            Text(pausedText(s), color = quiet, fontSize = 16.sp)
            LaunchedEffect(Unit) { first.requestSoon() }
        } else if (!menu && !list && !covered && s.canGoBack && (bar || s.skipping)) PlayerPanel(Modifier.align(Alignment.BottomCenter)) {
            Text(behindLive(s.behindSeconds), color = white, fontSize = 26.sp)
            Text("$BEHIND_HINT To go to live, press OK.", color = quiet, fontSize = 16.sp)
        }
        if (menu && !s.paused) PlayerPanel(Modifier.align(Alignment.BottomCenter)) {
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
            if (more) MoreButtons(channel, preset, s, onPreset = { onPreset(it); menu = false }, onPause = { menu = false; live.pause() }) { restarts++; menu = false }
            else {
                val first = remember { FocusRequester() }
                val last = remember { FocusRequester() }
                // The words on this button change when it is pressed, and it stays open to show that.
                val favorite = config.all.any { it.key == channel.key && it.favorite }
                val canFavorite = !playing.isGame && onFavorite != null
                // Behind live, OK twice goes to live. Otherwise the menu starts on the favorite, or the captions.
                val behind = remember { s.canGoBack }
                val favoriteFirst = canFavorite && !behind
                FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (behind) PlayerButton("Go to live", Modifier.focusRequester(first)) { menu = false; live.goLive() }
                    if (canFavorite) PlayerButton(if (favorite) "★ Remove favorite" else "☆ Add favorite", if (favoriteFirst) Modifier.focusRequester(first) else Modifier) { onFavorite?.invoke() }
                    PlayerButton(if (captions) "Turn captions off" else "Turn captions on", if (canFavorite || behind) Modifier else Modifier.focusRequester(first)) {
                        live.showCaptions(!captions)
                        onCaptions(!captions)
                        menu = false
                    }
                    if (show != null && onCast != null) PlayerButton("Cast") { menu = false; onCast(show) }
                    if (playing.options.size > 1) PlayerButton("Try another channel") { menu = false; onOther() }
                    PlayerButton("More", Modifier.focusRequester(last)) { more = true; wasMore = true }
                }
                Text(
                    if (s.canGoBack) "${behindLive(s.behindSeconds)}. While you watch: Left goes back 10 seconds. Right goes ahead 30 seconds."
                    else if (playing.options.size > 1) "Other channel: ${playing.next.note}"
                    else "While you watch: Left opens the channel list. Up and Down change the channel.",
                    color = quiet, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                LaunchedEffect(Unit) { (if (wasMore) last else first).requestSoon() }
            }
        }
    }
}

private const val BEHIND_HINT = "Left: back 10 seconds. Right: ahead 30 seconds."

/** What Auto does on this channel, or nothing when somebody chose a picture mode. */
fun Channel.autoHint(preset: Preset): String? = when {
    this.preset != null || antenna || number == Playing.GAME -> null
    feed > 0 -> "Auto: this channel kept stopping, so it uses ${preset.label} and tries another feed first."
    auto != null -> "Auto: this channel kept stopping, so it uses ${preset.label}."
    else -> "Auto: uses ${preset.label}, and changes by itself if this channel keeps stopping."
}

/** A colored dot, and the same in words, because a color alone doesn't tell everybody. */
@Composable
private fun GradeLine(grade: Grade) = Row(verticalAlignment = Alignment.CenterVertically) {
    if (grade.level != Grade.Level.NONE) Box(Modifier.padding(end = 10.dp).size(14.dp).clip(CircleShape).background(grade.level.color))
    Text(grade.line, color = white, fontSize = 18.sp)
}

/** What viewers seldom need: how smoothly the channel plays, and a fresh start for it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MoreButtons(channel: Channel, preset: Preset, s: Status, onPreset: (Preset?) -> Unit, onPause: () -> Unit, onRestart: () -> Unit) {
    val focus = remember { FocusRequester() }
    channel.grade?.takeIf { channel.number != Playing.GAME }?.let { GradeLine(it) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // A game has one picture mode for all games, and the antenna needs no help.
        val canAuto = channel.number != Playing.GAME && !channel.antenna
        val auto = canAuto && channel.preset == null
        if (canAuto) PlayerButton("Auto", if (auto) Modifier.focusRequester(focus) else Modifier, auto) { onPreset(null) }
        Preset.entries.forEach { p ->
            val on = !auto && p == preset
            PlayerButton(p.label, if (on) Modifier.focusRequester(focus) else Modifier, on) { onPreset(p) }
        }
        PlayerButton("Pause", onPick = onPause)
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
