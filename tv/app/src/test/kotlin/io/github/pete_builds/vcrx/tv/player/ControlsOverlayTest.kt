package io.github.pete_builds.vcrx.tv.player

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** When the bars over the picture come and go. */
@OptIn(ExperimentalCoroutinesApi::class)
class ControlsOverlayTest {
    private var playing = true
    private var at = 100_000L
    private val seeks = mutableListOf<Long>()

    private fun TestScope.overlay() = ControlsOverlay(this, 10_000, 30_000, { playing }, { at }, { 600_000 }, { seeks += it })

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun theBarLeavesAfterThreeSecondsAndTheControlsAfterSix() = runTest {
        val o = overlay()
        o.showInfo()
        pass(2_999)
        assertEquals(Overlay.Info, o.overlay)
        pass(1)
        assertEquals(Overlay.Hidden, o.overlay)
        o.showControls()
        pass(5_000)
        o.touch()
        pass(5_999)
        assertEquals(Overlay.Controls, o.overlay)
        pass(1)
        assertEquals(Overlay.Hidden, o.overlay)
    }

    @Test
    fun aPauseKeepsTheBarUntilTheFilmMovesAgain() = runTest {
        val o = overlay()
        playing = false
        o.showInfo(persist = true)
        pass(60_000)
        assertEquals(Overlay.Info, o.overlay)
        o.showControls()
        pass(6_000)
        assertEquals(Overlay.Info, o.overlay)
        playing = true
        o.onPlaying()
        pass(3_000)
        assertEquals(Overlay.Hidden, o.overlay)
    }

    @Test
    fun anOpenMenuKeepsTheControls() = runTest {
        val o = overlay()
        o.showControls()
        o.dialog = TrackKind.Audio
        pass(60_000)
        assertEquals(Overlay.Controls, o.overlay)
    }

    @Test
    fun theOpenSettingsMenuKeepsTheControlsToo() = runTest {
        val o = overlay()
        o.showControls()
        o.openMenu(MenuPage.Speed)
        pass(60_000)
        assertEquals(Overlay.Controls, o.overlay)
        o.scrub(1, 0)
        o.filmLeft()
        assertFalse(o.listOpen)
        o.commitScrub()
        assertEquals("a key let go after the film started over", emptyList<Long>(), seeks)
        o.openMenu(null)
        pass(6_000)
        assertEquals(Overlay.Hidden, o.overlay)
    }

    @Test
    fun aHeldKeyMovesFasterAndOnlyTheReleaseSeeks() = runTest {
        val o = overlay()
        o.scrub(1, 0)
        o.scrub(1, 60)
        assertEquals(190_000L, o.scrubTargetMs)
        pass(60_000)
        assertEquals(Overlay.Info, o.overlay)
        assertEquals(emptyList<Long>(), seeks)
        o.commitScrub()
        o.commitScrub()
        assertEquals(listOf(190_000L), seeks)
        assertNull(o.scrubTargetMs)
    }

    @Test
    fun aSeekStaysInsideTheFilm() = runTest {
        val o = overlay()
        at = 4_000
        o.scrub(-1, 0)
        assertEquals(0L, o.scrubTargetMs)
        o.cancelScrub()
        at = 590_000
        o.scrub(1, 0)
        assertEquals(599_000L, o.scrubTargetMs)
    }
}
