package io.github.dreed47.iptvme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** A profile. For [kids], the settings server sends only what a grown-up allowed. [picture] is a path on that server. */
data class Person(val id: String, val name: String, val kids: Boolean, val picture: String? = null)

/** Everyone who watches, and whether leaving the kids needs a PIN. */
data class People(val all: List<Person>, val pin: Boolean) {
    fun find(id: String?) = all.find { it.id == id }

    /** [locked] means that the kids were the last to watch. */
    fun needsPin(to: Person, locked: Boolean) = pin && locked && !to.kids
}

fun parsePeople(json: String): People {
    val o = JSONObject(json)
    return People(
        o.getJSONArray("people").objects().map { Person(it.get("id").toString(), it.getString("name"), it.getBoolean("kids"), it.optString("picture").takeIf { path -> path.startsWith("/") }) },
        o.getBoolean("pin"),
    )
}

private val faces = listOf(Color(0xFF2F6FB0), Color(0xFF9A4F9E), Color(0xFFB5572B), Color(0xFF3C7F4C), Color(0xFF7A6A1E), Color(0xFF8C3A4B))

/**
 * Asks who is watching. The person with the id [last] has the focus, so the usual choice is one press.
 * At the bottom is a button that looks for a newer version with [onCheck], which returns what to tell the viewer.
 */
@Composable
fun WhoScreen(address: String, people: List<Person>, last: String?, problem: String, onAddress: () -> Unit, onCheck: (suspend () -> String)?, onPick: (Person) -> Unit) {
    val focus = remember { FocusRequester() }
    val start = remember { people.indexOfFirst { it.id == last }.coerceAtLeast(0) }
    Column(Modifier.fillMaxSize().padding(top = 90.dp), Arrangement.spacedBy(36.dp), Alignment.CenterHorizontally) {
        Text("Who’s watching?", color = white, fontSize = 38.sp)
        LazyRow(
            state = rememberLazyListState((start - 1).coerceAtLeast(0)),
            contentPadding = PaddingValues(horizontal = 48.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            itemsIndexed(people, key = { _, p -> p.id }) { i, p ->
                Button(
                    { onPick(p) }, Modifier.size(170.dp, 200.dp).then(if (i == start) Modifier.focusRequester(focus) else Modifier),
                    shape = ButtonDefaults.shape(RoundedCornerShape(16.dp)), contentPadding = PaddingValues(12.dp),
                ) {
                    Column(Modifier.fillMaxSize(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                        Box(Modifier.size(100.dp).background(faces[i % faces.size], CircleShape).clip(CircleShape), Alignment.Center) {
                            // Under the picture, for while it loads and for when it can't.
                            Text(p.name.take(1).uppercase(), color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                            p.picture?.let { AsyncImage(rememberPicture(address + it), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        }
                        Text(p.name, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (problem.isNotEmpty()) {
            Text(problem, color = quiet, fontSize = 20.sp)
            Button(onAddress) { Text("Change address", fontSize = 20.sp) }
        }
        if (onCheck != null) {
            Spacer(Modifier.weight(1f))
            CheckForUpdates(onCheck)
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; withFrameNanos { }; runCatching { focus.requestFocus() } }
}

@Composable
private fun CheckForUpdates(onCheck: suspend () -> String) {
    var said by remember { mutableStateOf("You have version ${BuildConfig.VERSION_NAME}") }
    var checking by remember { mutableStateOf(false) }
    if (checking) LaunchedEffect(Unit) {
        said = "Checking…"
        said = onCheck()
        checking = false
    }
    Row(Modifier.padding(bottom = 36.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Text(said, color = quiet, fontSize = 16.sp)
        // It stays enabled while it works: a button that turns off loses the focus.
        Button({ checking = true }) { Text("Check for updates", fontSize = 16.sp) }
    }
}

private const val PIN_LENGTH = 4
private const val ERASE = "⌫"
private val pad = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", ERASE))

/** Asks for the PIN that lets a grown-up in after the kids. The settings server checks it, so the TV never knows it. */
@Composable
fun PinScreen(name: String, server: Server, onBack: () -> Unit, onOpen: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun press(key: String) {
        if (key == ERASE) typed = typed.dropLast(1)
        else if (typed.length < PIN_LENGTH) {
            typed += key
            note = ""
        }
    }
    LaunchedEffect(typed.length == PIN_LENGTH) {
        if (typed.length < PIN_LENGTH) return@LaunchedEffect
        note = try {
            if (withContext(Dispatchers.IO) { server.checkPin(typed) }) {
                onOpen()
                return@LaunchedEffect
            }
            "Wrong PIN. Try again."
        } catch (e: ServerSaid) {
            if (e.code == 429) "Too many tries. Wait a minute, then try again." else "Can't check the PIN right now. Try again."
        } catch (e: IOException) {
            "Can't reach the settings server to check the PIN."
        } catch (e: JSONException) {
            "Can't check the PIN right now. Try again."
        }
        typed = ""
    }
    BackHandler(onBack = onBack)
    Column(
        Modifier.fillMaxSize().padding(top = 36.dp).onPreviewKeyEvent { e ->
            // A remote or keyboard with numbers can type them.
            val code = e.key.nativeKeyCode
            val digit = when (code) {
                in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> code - android.view.KeyEvent.KEYCODE_0
                in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> code - android.view.KeyEvent.KEYCODE_NUMPAD_0
                else -> return@onPreviewKeyEvent false
            }
            if (e.type == KeyEventType.KeyDown) press(digit.toString())
            true
        },
        Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally,
    ) {
        Text("Type the PIN for $name", color = white, fontSize = 32.sp)
        Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(18.dp)) {
            repeat(PIN_LENGTH) { Box(Modifier.size(22.dp).background(if (it < typed.length) white else Color(0xFF34434F), CircleShape)) }
        }
        pad.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                row.forEach { key ->
                    if (key.isEmpty()) Box(Modifier.size(96.dp, 60.dp))
                    else Button({ press(key) }, Modifier.size(96.dp, 60.dp).then(if (key == "5") Modifier.focusRequester(focus) else Modifier), contentPadding = PaddingValues(0.dp)) {
                        Box(Modifier.fillMaxSize(), Alignment.Center) { Text(key, fontSize = 26.sp) }
                    }
                }
            }
        }
        Text(note, Modifier.fillMaxWidth().padding(horizontal = 48.dp), white, 20.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
}
