package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OnTvTest {
    private val channel = Channel("72", "Test Channel", "/auto/v72")

    @Test fun `a channel sends its key and name`() {
        val o = OnTv.live("Den", Playing.channel(channel)).json()
        assertEquals(listOf("Den", "live", "72", "Test Channel"), listOf("tv", "kind", "id", "title").map { o.getString(it) })
        assertFalse(o.has("season"))
    }

    @Test fun `live TV and games can pause`() {
        val game = Playing(listOf(Playing.Option(channel)), title = "Reds at Blues")
        for (p in listOf(Playing.channel(channel), game)) assertEquals(true, OnTv.live("Den", p).json().getBoolean("pauses"))
    }

    @Test fun `a game sends only its title`() {
        val o = OnTv.live("Den", Playing(listOf(Playing.Option(channel)), title = "Reds at Blues")).json()
        assertEquals(listOf("game", "", "Reds at Blues"), listOf("kind", "id", "title").map { o.getString(it) })
    }

    @Test fun `a long name fits what the server accepts`() {
        val o = OnTv("x".repeat(99), "movie", "y".repeat(999)).json()
        assertEquals(listOf(60, 300), listOf("tv", "title").map { o.getString(it).length })
    }
}
