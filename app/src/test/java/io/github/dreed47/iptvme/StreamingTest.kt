package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamingTest {
    private val streaming = parseStreaming(
        """{"rows":[{"name":"Popular on A","titles":[
            {"kind":"movie","id":"7","title":"Film","is_4k":false,"id_4k":"70","picked":false,"seconds":6000},
            {"kind":"series","id":"7","title":"Show","picked":false,"seasons":2},
            {"kind":"movie","id":"7","title":"Film again","picked":false}]},
          {"name":"New on A","titles":[]},
          {"name":"New on B","titles":[
            {"kind":"movie","id":"8","title":"Only 4K","is_4k":true,"id_4k":"8","picked":true},
            {"kind":"movie","id":"7","title":"Film","id_4k":"70","picked":false,"seconds":6000}]}],
         "credit":"From somewhere","loading":false}"""
    )

    private fun titles(s: Streaming, row: Int) = s.rows[row].titles

    @Test fun rowsMixMoviesAndSeriesWithoutDoublesOrEmptyRows() {
        assertEquals(listOf("Popular on A", "New on B"), streaming.rows.map { it.name })
        assertEquals(listOf("m:7", "s:7"), titles(streaming, 0).map { it.homeKey })
        assertEquals("From somewhere", streaming.credit)
    }

    @Test fun fourKKeepsThePlaceOfTheRegularMovie() {
        val f = streaming.movie("7")!!.feature4k!!
        assertEquals("7", f.id)
        assertEquals("/api/tv/movies/70/stream", f.path)
        assertNull(streaming.movie("8")!!.feature4k)
    }

    @Test fun aSearchPutsTheViewersOwnTitlesFirstAndLearnsTheRestOfAMovieLater() {
        val found = parseFound(
            """{"titles":[{"kind":"movie","id":"1","title":"Mine","picked":true,"poster":"http://a/1.jpg"},
                {"kind":"movie","id":"2","title":"Other","picked":false,"id_4k":"20","poster":"http://a/2.jpg"}]}"""
        )
        val movies = found.rows.single().titles.filterIsInstance<Movie>()
        assertEquals(listOf("3", "1", "2"), withFound(listOf(Movie("3", "Mine too"), Movie("1", "Mine")), movies).map { it.id })
        assertEquals(listOf("✓", null), movies.map(::searchBadge))
        val known = found.withDetails(Movie("2", "Other", plot = "A plot", position = 90, picked = false)).movie("2")!!
        assertEquals(listOf("A plot", "20", "http://a/2.jpg", 90), listOf(known.plot, known.id4k, known.poster, known.position))
    }

    @Test fun addingChangesEveryRowButNotTheSeriesWithTheSameNumber() {
        val s = streaming.withPicked(streaming.movie("7")!!, true)
        assertEquals(listOf(true, false), titles(s, 0).map { it.picked })
        assertEquals(listOf(true, true), titles(s, 1).map { it.picked })
        assertEquals(listOf("✓", "Series"), titles(s, 0).map(::mixedBadge))
        assertEquals("4K ✓", mixedBadge(titles(s, 1)[0]))
        assertNull(mixedBadge(titles(streaming, 0)[0]))
        assertEquals(streaming, s.withPicked(streaming.movie("7")!!, false))
    }

    @Test fun placeShowsInEveryRow() {
        val s = streaming.withPlace("7", 600, 6000, 99)
        assertEquals(listOf(600, 600), listOf(titles(s, 0)[0], titles(s, 1)[1]).map { (it as Movie).position })
        assertEquals(0L, titles(s, 0)[1].watched)
        assertEquals(0, s.withPlace("7", 5990, 6000, 100).movie("7")!!.position)
    }

    @Test fun listsShowOnlyPickedTitles() {
        val library = parseMovies("""{"movies":[{"id":"1","title":"Mine"},{"id":"2","title":"Started","picked":false,"watched":5}]}""")
        assertEquals(listOf("Mine"), library.mine.map { it.title })
        assertEquals(listOf("Mine", "Started"), library.withPicked("2", true).mine.map { it.title })
        assertEquals(listOf("Started"), continueWatching(library.movies, emptyList()).map { it.title })
    }
}
