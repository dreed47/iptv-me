package io.github.dreed47.iptvme

import java.io.File
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ButtonsTest {
    private val now = Instant.parse("2026-01-10T18:00:00Z")
    private val nhl = Sport("nhl", "NHL")

    private fun game(title: String, hours: Long, live: Boolean = false, mine: Boolean = true, playable: Boolean = true) = Game(
        title, title, now.plusSeconds(hours * 3600), live, mine, "", if (playable) listOf(GameOption("A", "/a", false)) else emptyList(),
    )
    private fun pick(playing: String?, vararg games: Pair<Sport, Game>) =
        teamGame(games.groupBy({ it.first }, { it.second }).map { (s, g) -> s to Games(g, null) }, playing, now)?.let { it.sport.key + " " + it.game.title }

    @Test fun theNameOfTheStartedActivityTellsTheAction() {
        assertEquals(ButtonAction.TEAM, ButtonAction.of("io.github.dreed47.iptvme.ButtonTeam"))
        assertNull(ButtonAction.of("io.github.dreed47.iptvme.MainActivity"))
        assertNull(ButtonAction.of(null))
    }

    @Test fun everyActionIsInTheManifest() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val listed = Regex("""activity-alias android:name="\.(\w+)"""").findAll(manifest).map { it.groupValues[1] }.toSet()
        assertEquals(ButtonAction.entries.map { it.alias }.toSet(), listed)
    }

    @Test fun aButtonCanOpenEachProfile() {
        val saved = """{"people":[{"id":1,"name":"Ann","kids":false},{"id":3,"name":"Kids","kids":true}],"pin":true}"""
        assertEquals(listOf("1" to "Open Ann", "3" to "Open Kids"), profileChoices(saved))
        assertEquals(emptyList<Any>(), profileChoices(null))
        assertEquals(emptyList<Any>(), profileChoices("damaged"))
    }

    @Test fun aGameThatIsOnComesFirst() {
        assertEquals("nhl On", pick(null, NFL to game("Soon", 1), NFL to game("Other", -1, live = true, mine = false), nhl to game("On", -1, live = true)))
        assertEquals("nhl On", pick("On", NFL to game("Soon", 1), nhl to game("On", -1, live = true)))
    }

    @Test fun anotherPressSwitchesBetweenTwoGames() {
        val both = arrayOf(NFL to game("A", -1, live = true), nhl to game("B", -1, live = true))
        assertEquals("nfl A", pick(null, *both))
        assertEquals("nhl B", pick("A", *both))
        assertEquals("nfl A", pick("B", *both))
    }

    @Test fun aGameWithoutAChannelIsOnlyShown() {
        val dark = NFL to game("Dark", -1, live = true, playable = false)
        assertEquals("nfl Dark", pick(null, dark, nhl to game("Soon", 2)))
        assertEquals("nhl On", pick(null, dark, nhl to game("On", -1, live = true)))
    }

    @Test fun otherwiseTheNextGameOfATeam() {
        assertEquals("nhl Sooner", pick(null, NFL to game("Later", 30), nhl to game("Sooner", 5), nhl to game("Over", -6), nhl to game("Theirs", 1, mine = false)))
        assertNull(pick(null, NFL to game("Theirs", 1, mine = false)))
    }

    @Test fun carriesOnWithTheLastTitleThatHasSomethingLeft() {
        val movie = Movie("1", "Movie", watched = 10)
        val seen = Series("2", "Seen", watched = 30)
        val going = Series("3", "Going", watched = 20, next = Episode("9", 1, 2))
        assertEquals("Going", toResume(listOf(movie), listOf(seen, going))?.title)
        assertEquals("Movie", toResume(listOf(movie), listOf(seen))?.title)
        assertNull(toResume(listOf(Movie("1", "New")), listOf(seen)))
    }

    @Test fun putsTheTeamsGamesOnTheSportsPage() {
        val found = mapOf(
            NFL to Games(listOf(game("Sunday", 30), game("Other", 1, mine = false), game("Blocked", -2, live = true, playable = false)), null),
            nhl to Games(listOf(game("Tonight", 3), game("On now", -1, live = true)), null),
        )
        assertEquals(listOf("On now", "Blocked", "Tonight", "Sunday"), teamGames(found).map { it.game.title })
        assertEquals(6, teamGames(mapOf(NFL to Games(List(9) { game("$it", it.toLong()) }, null))).size)
        assertEquals(emptyList<TeamGame>(), teamGames(emptyMap()))
    }
}
