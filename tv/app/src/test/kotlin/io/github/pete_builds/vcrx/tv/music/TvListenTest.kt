package io.github.pete_builds.vcrx.tv.music

import io.github.pete_builds.vcrx.net.PlaybackEvent
import org.junit.Assert.assertEquals
import org.junit.Test

class TvListenTest {
    /** The player is on the next track by then, so its own length is not this one's. */
    @Test
    fun aTrackLeftBehindStopsWithItsOwnLength() {
        val listen = TvListen("t3", 3, durationMs = 180_000)
        assertEquals(PlaybackEvent("stop", 20_000, durationMs = 180_000), listen.stop(20_000))
        assertEquals(PlaybackEvent("stop", 20_000, durationMs = 180_400), listen.stop(20_000, measuredMs = 180_400))
        assertEquals(PlaybackEvent("stop", 20_000), TvListen("t4", 4, durationMs = null).stop(20_000))
    }

    @Test
    fun aConvertedBookFileStopsAtItsPlaceInTheFile() {
        assertEquals(PlaybackEvent("stop", 605_000, durationMs = 900_000), TvListen("f7", 7, 900_000, startMs = 600_000).stop(5_000))
    }
}
