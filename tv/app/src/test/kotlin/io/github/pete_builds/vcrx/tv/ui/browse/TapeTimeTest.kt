package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.WatchState
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TapeTimeTest {
    private val minute = 60_000L
    private val film = Item(id = 1, kind = "movie", title = "Harbor Lights", runtimeMs = 100 * minute)
    private fun Item.at(ms: Long, played: Boolean = false, length: Long? = null) = copy(watch = WatchState(positionMs = ms, played = played, durationMs = length))

    @Test
    fun theCounterReadsAsAVcrs() {
        assertEquals("0:00:07", TapeTime.counter(7_999))
        assertEquals("0:42:10", TapeTime.counter(42 * minute + 10_000))
        assertEquals("11:05:00", TapeTime.counter(665 * minute))
    }

    @Test
    fun onlyAHalfWatchedFilmOrEpisodeHasStopped() {
        assertEquals(minute, TapeTime.stoppedAt(film.at(minute)))
        assertEquals(minute, TapeTime.stoppedAt(film.copy(kind = "episode").at(minute)))
        assertNull(TapeTime.stoppedAt(film))
        assertNull(TapeTime.stoppedAt(film.at(0)))
        assertNull(TapeTime.stoppedAt(film.at(minute, played = true)))
        assertNull(TapeTime.stoppedAt(film.copy(kind = "show").at(minute)))
    }

    @Test
    fun whatIsLeft() {
        assertEquals("42 min left", TapeTime.left(film.at(58 * minute)))
        // The file's own length wins over the listed one.
        assertEquals("1 h 2 min left", TapeTime.left(film.at(58 * minute, length = 120 * minute)))
        assertEquals("Ending", TapeTime.left(film.at(200 * minute)))
        assertNull(TapeTime.left(film))
        assertNull(TapeTime.left(film.copy(runtimeMs = null).at(minute)))
    }

    @Test
    fun whenItEnds() {
        val utc = ZoneId.of("UTC")
        val eight = 20 * 60 * minute
        assertEquals("Ends 9:40 PM", TapeTime.ends(film, eight, hours24 = false, utc))
        assertEquals("Ends 21:40", TapeTime.ends(film, eight, hours24 = true, utc))
        assertEquals("Ends 8:42 PM", TapeTime.ends(film.at(58 * minute), eight, hours24 = false, utc))
        // Settings, Playback, Always start over: Play begins at the beginning, and the card still says what is left.
        assertEquals("Ends 9:40 PM", TapeTime.ends(film.at(58 * minute), eight, hours24 = false, utc, startOver = true))
        // Watched to the end: it would start over.
        assertEquals("Ends 9:40 PM", TapeTime.ends(film.at(58 * minute, played = true), eight, hours24 = false, utc))
        assertNull(TapeTime.ends(film.copy(kind = "show"), eight, hours24 = false, utc))
        assertNull(TapeTime.ends(film.copy(runtimeMs = null), eight, hours24 = false, utc))
    }

    @Test
    fun thePlaceInARow() {
        assertEquals("03 / 20", TapeTime.place(2, 20))
        assertEquals("01 / 04", TapeTime.place(0, 4))
        assertEquals("100 / 120", TapeTime.place(99, 120))
        assertNull(TapeTime.place(-1, 20))
        assertNull(TapeTime.place(4, 4))
        assertNull("a row of one has no place to count", TapeTime.place(0, 1))
    }
}
