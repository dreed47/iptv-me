package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SeriesTest {
    private fun episode(season: Int, number: Int, name: String = "", seconds: Int = 0, position: Int = 0) =
        Episode("$season-$number", season, number, name, seconds = seconds, position = position)

    private val show = Series("7", "Boats", episodes = listOf(episode(1, 1), episode(1, 2), episode(2, 1), episode(0, 1), episode(0, 2)))

    @Test fun readsTheList() {
        val l = parseSeriesLibrary("""{"ok":true,"loading":true,"series":[
            {"id":"7","title":"Boats","year":"2005","is_4k":false,"added":"2026-12-01","plot":"P","genres":["Comedy"],"rating":"8.6",
             "poster":"http://p","backdrop":null,"seasons":2,"episode_count":30,"watched":12.75,
             "next":{"id":"70","season":2,"number":4,"name":"Oars","plot":"","seconds":1200,"aired":"2026-12-10","picture":null,"position":300,"watched":false,"new":true},"new":2},
            {"id":"8","title":"New","year":null,"seasons":1,"episode_count":1,"next":null,"watched":0}]}""")
        assertTrue(l.loading)
        val (boats, new) = l.series
        assertEquals("2005  ·  2 seasons  ·  30 episodes  ·  Comedy  ·  Rated 8.6", boats.facts)
        assertEquals(Episode("70", 2, 4, "Oars", seconds = 1200, position = 300, new = true, aired = LocalDate.of(2026, 12, 10)), boats.next)
        assertEquals(listOf(true, false), listOf(boats.new, new.new))
        assertEquals(listOf("S2 E4", 12L, 0.25f), listOf(boats.badge, boats.watched, boats.part))
        assertEquals("1 season  ·  1 episode", new.facts)
        assertEquals(listOf(null, null, 0f), listOf(new.next, new.badge, new.part))
    }

    @Test fun readsEpisodesOnce() {
        val s = parseSeries("""{"id":"7","title":"Boats","next":null,"episodes":[
            {"id":"1","season":1,"number":1,"name":"Start","watched":true,"picture":"http://e"},
            {"id":"1","season":1,"number":1,"name":"Again"},{"id":"2","season":0,"number":3,"name":null}]}""")
        assertEquals(listOf("1.  Start", "3.  Episode 3"), s.episodes.map { it.line })
        assertEquals(listOf(true, false), s.episodes.map { it.watched })
        assertEquals(listOf(1, 0), s.seasons)
    }

    @Test fun readsAirDates() {
        val s = parseSeries("""{"id":"7","title":"Boats","next":null,"episodes":[
            {"id":"1","season":1,"number":1,"aired":"2026-12-10"},{"id":"2","season":1,"number":2,"aired":""},
            {"id":"3","season":1,"number":3,"aired":"0000-00-00"},{"id":"4","season":1,"number":4,"aired":null},
            {"id":"5","season":1,"number":5,"aired":"2027-01-07"},{"id":"6","season":0,"number":1,"aired":"2026-12-24"}]}""")
        assertEquals(listOf("Thu, Dec 10, 2026", null, null, null, "Thu, Jan 7, 2027", "Thu, Dec 24, 2026"), s.episodes.map { it.aired?.let(::airDate) })
        val today = LocalDate.of(2026, 12, 29)
        assertNull("a later episode without a date hides it", s.latest(today))
        assertEquals(LocalDate.of(2026, 12, 10), s.copy(episodes = s.episodes.filter { it.aired != null }).latest(today))
        assertEquals("an earlier gap does not", LocalDate.of(2027, 1, 7), s.latest(LocalDate.of(2027, 1, 8)))
        assertEquals(LocalDate.of(2026, 12, 24), s.copy(episodes = s.episodes.filter { it.season == 0 }).latest(today))
        assertNull(show.latest(today))
    }

    @Test fun nextFollowsSeasonsButNotIntoSpecials() {
        val e = show.episodes
        assertEquals(listOf(e[1], e[2], null, e[4], null), e.map(show::after))
        assertNull(show.after(episode(9, 9)))
    }

    @Test fun namesTheEpisodeForThePlayer() {
        assertEquals(
            Feature("2-1", "Boats  ·  S2 E1  ·  Oars", 60, "/api/tv/series/7/episodes/2-1/stream", "episode"),
            show.feature(episode(2, 1, "Oars", 60)),
        )
        assertEquals("Boats  ·  Special 1", show.feature(episode(0, 1)).title)
    }

    @Test fun updatesOneRow() {
        val l = SeriesLibrary(listOf(Series("6", "A"), Series("7", "Old"))).with(show)
        assertEquals(listOf("A", "Boats"), l.series.map { it.title })
        assertEquals(emptyList<Episode>(), l.series[1].episodes)
    }

    @Test fun asksAfterThreeUntouchedEpisodes() {
        val u = Untouched()
        assertFalse(u.episodeEnded())
        assertFalse(u.episodeEnded())
        u.touched()
        assertEquals(listOf(false, false, true), List(3) { u.episodeEnded() })
    }

    @Test fun countsTheEpisodesOfASeason() {
        val s = Series(
            "7", "Boats", episodes = listOf(episode(1, 1), episode(1, 2), episode(2, 1), episode(3, 1), episode(4, 12), episode(5, 1), episode(6, 1)),
            sizes = mapOf(1 to SeasonSize(2, 2), 2 to SeasonSize(3, 2), 3 to SeasonSize(2, 1), 4 to SeasonSize(10, 10), 6 to SeasonSize(3, 3)),
        )
        assertEquals(listOf("2", "1 of 3", "1 of 2", "1", "1", "1 of 3"), (1..6).map { s.count(it) })
        assertEquals("All episodes of this season are here.", s.missing(1))
        assertEquals("1 episode is missing at the provider.  1 hasn't aired yet.", s.missing(2))
        assertEquals("All episodes so far are here.  1 hasn't aired yet.", s.missing(3))
        assertNull(s.missing(4))        // numbered in another way
        assertNull(s.missing(5))
        assertEquals("2 episodes are missing at the provider.", s.missing(6))
    }

    @Test fun readsTheSizesOfTheSeasons() {
        val s = parseSeries("""{"id":"7","title":"Boats","sizes":[{"season":1,"total":10,"aired":4}]}""")
        assertEquals(mapOf(1 to SeasonSize(10, 4)), s.sizes)
    }
}
