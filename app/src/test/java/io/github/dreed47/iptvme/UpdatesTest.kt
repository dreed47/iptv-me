package io.github.dreed47.iptvme

import org.json.JSONException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatesTest {
    private val files = "https://example.test/releases/download/"
    private val hash = "ab".repeat(32)

    private fun release(
        tag: String = "v0.19", name: String = "iptv-me.apk", url: String = "${files}v0.19/iptv-me.apk",
        size: Long = 5_000, digest: String = "sha256:$hash", body: String = "\"- One\\r\\n\\r\\n- Two `x`\"",
    ) = parseRelease(
        """{"tag_name":"$tag","body":$body,"assets":[{"name":"notes.txt"},
           {"name":"$name","browser_download_url":"$url","size":$size,"digest":"$digest"}]}""", files,
    )

    @Test fun comparesVersionsAsNumbers() {
        assertTrue(newer("0.19", "0.18"))
        assertTrue(newer("v0.100", "0.99"))
        assertTrue(newer("1.0", "0.99"))
        assertTrue(newer("0.18.1", "0.18"))
        assertFalse(newer("0.18", "0.18"))
        assertFalse(newer("0.18.0", "0.18"))
        assertFalse(newer("0.9", "0.18"))
    }

    @Test fun anOddVersionIsNeverNewer() {
        for (odd in listOf("", "beta 1", "9.9-rc1", "9999999999", "٣.٤", "1..2", "1.2\n")) assertFalse(odd, newer(odd, "0.18"))
        assertFalse(newer("0.19", "beta 1"))
    }

    @Test fun opensWithAFreshAnswer() {
        val minute = 60_000L
        assertEquals(0, untilNextCheck(null, opened = false, answer = false))
        // Opened again: soon enough to see a new version, but not for every press of the Home button.
        assertEquals(5 * minute, untilNextCheck(10 * minute, opened = true, answer = true))
        assertEquals(0, untilNextCheck(15 * minute, opened = true, answer = true))
        // Left open: a few times a day.
        assertEquals(345 * minute, untilNextCheck(15 * minute, opened = false, answer = true))
        assertEquals(0, untilNextCheck(400 * minute, opened = false, answer = true))
        // No answer last time: try again soon.
        assertEquals(5 * minute, untilNextCheck(10 * minute, opened = false, answer = false))
    }

    @Test fun aPressAsksNowButNotAgainAndAgain() {
        assertTrue(asksAgain(null, answer = false))
        assertFalse(asksAgain(59_000, answer = true))
        assertTrue(asksAgain(60_000, answer = true))
        assertTrue(asksAgain(1_000, answer = false))
    }

    @Test fun aPressAlwaysGetsAnAnswer() {
        assertTrue(checkResult(false, release(), "0.18")!!.startsWith("No answer from GitHub"))
        assertTrue(checkResult(true, null, "0.18")!!.startsWith("No answer from GitHub"))
        assertEquals("You have the newest version, 0.19.", checkResult(true, release(), "0.19"))
        assertEquals("You have the newest version, 0.20.", checkResult(true, release(), "0.20"))
        assertEquals("Version 0.19 isn't ready for TVs yet. Try again later.", checkResult(true, release(digest = ""), "0.18"))
        assertNull(checkResult(true, release(), "0.18"))
    }

    @Test fun readsARelease() {
        val r = release()
        assertEquals("0.19", r.version)
        assertEquals("•  One\n•  Two x", r.notes)
        assertEquals(Apk("${files}v0.19/iptv-me.apk", 5_000, hash), r.apk)
    }

    @Test fun trustsOnlyItsOwnFiles() {
        assertNull(release(name = "other.apk").apk)
        assertNull(release(url = "https://elsewhere.test/iptv-me.apk").apk)
        assertNull(release(url = "http://example.test/releases/download/iptv-me.apk").apk)
        assertNull(release(url = "$files../../../other/iptv-me.apk").apk)
        assertNull(release(size = 0).apk)
        assertNull(release(size = 100_000_001).apk)
        assertNull(release(digest = "").apk)
        assertNull(release(digest = "md5:123").apk)
    }

    @Test fun aBetaHomeGetsTheNewestOfAnyKind() {
        assertEquals("https://example.test/releases?per_page=10", betaFeed("https://example.test/releases/latest"))
        val list = """[{"tag_name":"v0.9"},{"tag_name":"v0.21","draft":true},{"tag_name":"nightly"},{"tag_name":"v0.20","prerelease":true},{"tag_name":"v0.19"}]"""
        assertEquals("0.20", parseRelease(newestOf(list), files).version)
        assertThrows(JSONException::class.java) { newestOf("[]") }
        assertThrows(JSONException::class.java) { newestOf("""{"message":"Not Found"}""") }
    }

    @Test fun longNotesFitTheScreen() {
        val r = release(body = "\"" + "word ".repeat(100) + "\\n" + "- line\\n".repeat(50) + "\"")
        assertEquals(9, r.notes.lines().size)
        assertEquals(200, r.notes.lines().first().length)
    }

    @Test fun aReleaseWithoutNotesOrFiles() {
        val r = parseRelease("""{"tag_name":"v0.19","body":null}""", files)
        assertEquals("", r.notes)
        assertNull(r.apk)
        assertThrows(JSONException::class.java) { parseRelease("""{"tag_name":"beta 1"}""", files) }
        assertThrows(JSONException::class.java) { parseRelease("""{"message":"Not Found"}""", files) }
    }
}
