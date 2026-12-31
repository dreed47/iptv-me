package io.github.dreed47.iptvme

import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Text
import coil3.SingletonImageLoader
import coil3.compose.asPainter
import coil3.request.SuccessResult
import java.time.Instant
import kotlinx.coroutines.delay

/** When the screensaver comes, and what the button that closes it does. Times are in milliseconds since the TV started. */
class Idle(now: Long) {
    var showing by mutableStateOf(false)
        private set

    /** The screensaver was on for so long that the TV may go to sleep. */
    var asleep by mutableStateOf(false)
        private set
    private var last = now
    private var since = 0L
    private var closing = false      // the rest of the button press that closed it

    fun touched(now: Long) {
        last = now
        showing = false
        asleep = false
    }

    /** Each button, going down (again and again while it is held) and coming up. True keeps it from the page underneath. */
    fun key(down: Boolean, repeat: Int, now: Long): Boolean {
        if (showing) closing = true
        else if (down && repeat == 0) closing = false
        touched(now)
        val ours = closing
        if (!down) closing = false
        return ours
    }

    fun check(now: Long) {
        if (!showing && now - last >= START_MILLIS) {
            showing = true
            since = now
        } else if (showing && now - since >= SLEEP_MILLIS) asleep = true
    }

    companion object {
        const val START_MILLIS = 5 * 60_000L
        const val SLEEP_MILLIS = 30 * 60_000L
    }
}

/** Titles that have a wide picture, each one once, in a new order each time. */
fun forScreensaver(titles: List<Title>): List<Title> =
    titles.filter { !it.backdrop.isNullOrEmpty() }.distinctBy { it.backdrop }.shuffled()

/** "Next game: Bengals at Colts, Sunday 1:00 PM", or null when the viewer's teams have none. */
fun gameLine(team: TeamGame?, now: Instant): String? = team?.game?.let {
    if (it.live) "${it.title} is on now" else "Next game: ${it.title}, ${gameTime(it.start, now)}"
}

private const val PICTURE_MILLIS = 30_000L
private const val FADE_MILLIS = 1_000
private const val GAME_MILLIS = 15 * 60_000L
private val spots = listOf(Alignment.Center, Alignment.TopStart, Alignment.BottomEnd, Alignment.TopEnd, Alignment.BottomStart)

/**
 * Covers the page after a while without a button press, as long as it is [allowed]. Without [titles] it shows only the
 * time. [game] looks up the line about the next game.
 */
@Composable
fun Screensaver(idle: Idle, allowed: Boolean, titles: List<Title>, game: suspend () -> String?) {
    LaunchedEffect(idle, allowed) {
        idle.touched(SystemClock.elapsedRealtime())      // count from when the page or the player opened or closed
        while (allowed) {
            delay(1_000)
            idle.check(SystemClock.elapsedRealtime())
        }
    }
    val window = LocalActivity.current?.window
    DisposableEffect(window, idle.asleep) {
        if (idle.asleep) window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    if (allowed && idle.showing) {
        // Its own window, so it also covers the on-screen keyboard and any open menu. Buttons then come here first.
        Dialog(
            { idle.touched(SystemClock.elapsedRealtime()) },
            DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            val focus = remember { FocusRequester() }
            Box(
                Modifier.fillMaxSize().onPreviewKeyEvent {
                    val e = it.nativeKeyEvent
                    idle.key(e.action == KeyEvent.ACTION_DOWN, e.repeatCount, SystemClock.elapsedRealtime())
                }.focusRequester(focus).focusable(),
            ) { Pictures(titles, game) }
            LaunchedEffect(Unit) { focus.requestFocus() }
        }
    }
}

/** For text boxes: the on-screen keyboard keeps its buttons to itself, so typing has to say that somebody is there. */
val LocalIdle = staticCompositionLocalOf<Idle?> { null }

fun Idle?.typed() {
    this?.touched(SystemClock.elapsedRealtime())
}

private class Slide(val title: Title, val picture: Painter)

@Composable
private fun Pictures(titles: List<Title>, game: suspend () -> String?) {
    val context = LocalContext.current
    val latest by rememberUpdatedState(titles)
    var slide by remember { mutableStateOf<Slide?>(null) }
    var line by remember { mutableStateOf<String?>(null) }
    val now = rememberNow()

    LaunchedEffect(Unit) {
        val loader = SingletonImageLoader.get(context)
        while (true) {
            for (title in forScreensaver(latest)) {
                // Loaded before it shows, so a slow or missing picture never leaves a gap.
                val request = pictureRequest(context, title.backdrop.orEmpty()).newBuilder().size(1920, 1080).build()
                val done = loader.execute(request) as? SuccessResult ?: continue
                slide = Slide(title, done.image.asPainter(context))
                delay(PICTURE_MILLIS)
            }
            delay(5_000)                                  // the lists can still be on their way
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            line = game()
            delay(GAME_MILLIS)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Crossfade(slide, animationSpec = tween(FADE_MILLIS), label = "screensaver") { s ->
            if (s != null) {
                val zoom = remember { Animatable(1f) }
                LaunchedEffect(Unit) { zoom.animateTo(1.1f, tween((PICTURE_MILLIS + 5_000).toInt(), easing = LinearEasing)) }
                Box(Modifier.fillMaxSize()) {
                    Image(
                        s.picture, null,
                        Modifier.fillMaxSize().graphicsLayer { scaleX = zoom.value; scaleY = zoom.value },
                        contentScale = ContentScale.Crop,
                    )
                    // Dark at the top and the bottom, so the words are easy to read on any picture.
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                        0f to Color(0xA0000000), 0.25f to Color.Transparent, 0.6f to Color.Transparent, 1f to Color(0xD0000000),
                    )))
                    Text(
                        s.title.title + (s.title.year?.let { " ($it)" } ?: ""),
                        Modifier.align(Alignment.BottomStart).fillMaxWidth(0.55f).padding(start = 48.dp, bottom = 40.dp),
                        white, 32.sp, lineHeight = 38.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // On its own the clock moves every minute, so it doesn't burn into the screen.
        val alone = slide == null
        Column(
            Modifier.align(if (alone) spots[(now / 60 % spots.size).toInt()] else Alignment.TopEnd).padding(horizontal = 48.dp, vertical = 36.dp),
            horizontalAlignment = Alignment.End,
        ) {
            Text(clock(now), color = white, fontSize = if (alone) 64.sp else 36.sp)
            if (alone) line?.let { Text(it, color = quiet, fontSize = 20.sp) }
        }
        if (!alone) line?.let {
            Text(
                it, Modifier.align(Alignment.BottomEnd).fillMaxWidth(0.4f).padding(end = 48.dp, bottom = 44.dp),
                white, 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
            )
        }
    }
}
