package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Test

class FinderTest {
    @Test fun `every address of the home network is asked once`() {
        val all = neighbors(listOf("192.168.1.20", "192.168.1.21"))
        assertEquals(254, all.size)
        assertEquals("192.168.1.1", all.first())
        assertEquals("192.168.1.254", all.last())
    }

    @Test fun `two networks are both searched and no network is none`() {
        assertEquals(508, neighbors(listOf("192.168.1.20", "10.0.0.5")).size)
        assertEquals(emptyList<String>(), neighbors(emptyList()))
    }

    @Test fun `only servers that answer are listed, in order`() {
        val there = setOf("192.168.1.9", "192.168.1.40")
        val found = findServers(neighbors(listOf("192.168.1.20"))) { host -> if (host in there) Found("http://$host:5110", emptyList()) else null }
        assertEquals(listOf("http://192.168.1.9:5110", "http://192.168.1.40:5110"), found.map { it.address })
    }

    @Test fun `a server is named by its address and its profiles`() {
        assertEquals("192.168.1.20: Ann, Kids", Found("http://192.168.1.20:5110", listOf("Ann", "Kids")).label)
        assertEquals("192.168.1.20", Found("http://192.168.1.20:5110", emptyList()).label)
    }
}
