package io.github.dreed47.iptvme

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.SystemClock
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.IOException
import kotlinx.coroutines.delay
import org.json.JSONException
import org.json.JSONObject

/** One tap on the remote of the phone page: a button, or words to search for. */
sealed interface Tap {
    data class Press(val button: TapButton) : Tap
    data class Find(val words: String) : Tap
}

/** The buttons, under the names that the settings server uses in lower case. Back and the volume have no [key]. */
enum class TapButton(val key: Int? = null) {
    UP(KeyEvent.KEYCODE_DPAD_UP), DOWN(KeyEvent.KEYCODE_DPAD_DOWN), LEFT(KeyEvent.KEYCODE_DPAD_LEFT), RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT),
    OK(KeyEvent.KEYCODE_DPAD_CENTER), PLAY(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), BACK, LOUDER, QUIETER,
}

/** A newer server may know buttons that this app doesn't. Those are left out. */
fun parseTaps(text: String): List<Tap> {
    val taps = JSONObject(text).getJSONArray("taps")
    return (0 until taps.length()).mapNotNull { i ->
        val t = taps.getJSONObject(i)
        val words = t.optString("search")
        if (words.isNotEmpty()) Tap.Find(words)
        else TapButton.entries.find { it.name.lowercase() == t.optString("key") }?.let { Tap.Press(it) }
    }
}

/**
 * The menus that open in a window of their own, the newest last, each with what closes it. Android gives a real remote's
 * buttons to the window on top, so taps have to go there too.
 */
class TopWindows {
    private val open = mutableListOf<Pair<View, () -> Unit>>()
    val top get() = open.lastOrNull()

    fun add(view: View, close: () -> Unit): () -> Unit {
        val entry = view to close
        open += entry
        return { open.removeAll { it === entry } }
    }
}

private val windows = TopWindows()

/** Goes inside a menu that has its own window. */
@Composable
fun TapsComeHere(onClose: () -> Unit) {
    val view = LocalView.current
    val close by rememberUpdatedState(onClose)
    DisposableEffect(view) {
        val gone = windows.add(view) { close() }
        onDispose { gone() }
    }
}

/** Waits for taps as long as the app is [visible], and does them. [page] is the view under any menu. */
@Composable
fun RemoteControl(server: Server, visible: Boolean, idle: Idle, page: View, onBack: () -> Unit, onFind: (String) -> Unit) {
    val context = LocalContext.current
    val back by rememberUpdatedState(onBack)
    val find by rememberUpdatedState(onFind)
    LaunchedEffect(server, visible) {
        if (!visible || server.address.isEmpty()) return@LaunchedEffect
        while (true) {
            val taps = try {
                server.taps(OnTv.run, tvName(context).take(60))
            } catch (e: ServerSaid) {
                delay(SWITCHED_OFF_MILLIS)            // turned off in the settings, or a server without the remote
                continue
            } catch (e: IOException) {
                delay(NO_ANSWER_MILLIS)
                continue
            } catch (e: JSONException) {
                delay(SWITCHED_OFF_MILLIS)
                continue
            }
            for (tap in taps) {
                when (tap) {
                    is Tap.Find -> {
                        idle.touched(SystemClock.elapsedRealtime())
                        hideKeyboard(page)
                        windows.top?.second?.invoke()
                        find(tap.words)
                    }
                    is Tap.Press -> press(tap.button, context, idle, page) { back() }
                }
                delay(BETWEEN_TAPS_MILLIS)            // the page has to draw before the next tap can land on it
            }
        }
    }
}

private fun press(button: TapButton, context: Context, idle: Idle, page: View, onBack: () -> Unit) {
    if (button == TapButton.LOUDER || button == TapButton.QUIETER) {
        turnVolume(context, if (button == TapButton.LOUDER) 1 else -1)
        return
    }
    val asleep = idle.showing
    idle.touched(SystemClock.elapsedRealtime())
    if (asleep) return                                // the first tap only closes the screensaver
    val (view, close) = windows.top ?: (page to onBack)
    if (!view.hasWindowFocus()) return                // something of the TV itself is in front
    if (hideKeyboard(view) && (button == TapButton.BACK || button == TapButton.OK)) return
    val key = button.key ?: return close()
    val now = SystemClock.uptimeMillis()
    val keys = context.getSystemService(InputMethodManager::class.java)
    for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
        keys.dispatchKeyEventFromInputMethod(view, KeyEvent(now, now, action, key, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
    }
}

/**
 * One step louder (1) or quieter (-1). Button Guard gets it first, because the sound may come from a speaker that it
 * controls. Without an answer, it's the TV's own volume.
 */
private fun turnVolume(context: Context, direction: Int) {
    val ask = Intent("$BUTTON_GUARD.VOLUME").setPackage(BUTTON_GUARD).putExtra("direction", direction).addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
    val answer = object : BroadcastReceiver() {
        override fun onReceive(from: Context, intent: Intent) {
            if (resultCode == Activity.RESULT_OK) return
            context.getSystemService(AudioManager::class.java).adjustStreamVolume(
                AudioManager.STREAM_MUSIC, if (direction > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI,
            )
        }
    }
    context.sendOrderedBroadcast(ask, null, answer, null, Activity.RESULT_CANCELED, null, null)
}

/** True if the on-screen keyboard was open. The remote can't reach its keys. */
private fun hideKeyboard(view: View): Boolean {
    if (ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) != true) return false
    view.context.getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(view.windowToken, 0)
    return true
}

private const val BUTTON_GUARD = "io.github.dreed47.buttonguard"
private const val BETWEEN_TAPS_MILLIS = 60L
private const val NO_ANSWER_MILLIS = 5_000L
private const val SWITCHED_OFF_MILLIS = 15_000L
