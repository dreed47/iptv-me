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

    private fun keys(last: String?, c: Config = config, kept: Set<String> = emptySet()) = homeChannels(c, last, kept).map { it.key }

    @Test fun lastChannelComesFirstAndOnlyOnce() {
        assertEquals(listOf("ant:3", "3"), keys(null))
        assertEquals(listOf("9", "ant:3", "3"), keys("9"))
        assertEquals(listOf("3", "ant:3"), keys("3"))
        assertEquals(listOf("ant:3", "3"), keys("gone"))
    }

    @Test fun removedFavoriteStaysUntilHomeCloses() {
        val less = config.withFavorite("3", false)
        assertEquals(listOf("ant:3"), keys(null, less))
        assertEquals(listOf("ant:3", "3"), keys(null, less, setOf("3")))
        assertEquals(config, less.withFavorite("3", true))
    }

    @Test fun moviesAndSeriesMixByWhenTheyWereWatched() {
        val movies = listOf(Movie("1", "Old", watched = 5), Movie("2", "Never"), Movie("3", "New", watched = 9))
        val series = listOf(Series("1", "Middle", watched = 7), Series("4", "Unseen"))
        assertEquals(listOf("New", "Middle", "Old"), continueWatching(movies, series).map { it.title })
    }
}
