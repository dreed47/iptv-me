package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveTvTest {
    private val iptv = """{"number":"9","name":"A"}"""
    private val antenna = """{"key":"ant:3","number":"3","name":"C","url":"http://tuner.example/3","network":null,"favorite":false}"""

    private fun config(antenna: String = "", iptv: String = "") =
        parseConfig("""{"manager_url":"http://tv.example:5102","settings":{},"channels":[$iptv],"antenna":[$antenna],"favorites":[]}""")

    @Test fun bothSourcesOpenOnTheOneChosenLast() {
        val both = config(antenna, iptv)
        assertEquals(listOf(Source.ANTENNA, Source.IPTV), both.sources)
        assertEquals(Source.ANTENNA, both.source(null))
        assertEquals(Source.IPTV, both.source(Source.IPTV))
        assertEquals(listOf("9"), both.channelsOf(Source.IPTV).map { it.key })
        assertEquals(listOf("ant:3"), both.channelsOf(Source.ANTENNA).map { it.key })
    }

    @Test fun oneSourceIsTheOnlyChoice() {
        assertEquals(listOf(Source.IPTV), config(iptv = iptv).sources)
        assertEquals(listOf(Source.ANTENNA), config(antenna = antenna).sources)
    }

    @Test fun aChosenSourceWithoutChannelsGivesWayToTheOther() {
        assertEquals(Source.IPTV, config(iptv = iptv).source(Source.ANTENNA))
        assertEquals(Source.ANTENNA, config(antenna = antenna).source(Source.IPTV))
    }

    @Test fun noChannelsAtAllHasNoSource() {
        assertEquals(null, config().source(null))
        assertEquals(null, config().source(Source.ANTENNA))
    }
}
