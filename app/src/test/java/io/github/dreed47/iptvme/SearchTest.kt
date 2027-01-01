package io.github.dreed47.iptvme

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTest {
    private val news = Channel("5.1", "City News", "/5.1", key = "ant:5.1", network = "NBC")
    private val movies = Channel("171", "Movie Time", "/171")

    @Test fun channelsAreFoundByNameNetworkOrNumber() {
        fun found(typed: String) = SearchIndex(listOf(news, movies), emptyMap(), emptyList(), emptyList()).search(typed, 0).channels
        assertEquals(listOf(news), found("nbc"))
        assertEquals(listOf(news), found("new ci"))
        assertEquals(listOf(news), found("5.1"))
        assertEquals(listOf(movies), found("171"))
        assertTrue(found("").isEmpty())
        assertTrue(found("ews").isEmpty())
    }

    @Test fun gamesAreFoundByCityOrTeamAndTheOnesOnNowComeFirst() {
        fun game(id: String, title: String, start: String, live: Boolean, vararg teams: String) =
            TeamGame(Sport("nfl", "NFL"), Game(id, title, Instant.parse(start), live, false, "", emptyList(), teams = teams.toList()))
        val games = listOf(
            game("late", "Steelers at Ravens", "2027-01-10T18:00:00Z", false, "Pittsburgh Steelers", "Baltimore Ravens"),
            game("next", "Steelers at Titans", "2027-01-03T18:00:00Z", false, "Pittsburgh Steelers", "Tennessee Titans"),
            game("on", "Jets at Titans", "2027-01-04T18:00:00Z", true, "New York Jets", "Tennessee Titans"),
            game("old", "Bears at Lions", "2027-01-03T18:00:00Z", false),
        )
        fun found(typed: String) = SearchIndex(emptyList(), emptyMap(), emptyList(), emptyList(), games).search(typed, 0)
        for (typed in listOf("pittsburgh", "steelers", "Pittsburgh Steelers", "steel"))
            assertEquals(typed, listOf("next", "late"), found(typed).games.map { it.game.id })
        assertEquals(listOf("on", "next"), found("tennessee").games.map { it.game.id })
        assertEquals(listOf("old"), found("bears").games.map { it.game.id })
        assertFalse(found("bears").empty)
        assertTrue(found("chicago").empty)
    }

    @Test fun foundChannelsAreNarrowedWhileTyping() {
        val found = listOf(news, movies)
        assertEquals(listOf(news), searchChannels(found, news.name))
        assertEquals(emptyList<Channel>(), searchChannels(found, "zebra"))
    }

    @Test fun showsAreOnNowOrLaterToday() {
        val guide = mapOf(
            "ant:5.1" to listOf(Show(0, 100, "Quiz"), Show(200, 300, "Quiz Night", "Big Final"), Show(300, 400, "Quiz Night"), Show(900, 999, "Quiz")),
            "171" to listOf(Show(50, 200, "The Quiz")),
        )
        fun found(typed: String) = SearchIndex(listOf(news, movies), guide, emptyList(), emptyList()).search(typed, 100, 900).airings.map { it.channel.key to it.show.start }
        assertEquals(listOf("171" to 50L, "ant:5.1" to 200L), found("quiz"))         // ended, repeated and tomorrow's ones are out
        assertEquals(listOf("ant:5.1" to 200L), found("final"))
    }

    @Test fun aFewWrongLettersAreForgivenWhenNothingFits() {
        val index = SearchIndex(listOf(news), emptyMap(), listOf(Movie("1", "Marshals"), Movie("2", "Heat"), Movie("3", "Marshall Law")), emptyList())
        fun found(typed: String) = index.search(typed, 0).movies.map { it.id }
        assertEquals(listOf("1", "3"), found("marshalls"))
        assertEquals(listOf("3"), found("marshall"))             // spelled right, so nothing else
        assertTrue(found("haet").isEmpty())                      // too short to guess
        assertTrue(misspelled("sienfeld", "seinfeld"))
        assertTrue(misspelled("freinds", "friends"))
        assertFalse(misspelled("martians", "marshals"))
        assertFalse(misspelled("12345", "12346"))
    }

    @Test fun smallWordsSignsAndAccentsDoNotMatter() {
        val index = SearchIndex(
            listOf(news), emptyMap(), listOf(Movie("1", "Annie & Mary's Big House"), Movie("2", "Super-Girl"), Movie("3", "Amélie"), Movie("4", "The Yard")), emptyList(),
        )
        fun found(typed: String) = index.search(typed, 0).movies.map { it.id }
        for (typed in listOf("Annie and Mary", "annie & marys", "Annie Mary", "Annie Mary s big", "the annie house", "Annei and Mary's big")) {
            assertEquals(typed, listOf("1"), found(typed))
        }
        assertEquals(listOf("2"), found("supergirl"))
        assertEquals(listOf("3"), found("amelie"))
        assertEquals(listOf("4"), found("a yard"))
        assertEquals(listOf("4"), found("the"))
        assertTrue(found("annie dog").isEmpty())
    }

    @Test fun theTvDayEndsAtFiveInTheMorning() {
        val zone = ZoneId.of("America/New_York")
        fun at(day: Int, hour: Int) = LocalDateTime.of(2026, 1, day, hour, 0).atZone(zone).toEpochSecond()
        assertEquals(at(6, 5), endOfDay(at(5, 20), zone))
        assertEquals(at(6, 5), endOfDay(at(6, 1), zone))
        assertEquals(at(7, 5), endOfDay(at(6, 5), zone))
    }

    @Test fun timeLeftIsInMinutes() {
        assertTrue(timeLeft(Show(0, 3600, "A"), 2100).contains("25 min"))
        assertTrue(timeLeft(Show(0, 3600, "A"), 3599).contains("1 min"))
    }
}
