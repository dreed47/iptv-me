package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoviesTest {
    private fun movie(id: String, title: String, added: String = "", genres: List<String> = emptyList(), position: Int = 0, watched: Long = 0, year: String? = null, listed: Long = 0) =
        Movie(id, title, year, added = added, genres = genres, position = position, watched = watched, listed = listed)

    @Test fun readsMovies() {
        val l = parseMovies("""{"ok":false,"loading":true,"movies":[
            {"id":"7","title":"Swim","year":null,"is_4k":true,"added":"2026-12-01T00:00:00Z","plot":"P","genres":["Drama","Sports"],
             "seconds":7680,"rating":"7.25","poster":"http://p","backdrop":"","position":90,"watched":5}]}""")
        assertEquals(Library(listOf(Movie("7", "Swim", null, true, "2026-12-01T00:00:00Z", "P", listOf("Drama", "Sports"), 7680, "7.25",
            "http://p", null, 90, 5)), ok = false, loading = true), l)
        assertEquals("2 h 8 min  ·  Drama, Sports  ·  Rated 7.3  ·  4K", l.movies[0].facts)
    }

    @Test fun buildsRows() {
        val list = listOf(
            movie("1", "A", "2026-01", listOf("Drama"), 100, 5), movie("2", "B", "2026-03", listOf("Drama", "Comedy")),
            movie("3", "C", "2026-02", listOf("Drama"), 100, 9),
        )
        assertEquals(
            listOf("Recently added" to "231", "Drama" to "123", "All movies" to "123"),
            titleRows(list, "All movies").map { r -> r.name to r.titles.joinToString("") { it.id } },
        )
        assertEquals(emptyList<TitleRow<Movie>>(), titleRows(emptyList<Movie>(), "All movies"))
    }

    @Test fun putsTheViewersRowsFirstAndPopularLast() {
        val library = listOf(movie("1", "A"), movie("2", "B", listed = 3))
        val touched = library + listOf(movie("8", "Started", watched = 9), movie("9", "Saved", listed = 7))
        val show = Series("6", "F")
        val popular = Streaming(listOf(TitleRow("Popular on A", listOf(movie("5", "E"), show)), TitleRow("New on A", listOf(show)))).only<Movie>()
        fun rows(vararg of: List<TitleRow<Movie>>) = of.flatMap { rows -> rows.map { r -> r.name to r.titles.joinToString("") { it.id } } }
        assertEquals(
            listOf("Continue watching" to "8", "Your watchlist" to "92", "Recently added" to "12", "All movies" to "12", "Popular on A" to "5"),
            rows(pageRows(touched, library, popular, "All movies")),
        )
        assertEquals(listOf("Popular on A" to "5"), rows(pageRows(emptyList(), emptyList(), popular, "All movies")))   // no library
    }

    @Test fun findsMoviesByAnyWord() {
        val list = listOf(movie("1", "The Swimmer's Son", year = "1989"), movie("2", "Swimming"), movie("3", "Amélie"))
        fun ids(typed: String) = searchTitles(list, typed).joinToString("") { it.id }
        assertEquals(listOf("21", "1", "1", "3", "", ""), listOf("swim", "swimmers son", "SON 1989", "amél", "wim", "  ").map(::ids))
    }

    @Test fun remembersOnlyPlacesWorthResuming() {
        val l = Library(listOf(movie("1", "A"), movie("2", "B")))
        fun after(position: Int) = l.withPlace("1", position, 6000, 42).movies.map { it.position to it.watched }
        assertEquals(listOf(3000 to 42L, 0 to 0L), after(3000))
        assertEquals(listOf(0 to 0L, 0 to 0L), after(59))
        assertEquals(listOf(0 to 0L, 0 to 0L), after(5700))
    }

    @Test fun choosesFullEnglishSubtitles() {
        fun t(language: String?, label: String? = null, forced: Boolean = false, deaf: Boolean = false, playable: Boolean = true) =
            SubtitleTrack(language, label, forced, deaf, playable)
        assertNull(subtitlesIn("en", listOf(t("fr"), t("es", "English"), t(null), t("en", playable = false))))
        assertEquals(3, subtitlesIn("en", listOf(t("en", forced = true), t("en", "SDH"), t("fr"), t("en"), t("en"))))
        assertEquals(1, subtitlesIn("en", listOf(t("en", "Forced"), t("en-US", deaf = true))))
        assertEquals(1, subtitlesIn("en", listOf(t("und"), t("und", "English"))))
        assertEquals(0, subtitlesIn("en", listOf(t("en", forced = true))))
        assertEquals(1, subtitlesIn("es", listOf(t("en"), t("es-419"))))
        assertEquals(1, subtitlesIn("es", listOf(t(null, "English"), t(null, "Español"))))
        assertNull(subtitlesIn("xx", listOf(t(null, "English"), t("en"))))
    }

    @Test fun writesTimes() {
        assertEquals(listOf("0:05", "12:07", "2:08:00"), listOf(5L, 727L, 7680L).map(::clockTime))
        assertEquals(listOf("2 h", "45 min", "1 h 1 min"), listOf(7200, 2700, 3660).map(::spokenLength))
        assertEquals(listOf("-0:00", "-24:40", "-1:23:45"), listOf(600L to 600L, 100L to 1580L, 400L to 5425L).map { (p, l) -> timeLeft(p, l) })
        assertEquals("-0:00", timeLeft(9000L, 100L))
    }
}
