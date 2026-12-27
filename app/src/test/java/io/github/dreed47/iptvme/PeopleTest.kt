package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeopleTest {
    private val people = parsePeople(
        """{"people":[{"id":1,"name":"Ann","kids":false},{"id":2,"name":"Bo","kids":false,"picture":null},{"id":3,"name":"Kids","kids":true,"picture":"/static/characters/owl.png?v=1"}],"pin":true}""",
    )

    @Test fun readsPeople() {
        assertEquals(Person("3", "Kids", true, "/static/characters/owl.png?v=1"), people.find("3"))
        assertEquals(null, people.find("1")?.picture)     // from an older settings server
        assertEquals(null, people.find("2")?.picture)
        assertEquals(null, people.find("9"))
        assertEquals(null, people.find(null))
    }

    @Test fun onlyAGrownUpAfterTheKidsNeedsThePin() {
        val (ann, _, kids) = people.all
        assertTrue(people.needsPin(ann, locked = true))
        assertFalse(people.needsPin(ann, locked = false))
        assertFalse(people.needsPin(kids, locked = true))
        assertFalse(people.copy(pin = false).needsPin(ann, locked = true))
    }

    @Test fun eachRequestSaysWho() {
        assertEquals("/api/config?person=3", withPerson("/api/config", "3"))
        assertEquals("/api/search?q=a&person=3", withPerson("/api/search?q=a", "3"))
        assertEquals("/api/people", withPerson("/api/people", null))
    }

    @Test fun kidsChannelFromOutsideTheLineup() {
        val c = parseConfig(
            """{"manager_url":"http://tv","settings":{"kids_youtube":true},"channels":[
              {"number":"","key":"feed:7","path":"/api/tv/channels/7/stream","name":"US: Cartoons","preset":null,"image":null,"favorite":true},
              {"number":"12","name":"News","preset":null,"image":null}]}""",
        )
        assertTrue(c.settings.kidsYouTube)
        assertEquals("feed:7", c.channels[0].key)
        assertEquals("Cartoons", c.channels[0].label)
        assertEquals("http://tv/api/tv/channels/7/stream?cushion=3", c.channels[0].url(c.managerUrl, 3))
        assertEquals("12", c.channels[1].key)
        assertEquals("12  News", c.channels[1].label)
        assertEquals("http://tv/auto/v12?cushion=3", c.channels[1].url(c.managerUrl, 3))
    }
}
