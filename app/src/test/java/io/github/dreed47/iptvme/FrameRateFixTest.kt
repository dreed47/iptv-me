package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sequence headers taken from real channels. */
class FrameRateFixTest {
    private fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val broken = bytes("000000016764001eacd941f0beffc01700175a8300832000000300200057e401e2c5b2c0")
    private val film = bytes("000000016764001facb402802dfd602d4040405000003e90000bb800f1832a")
    private val plain = bytes("00000001674d002a93281687b7fe00020002810000030001000003003c8da0884658")

    @Test fun readsTheNonsenseRate() = assertEquals(90_000.0, claimedFrameRate(broken)!!, 0.001)

    @Test fun readsNormalRates() {
        assertEquals(24000 / 1001.0, claimedFrameRate(film)!!, 0.001)
        assertEquals(30.0, claimedFrameRate(plain)!!, 0.001)
    }

    @Test fun ignoresDamagedAndOtherUnits() {
        assertNull(claimedFrameRate(ByteArray(0)))
        assertNull(claimedFrameRate(ByteArray(8)))
        assertNull(claimedFrameRate(broken.copyOf(8)))
        assertNull(claimedFrameRate(bytes("0000000168ee3cb0")))
    }
}
