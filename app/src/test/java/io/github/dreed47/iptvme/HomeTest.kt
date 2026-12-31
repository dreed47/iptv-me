package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeTest {
    private val config = parseConfig(
        """{"manager_url":"http://tv.example:5102","settings":{},
        "channels":[{"number":"9","name":"A"},{"number":"3","name":"B","favorite":true}],
        "antenna":[{"key":"ant:3","number":"3","name":"C","url":"http://tuner.example/3","network":null,"favorite":true},
                   {"key":"ant:4","number":"4","name":"D","url":"http://tuner.example/4","network":null,"favorite":false}],
        "favorites":["ant:3","3"]}"""
    )

    private fun keys(last: String?, c: Config = config) = homeChannels(c, last).map { it.key }

    private fun channel(key: String) = config.all.first { it.key == key }

    @Test fun lastChannelComesFirstUnlessItIsAFavorite() {
        assertEquals(listOf("ant:3", "3"), keys(null))
        assertEquals(listOf("9", "ant:3", "3"), keys("9"))
        assertEquals(listOf("ant:3", "3"), keys("3"))
        assertEquals(listOf("ant:3", "3"), keys("gone"))
    }

    @Test fun removedFavoriteLeavesRightAway() {
        val less = config.withFavorite(channel("3"), false)
        assertEquals(listOf("ant:3"), keys(null, less))
        assertEquals(config, less.withFavorite(channel("3"), true))
    }

    @Test fun aFoundChannelComesAndGoesWithItsStar() {
        val found = parseChannels("""{"channels":[{"number":"","key":"feed:7","name":"Example","tag":"US HD","path":"/api/tv/channels/7/stream","favorite":false,"image":null}]}""")[0]
        assertEquals(true to "US HD", found.added to found.tag)
        val more = config.withFavorite(found, true)
        assertEquals(listOf("ant:3", "3", "feed:7"), keys(null, more))
        assertEquals(more, more.withFavorite(found, true))
        assertEquals(config, more.withFavorite(found, false))
        assertEquals(config, config.withFavorite(found, false))
        assertEquals("http://tv.example/api/tv/channels/7/stream?cushion=3", found.url("http://tv.example", 3))
    }

    @Test fun favoritesKeepTheViewersOrder() {
        val mine = config.withFavoriteOrder(listOf("3", "ant:3"))
        assertEquals(listOf("3", "ant:3"), keys(null, mine))
        assertEquals(listOf("3", "ant:3", "ant:4"), keys(null, mine.withFavorite(channel("ant:4"), true)))     // a new one goes to the end
        assertEquals(mine, mine.withFavorite(channel("3"), true))                                              // already one: it stays
    }

    @Test fun anOrderForSomeFavoritesLeavesTheOthersInPlace() {
        val four = config.withFavorite(channel("9"), true).withFavorite(channel("ant:4"), true)
        assertEquals(listOf("ant:3", "3", "9", "ant:4"), keys(null, four))
        assertEquals(listOf("ant:4", "3", "9", "ant:3"), keys(null, four.withFavoriteOrder(listOf("ant:4", "ant:3"))))
        assertEquals(listOf("ant:3", "9", "3", "ant:4"), keys(null, four.withFavoriteOrder(listOf("9", "gone", "9", "3"))))
    }

    @Test fun movingSlidesTheOthers() {
        val row = listOf("a", "b", "c", "d", "e")
        assertEquals(listOf("b", "a", "c", "d", "e"), row.slide("a", 1))
        assertEquals(listOf("a", "b", "c", "e", "d"), row.slide("e", -1))
        assertEquals(row, row.slide("e", 1))
        assertEquals(row, row.slide("a", -1))
        assertEquals(listOf("b", "c", "a", "d", "e"), row.slideLine("a", true, 2))
        assertEquals(listOf("a", "b", "c", "e", "d"), row.slideLine("d", true, 2))     // the last line is short
        assertEquals(row, row.slideLine("e", true, 2))
        assertEquals(row, row.slideLine("b", false, 2))
        assertEquals(listOf("a", "b", "e", "c", "d"), row.slideLine("e", false, 2))
    }

    @Test fun moviesAndSeriesMixByWhenTheyWereWatched() {
        val movies = listOf(Movie("1", "Old", watched = 5), Movie("2", "Never"), Movie("3", "New", watched = 9))
        val series = listOf(Series("1", "Middle", watched = 7), Series("4", "Unseen"))
        assertEquals(listOf("New", "Middle", "Old"), continueWatching(movies, series).map { it.title })
    }

    @Test fun aTitlePutAwayLeavesContinueWatchingAndCanReturnToItsPlace() {
        val library = Library(movies = listOf(Movie("1", "Old", watched = 5, position = 90), Movie("3", "New", watched = 9)))
        val shows = SeriesLibrary(series = listOf(Series("1", "Middle", watched = 7)))
        fun row(l: Library, s: SeriesLibrary) = continueWatching(l.movies, s.series).map { it.title }
        assertEquals(listOf("New", "Middle"), row(library.withWatched("1", 0), shows))
        assertEquals(90, library.withWatched("1", 0).movies.first().position)
        assertEquals(listOf("New", "Old"), row(library, shows.withWatched("1", 0)))
        assertEquals(library, library.withWatched("1", 0).withWatched("1", 5))
    }

    @Test fun watchlistMixesMoviesAndSeriesLatestFirst() {
        val movies = listOf(Movie("1", "First", listed = 5), Movie("2", "Not listed"), Movie("3", "Last", listed = 9))
        val series = listOf(Series("1", "Middle", listed = 7), Series("4", "Not listed"))
        assertEquals(listOf("Last", "Middle", "First"), watchlist(movies, series).map { it.title })
    }

    @Test fun channelGridOpensOneLineAboveTheChannel() {
        assertEquals(0, gridStart(3, 0, 40, 4))        // no headings
        assertEquals(3, gridStart(5, 0, 40, 4))
        assertEquals(0, gridStart(2, 6, 40, 4))        // the heading, then the first line
        assertEquals(4, gridStart(5, 6, 40, 4))
        assertEquals(7, gridStart(8, 6, 40, 4))        // the second heading
        assertEquals(11, gridStart(10, 6, 40, 4))
        assertEquals(3, gridStart(5, 40, 40, 4))       // all are favorites
    }
}
