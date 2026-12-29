package io.github.pete_builds.vcrx.tv.player

import android.view.KeyEvent
import io.github.pete_builds.vcrx.net.Marker
import io.github.pete_builds.vcrx.player.SkipAction
import io.github.pete_builds.vcrx.player.SkipMarkers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each key of the TV remote does, with the controls hidden and with them up. */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteKeysTest {
    private val remote = FakeRemote()
    private val seeks = mutableListOf<Long>()
    private val controls = ControlsOverlay(TestScope(), 10_000, 30_000, { true }, { 100_000 }, { 600_000 }, { seeks += it })
    private val keys = RemoteKeys(remote, controls)
    private var exits = 0

    private fun down(key: Int, repeat: Int = 0) = keys.handle(key, KeyEvent.ACTION_DOWN, repeat) { exits++ }

    private fun up(key: Int) = keys.handle(key, KeyEvent.ACTION_UP, 0) { exits++ }

    private fun press(key: Int): Boolean = down(key).also { assertEquals(it, up(key)) }

    @Test
    fun okPlaysOrPausesOnceHoweverLongItIsHeld() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            remote.calls.clear()
            down(key)
            down(key, repeat = 1)
            assertTrue(up(key))
            assertEquals(listOf("toggle"), remote.calls)
        }
    }

    @Test
    fun okPressesTheSkipButtonWhileItShows() {
        val intro: SkipAction = SkipMarkers.actionAt(listOf(Marker("intro", 60_000, 95_000, 0.9, "detected")), 70_000, 600_000, false, "button")!!
        remote.skipAction = intro
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(listOf("marker Skip Intro"), remote.calls)
    }

    @Test
    fun leftAndRightChooseAPlaceAndSeekOnRelease() {
        down(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(130_000L, controls.scrubTargetMs)
        assertEquals(emptyList<Long>(), seeks)
        up(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_MEDIA_REWIND)
        assertEquals(listOf(130_000L, 90_000L), seeks)
    }

    @Test
    fun backCancelsASeekFirstAndThenLeaves() {
        down(KeyEvent.KEYCODE_DPAD_RIGHT)
        press(KeyEvent.KEYCODE_BACK)
        assertNull(controls.scrubTargetMs)
        assertEquals(0, exits)
        press(KeyEvent.KEYCODE_BACK)
        assertEquals(1, exits)
        assertEquals(emptyList<Long>(), seeks)
    }

    @Test
    fun withTheControlsUpOnlyBackAndMediaKeysAreTaken() {
        controls.showControls(ControlsFocus.Subtitles)
        assertFalse(press(KeyEvent.KEYCODE_DPAD_LEFT))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(emptyList<String>(), remote.calls)
        assertTrue(press(KeyEvent.KEYCODE_BACK))
        assertEquals(Overlay.Hidden, controls.overlay)
        assertEquals(0, exits)
    }

    @Test
    fun upOpensOnPlayAndDownOnSubtitles() {
        down(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals(Overlay.Controls to ControlsFocus.Play, controls.overlay to controls.focus)
        controls.hideControls()
        down(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(Overlay.Controls to ControlsFocus.Subtitles, controls.overlay to controls.focus)
    }

    @Test
    fun captionsToggleOnceAndNotBehindAnOpenMenu() {
        down(KeyEvent.KEYCODE_CAPTIONS)
        down(KeyEvent.KEYCODE_CAPTIONS, repeat = 1)
        controls.dialog = TrackKind.Subtitles
        assertTrue(press(KeyEvent.KEYCODE_MENU))
        assertEquals(listOf("subtitles"), remote.calls)
    }

    /** Before the film shows, and on the failure and Up next screens, the screen's own buttons take the keys. */
    @Test
    fun outsideTheFilmOnlyMediaKeysAreTaken() {
        remote.phase = Phase.Starting
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(press(KeyEvent.KEYCODE_BACK))
        assertFalse(press(KeyEvent.KEYCODE_CAPTIONS))
        assertTrue(press(KeyEvent.KEYCODE_MEDIA_PLAY))
        assertTrue(press(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertTrue(press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(listOf("play", "pause", "toggle"), remote.calls)
        assertTrue(press(KeyEvent.KEYCODE_MEDIA_STOP))
        assertEquals(1, exits)
    }
}
