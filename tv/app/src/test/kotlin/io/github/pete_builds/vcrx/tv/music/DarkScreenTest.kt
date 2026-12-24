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

    private fun press(code: Int, down: Boolean = true) = screen.key(code, down, now)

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
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER))
        assertTrue(press(KeyEvent.KEYCODE_DPAD_CENTER, down = false))
        assertFalse(press(KeyEvent.KEYCODE_DPAD_CENTER))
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
