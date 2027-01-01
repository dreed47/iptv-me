package io.github.dreed47.iptvme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteTest {
    @Test fun tapsComeInOrder() {
        assertEquals(
            listOf(Tap.Press(TapButton.UP), Tap.Press(TapButton.OK), Tap.Find("some show")),
            parseTaps("""{"taps": [{"key": "up"}, {"key": "ok"}, {"search": "some show"}]}"""),
        )
        assertEquals(emptyList<Tap>(), parseTaps("""{"taps": []}"""))
    }

    @Test fun aButtonFromANewerServerIsLeftOut() {
        assertEquals(listOf(Tap.Press(TapButton.BACK)), parseTaps("""{"taps": [{"key": "dance"}, {"key": "back"}]}"""))
    }

    /** The page has a button for everything that the app can do. */
    @Test fun theSameButtonsAsOnThePage() {
        val page = File("../server/static/home.html").readText()
        val there = Regex("data-key=\"(\\w+)\"").findAll(page).map { it.groupValues[1] }.toSet()
        assertEquals(TapButton.entries.map { it.name.lowercase() }.toSet(), there)
        assertTrue(there.isNotEmpty())
    }
}
