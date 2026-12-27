package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeTest {
    private val config = parseConfig(
        """{"manager_url":"http://tv.example:5102","settings":{},
        "channels":[{"number":"9","name":"A"},{"number":"3","name":"B","favorite":true}],
        "antenna":[{"key":"ant:3","number":"3","name":"C","url":"http://tuner.example/3","network":null,"favorite":true},
                   {"key":"ant:4","number":"4","name":"D","url":"http://tuner.example/4","network":null,"favorite":false}]}"""
    )

    private fun keys(last: String?, c: Config = config) = homeChannels(c, last).map { it.key }

    @Test fun lastChannelComesFirstAndOnlyOnce() {
        assertEquals(listOf("ant:3", "3"), keys(null))
        assertEquals(listOf("9", "ant:3", "3"), keys("9"))
        assertEquals(listOf("3", "ant:3"), keys("3"))
        assertEquals(listOf("ant:3", "3"), keys("gone"))
    }

    @Test fun removedFavoriteLeavesRightAway() {
        val less = config.withFavorite("3", false)
        assertEquals(listOf("ant:3"), keys(null, less))
        assertEquals(config, less.withFavorite("3", true))
    }

    @Test fun moviesAndSeriesMixByWhenTheyWereWatched() {
        val movies = listOf(Movie("1", "Old", watched = 5), Movie("2", "Never"), Movie("3", "New", watched = 9))
        val series = listOf(Series("1", "Middle", watched = 7), Series("4", "Unseen"))
        assertEquals(listOf("New", "Middle", "Old"), continueWatching(movies, series).map { it.title })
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
