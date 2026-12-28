package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastTest {
    private val actor = """{"id":"7","name":"Ann Lee","photo":null,"age":44,"born":"1982","died":"","credit":"From TMDB","groups":[
        {"name":"Best known for","titles":[
            {"kind":"movie","id":"12","title":"Big Film","year":"2001","character":"Queen","listed":0,"picked":false},
            {"kind":"series","id":"12","title":"Big Show","year":"2010","character":"Doctor"},
            {"kind":"movie","id":"","title":"Lost Film","year":"1999","character":""}]},
        {"name":"More roles","titles":[]}]}"""

    @Test fun `an address names the title and the episode`() {
        assertEquals("/api/cast/movie/12", castOf(Movie("12", "Big Film")).path)
        assertEquals("/api/cast/series/5?season=2&episode=3", CastOf(true, "5", "Big Show", 2, 3).path)
        val show = Show(1000, 2800, "Big Show")
        assertEquals("/api/cast/live?channel=ant%3A8.1&start=1000", castOf(Channel("8.1", "Eight", "/auto/v8.1", null, "ant:8.1"), show).path)
        assertFalse(castOf(Channel("72", "Test", "/auto/v72"), show) == castOf(Channel("72", "Test", "/auto/v72"), show.copy(start = 2800)))
    }

    @Test fun `the cast comes in groups and empty ones are left out`() {
        val cast = parseCast("""{"groups":[{"name":"Cast","people":[{"id":"7","name":"Ann Lee","photo":"http://p.test/a.jpg","character":"Queen"},
            {"id":"8","name":"Bo","photo":null,"character":""}]},{"name":"More cast","people":[]}],"credit":"From TMDB"}""")
        assertEquals(listOf("Cast"), cast.groups.map { it.name })
        assertEquals(Face("8", "Bo", null, ""), cast.groups[0].faces[1])
        assertEquals("From TMDB", cast.credit)
    }

    @Test fun `a person has roles, and only some of them can be opened`() {
        val a = parseActor(actor)
        assertEquals(1, a.groups.size)
        val (film, show, lost) = a.groups[0].roles
        assertTrue(film.owned && show.owned && show.title is Series)
        assertFalse(lost.owned)
        assertEquals(3, listOf(film, show, lost).map { it.key }.distinct().size)
        assertEquals("Queen", film.character)
    }

    @Test fun `the age line`() {
        assertEquals("Age 44", parseActor(actor).facts)
        assertEquals("1931 – 2015, age 83", Actor("1", "x", age = 83, born = "1931", died = "2015").facts)
        assertEquals("", Actor("1", "x").facts)
    }

    @Test fun `a watchlist change shows on the person's page and on the opened title`() {
        val book = CastBook()
        book.actors["7"] = parseActor(actor)
        val film = book.actors["7"]!!.groups[0].roles[0].title
        book.opened(film)
        book.withListed(film, 99)
        assertEquals(listOf(99L, 0L, 0L), book.actors["7"]!!.groups[0].roles.map { it.title.listed })
        assertEquals(99L, book.titles.movie("12")!!.listed)
        assertNull(book.titles.movie("13"))
    }

    @Test fun `the page starts at the line of the last person`() {
        val page = listOf(Section("Cast", (1..14).chunked(PER_LINE)), Section("More", (15..30).chunked(PER_LINE)))
        assertEquals(0, page.startAt { it == 3 })
        assertEquals(2, page.startAt { it == 9 })
        assertEquals(4, page.startAt { it == 15 })
        assertEquals(0, page.startAt { it == 99 })
    }
}
