package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ScreensaverTest {
    private val minute = 60_000L

    @Test fun comesAfterFiveMinutesWithoutAButton() {
        val idle = Idle(0)
        idle.check(5 * minute - 1)
        assertFalse(idle.showing)
        idle.key(down = true, repeat = 0, now = 4 * minute)
        idle.check(5 * minute)
        assertFalse(idle.showing)
        idle.check(9 * minute)
        assertTrue(idle.showing)
    }

    @Test fun letsTheTvSleepAfterThirtyMinutes() {
        val idle = Idle(0)
        idle.check(5 * minute)
        idle.check(35 * minute - 1)
        assertFalse(idle.asleep)
        idle.check(35 * minute)
        assertTrue(idle.asleep)
        idle.touched(36 * minute)
        assertFalse(idle.asleep || idle.showing)
    }

    @Test fun thePressThatClosesItDoesNothingElse() {
        val idle = Idle(0)
        assertFalse(idle.key(down = true, repeat = 0, now = 0))
        assertFalse(idle.key(down = false, repeat = 0, now = 0))
        idle.check(5 * minute)
        val now = 6 * minute
        assertTrue(idle.key(down = true, repeat = 0, now = now))
        assertFalse(idle.showing)
        assertTrue(idle.key(down = true, repeat = 1, now = now))     // still held
        assertTrue(idle.key(down = false, repeat = 0, now = now))
        assertFalse(idle.key(down = true, repeat = 0, now = now))
        assertFalse(idle.key(down = false, repeat = 0, now = now))
    }

    @Test fun showsEachTitleWithAPictureOnce() {
        val titles = listOf(Movie("1", "One", backdrop = "a"), Movie("2", "None"), Movie("3", "Empty", backdrop = ""), Movie("4", "Same", backdrop = "a"), Movie("5", "Two", backdrop = "b"))
        assertEquals(setOf("1", "5"), forScreensaver(titles).map { it.id }.toSet())
        assertEquals(2, forScreensaver(titles).size)
    }

    @Test fun tellsAboutTheNextGame() {
        val now = Instant.parse("2026-01-10T18:00:00Z")
        val sport = Sport("nfl", "NFL")
        fun game(live: Boolean) = TeamGame(sport, Game("1", "Bengals at Colts", now, live, true, "", emptyList()))
        assertNull(gameLine(null, now))
        assertEquals("Bengals at Colts is on now", gameLine(game(true), now))
        assertEquals("Next game: Bengals at Colts, ${gameTime(now, now)}", gameLine(game(false), now))
    }

    @Test fun isOnUntilTheSettingsPageTurnsItOff() {
        fun parsed(settings: String) = parseConfig("""{"manager_url":"http://tv.example","settings":{$settings},"channels":[]}""").settings.screensaver
        assertTrue(parsed(""))                                       // an older server doesn't tell
        assertFalse(parsed(""""screensaver":false"""))
    }
}
