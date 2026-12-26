package io.github.dreed47.iptvme

import org.junit.Assert.assertEquals
import org.junit.Test

class NamesTest {
    @Test fun providerNoiseIsRemoved() {
        assertEquals("MOTORTREND HD", cleanName("US: MOTORTREND HD"))
        assertEquals("NATIONAL GEOGRAPHIC HD", cleanName("US: : NATIONAL GEOGRAPHIC HD"))
        assertEquals("FOX NEWS", cleanName("AT&T: FOX NEWS ᴿᴬᵂ"))
        assertEquals("STAR TREK: ENTERPRISE", cleanName("24/7: STAR TREK: ENTERPRISE"))
        assertEquals("24/7 WESTERN 1", cleanName("US: 24/7 WESTERN 1"))
        assertEquals("NFL REDZONE", cleanName("US: NFL REDZONE ᴴᴰ"))
    }
}
