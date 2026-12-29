package io.github.pete_builds.vcrx.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NextEpisodeTest {
    @Test
    fun theCountdownIsTheSettingOrNoneWhenAutoPlayIsOff() {
        assertEquals(10, NextEpisode.countdownSeconds(NextEpisode.AUTO_PLAY, NextEpisode.COUNTDOWN))
        for (s in NextEpisode.COUNTDOWN_SECONDS) {
            assertEquals(s, NextEpisode.countdownSeconds(true, s))
            assertNull(NextEpisode.countdownSeconds(false, s))
        }
        // A stored value from outside the offered range is kept sensible.
        assertEquals(3, NextEpisode.countdownSeconds(true, 0))
        assertEquals(60, NextEpisode.countdownSeconds(true, 9_000))
    }
}
