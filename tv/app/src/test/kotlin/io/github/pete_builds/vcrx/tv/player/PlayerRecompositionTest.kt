package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import io.github.pete_builds.vcrx.compose.CompositionCounter
import java.io.File
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** While a film plays its clock moves twice a second: only the progress line and its times are drawn again. */
class PlayerRecompositionTest {
    private class Film : PlaybackRemote by FakeRemote() {
        override var positionMs by mutableStateOf(60_000L)
        override var isPlaying by mutableStateOf(true)
        override fun trackOptions(kind: TrackKind) = List(5) { TrackOption("Track ${it + 1}", selected = it == 0, supported = true) {} }
    }

    private val film = Film()
    private val bars = ControlsOverlay(TestScope(), 10_000, 30_000, { true }, { film.positionMs }, { film.durationMs }, {})

    /** The runs of the bar, its clock and its buttons, in that order. */
    private fun CompositionCounter.drawn(change: () -> Unit): List<Int> =
        during(change).let { runs -> listOf("BottomBar", "Clock", "BrandButton").map { runs[it] ?: 0 } }

    private fun onTheBar(test: CompositionCounter.() -> Unit) = CompositionCounter.of({ BottomBar(film, bars, 10_000, 30_000, { "" }) }, test)

    @Test
    fun theClockRedrawsItselfAlone() {
        bars.showControls()
        onTheBar {
            assertEquals(listOf(0, 1, 0), drawn { film.positionMs += 500 })
            assertEquals(listOf(0, 1, 0), drawn { film.positionMs += 500 })
        }
    }

    @Test
    fun theClockRedrawsItselfAloneWithNoButtonsShown() {
        bars.showInfo()
        onTheBar { assertEquals(listOf(0, 1, 0), drawn { film.positionMs += 500 }) }
    }

    /** The control: a change the bar does show is counted, so zeros above are not a counter that counts nothing. */
    @Test
    fun aPauseRedrawsThePlayButton() {
        bars.showControls()
        onTheBar { assertEquals(listOf(1, 0, 1), drawn { film.isPlaying = false }) }
    }

    @Test
    fun theClockLeavesTheOpenTrackListAlone() {
        val focus = FocusRequester()
        CompositionCounter.of({ TrackRows(film, bars, TrackKind.Subtitles, focus, { false }) }) {
            assertEquals(emptyMap<String, Int>(), during { film.positionMs += 500 })
        }
    }

    /**
     * A pause while the film waits for data moves neither the clock nor [PlaybackRemote.isPlaying].
     * Read from the source, as the status needs the real controller.
     */
    @Test
    fun theStatusReadsNothingFromThePlayerItself() {
        val body = File("src/main/kotlin/io/github/pete_builds/vcrx/tv/player/PlayerScreen.kt").readText()
            .substringAfter("private fun status(", "").substringBefore("\n}\n")
        assertTrue("the status is not in the player", "controller.paused" in body)
        assertFalse("the player's own values are not state", "controller.player" in body)
    }
}
