package io.github.pete_builds.vcrx.tv.music

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DarkScreenTest {
    private val screen = DarkScreen()
    private var now = 1_000_000L

    private fun run(ms: Long, playing: Boolean = true) {
        val until = now + ms
        while (now < until) {
            now += 1_000
            screen.tick(playing, now)
        }
    }

    private fun press(code: Int, down: Boolean = true, repeat: Int = 0) = screen.key(code, down, repeat, now)

    private fun goDark() = run(DarkScreen.IDLE_MS + 2_000)

    @Test
    fun `dark after five quiet minutes of audio, not before`() {
        run(DarkScreen.IDLE_MS - 2_000)
        assertFalse(screen.dark.value)
        run(4_000)
        assertTrue(screen.dark.value)
    }

    @Test
    fun `a key starts the five minutes again`() {
        run(DarkScreen.IDLE_MS - 2_000)
        assertFalse(press(KeyEvent.KEYCODE_DPAD_DOWN))
        run(DarkScreen.IDLE_MS - 2_000)
        assertFalse(screen.dark.value)
    }

    @Test
    fun `nothing playing, never dark`() {
        run(DarkScreen.IDLE_MS * 3, playing = false)
        assertFalse(screen.dark.value)
    }

    @Test
    fun `the gap between two tracks changes nothing, a real pause lights the page`() {
        run(DarkScreen.IDLE_MS - 2_000)
        run(2_000, playing = false)
        run(4_000)
        assertTrue(screen.dark.value)
        run(DarkScreen.GRACE_MS - 2_000, playing = false)
        assertTrue(screen.dark.value)
        run(4_000, playing = false)
        assertFalse(screen.dark.value)
    }

    @Test
    fun `the first key only brings the page back, release included`() {
        goDark()
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(screen.dark.value)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 1))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER, down = false))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    /** The black window is still there for a moment after the key that ended the black. */
    @Test
    fun `a key that still lands on the black window does nothing behind it`() {
        val behind = mutableListOf<Int>()
        fun onBlack(code: Int, down: Boolean = true) =
            screen.keyOnBlack(code, down, 0, now) { press(code, down).also { taken -> if (!taken) behind += code } }
        goDark()
        assertFalse("volume goes on to the player", onBlack(KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals(listOf(KeyEvent.KEYCODE_VOLUME_UP), behind)
        assertTrue(onBlack(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(screen.dark.value)
        for (code in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)) assertTrue(onBlack(code))
        assertTrue(onBlack(KeyEvent.KEYCODE_DPAD_CENTER, down = false))
        assertEquals(listOf(KeyEvent.KEYCODE_VOLUME_UP), behind)
        // With the window gone the next press is the dialog's own.
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test
    fun `a waking key whose release never came does not eat the next press`() {
        goDark()
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test
    fun `a dialog or the keyboard left open goes dark as a page does, and the key only brings it back`() {
        run(DarkScreen.IDLE_MS - 2_000)
        assertFalse("dark too soon", screen.dark.value)
        run(4_000)
        assertTrue("a still dialog stays lit", screen.dark.value)
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertFalse(screen.dark.value)
        // Held down, it reaches the dialog itself once the black is gone.
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER, repeat = 5))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER, down = false))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
    }

    @Test
    fun `a dialog that opens on the dark screen is lit, and goes dark after its own five minutes`() {
        goDark()
        screen.wake(now)
        run(DarkScreen.IDLE_MS - 2_000)
        assertFalse(screen.dark.value)
        run(4_000)
        assertTrue(screen.dark.value)
    }

    @Test
    fun `pause pauses a player that is still buffering, stop only pauses`() {
        assertEquals(AudioKey.PAUSE, AudioKey.TOGGLE.resolve(playWhenReady = true))
        assertEquals(AudioKey.PLAY, AudioKey.TOGGLE.resolve(playWhenReady = false))
        assertEquals(AudioKey.PAUSE, AudioKey.PAUSE.resolve(playWhenReady = true))
        assertEquals(AudioKey.PAUSE, AudioKey.of(KeyEvent.KEYCODE_MEDIA_STOP)?.resolve(playWhenReady = true))
        assertEquals(AudioKey.PAUSE, AudioKey.STOP.resolve(playWhenReady = false))
        assertEquals(AudioKey.NEXT, AudioKey.NEXT.resolve(playWhenReady = true))
    }

    /** Who was asked, in order, when the page does or does not take the key. */
    private fun asked(dark: Boolean, code: Int, pageTakes: Boolean): List<String> {
        val who = mutableListOf<String>()
        AudioKey.route(dark, code, page = { who += "page"; pageTakes }, audio = { who += "audio"; true })
        return who
    }

    @Test
    fun `a page that uses a media key keeps it, the dark screen gives it to the player`() {
        val forward = KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
        assertEquals(listOf("page"), asked(dark = false, forward, pageTakes = true))
        assertEquals(listOf("page", "audio"), asked(dark = false, forward, pageTakes = false))
        assertEquals(listOf("audio"), asked(dark = true, forward, pageTakes = true))
        assertEquals(listOf("page"), asked(dark = false, KeyEvent.KEYCODE_DPAD_UP, pageTakes = false))
    }

    @Test
    fun `volume and media keys pass and leave it dark`() {
        goDark()
        for (code in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT)) {
            assertFalse(press(code))
            assertTrue(screen.dark.value)
        }
    }

    @Test
    fun `media keys ask the player, others do not`() {
        assertEquals(AudioKey.TOGGLE, AudioKey.of(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(AudioKey.PAUSE, AudioKey.of(KeyEvent.KEYCODE_MEDIA_PAUSE))
        assertEquals(AudioKey.PREVIOUS, AudioKey.of(KeyEvent.KEYCODE_MEDIA_PREVIOUS))
        assertNull(AudioKey.of(KeyEvent.KEYCODE_VOLUME_UP))
        assertNull(AudioKey.of(KeyEvent.KEYCODE_DPAD_CENTER))
    }
}
