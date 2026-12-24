package io.github.pete_builds.vcrx.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpNextTextTest {
    @Test
    fun aDescriptionIsOneRunOfText() {
        assertEquals("A storm cuts the power. Nobody sleeps.", UpNextText.description("  A storm cuts the power.\n\nNobody   sleeps.\n"))
        assertEquals("", UpNextText.description(null))
        assertEquals("", UpNextText.description(" \n "))
    }

    @Test
    fun theBarIsFullAsTheNextEpisodeStarts() {
        assertEquals(0.1f, UpNextText.filled(10, 10)!!, 1e-6f)
        assertEquals(0.5f, UpNextText.filled(6, 10)!!, 1e-6f)
        assertEquals(1f, UpNextText.filled(1, 10)!!, 0f)
    }

    @Test
    fun noCountdownNoBar() {
        assertNull(UpNextText.filled(null, null))
        assertNull(UpNextText.filled(5, 0))
    }
}
