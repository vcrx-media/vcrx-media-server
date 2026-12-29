package io.github.pete_builds.vcrx.mobile.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ScrubTest {
    private val scrub = Scrub()

    @Test
    fun itGoesWhereTheFingerLetsGo() {
        assertNull(scrub.shown("p1"))
        scrub.move("p1", 0.2f)
        scrub.move("p1", 0.4f)
        assertEquals(0.4f, scrub.shown("p1"))
        assertEquals(0.4f, scrub.release("p1"))
        assertNull(scrub.shown("p1"))
        scrub.move("p2", 0.1f)
        assertEquals(0.1f, scrub.release("p2"))
    }

    /** The finger stays down while the TV goes on to the next episode, and moves on after it. */
    @Test
    fun aDragForTheEpisodeBeforeIsDropped() {
        scrub.move("p1", 0.8f)
        assertNull("the next episode's bar is its own", scrub.shown("p2"))
        scrub.move("p2", 0.9f)
        assertNull(scrub.shown("p2"))
        assertNull(scrub.release("p2"))
        scrub.move("p2", 0.3f)
        assertEquals(0.3f, scrub.release("p2"))
    }

    @Test
    fun aMoveSaysWhenTheFirstTvMayStillPlay() {
        assertEquals("Playing on Attic TV", moved("Den TV", "Attic TV", stopped = true))
        assertEquals("Playing on Attic TV. Den TV did not stop.", moved("Den TV", "Attic TV", stopped = false))
    }
}
