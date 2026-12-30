package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId

class GuideTest {
    private val hour = 3600L
    private val base = 1_000 * hour
    private val now = base + 600                                    // ten past the hour
    private val shows = listOf(
        Show(base - hour, base + hour, "Movie"),
        Show(base + hour, base + hour + 900, "Short"),
        Show(base + 2 * hour, base + 5 * hour, "Game"),             // 45 minutes without listings before it
        Show(base + 5 * hour, base + 6 * hour, "News"),
    )

    private fun Spot.title(on: List<Show> = shows) = cell(on, now).show?.title

    @Test fun readsListings() {
        val g = parseGuide("""{"channels":{"ant:8.1":[{"start":10,"end":20,"title":"A","episode":"","about":"B"}]}}""")
        assertEquals(mapOf("ant:8.1" to listOf(Show(10, 20, "A", "", "B"))), g)
    }

    @Test fun saysNoGuideOnlyOnceThatIsKnown() {
        val c = Channel("", "Garden", "", key = "feed:7", tag = "US")
        assertEquals("US", c.underName(emptyMap()))                 // still on its way
        assertEquals("US · No guide", c.underName(mapOf("feed:7" to emptyList())))
        assertEquals("", Channel("9", "News", "").underName(mapOf("9" to emptyList())))
    }

    @Test fun findsNowAndNext() {
        fun titles(at: Long) = shows.nowAndNext(at).let { (a, b) -> a?.title to b?.title }
        assertEquals("Movie" to "Short", titles(now))
        assertEquals("Short" to "Game", titles(base + hour))
        assertEquals(null to "Game", titles(base + hour + 900))
        assertEquals("News" to null, titles(base + 5 * hour))
        assertEquals(null to null, emptyList<Show>().nowAndNext(now))
    }

    @Test fun cellsLeaveNoGaps() {
        val row = cells(shows, base, base + 3 * hour)
        assertEquals(listOf("Movie", "Short", null, "Game"), row.map { it.show?.title })
        assertEquals(base, row.first().start)
        assertEquals(base + 3 * hour, row.last().end)
        row.zipWithNext { a, b -> assertEquals(a.end, b.start) }
        assertEquals(listOf(Cell(base, base + hour, null)), cells(emptyList(), base, base + hour))
    }

    @Test fun rightAndLeftVisitEveryShow() {
        val path = generateSequence(Spot.start(0, now)) { s -> s.right(shows, now).takeIf { it != s } }.toList()
        assertEquals(listOf("Movie", "Short", null, "Game", "News", null), path.map { it.title() })
        val back = generateSequence(path.last()) { s -> s.left(shows, now).takeIf { it != s } }.toList()
        assertEquals(path.map { it.title() }.reversed(), back.map { it.title() })
        assertEquals(now, back.last().at)
        assertEquals(base, back.last().from)
        (path + back).forEach { assertEquals("$it is on screen", true, it.at in it.from until it.from + Spot.WINDOW) }
    }

    @Test fun theGuideMovesOnWithTheClock() {
        val later = base + 4 * hour + 60
        val s = Spot.start(3, now).onTime(later)
        assertEquals(Spot(3, later, base + 4 * hour), s)
        val ahead = Spot(3, base + 5 * hour, base + 4 * hour)
        assertEquals(ahead, ahead.onTime(now))
    }

    @Test fun clockUsesTheTvZone() {
        assertEquals("1:00 PM", clock(1_798_394_400, ZoneId.of("America/New_York")))
    }
}
