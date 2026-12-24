package io.github.pete_builds.vcrx.tv.music

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When audio plays and nobody has pressed a key for a while, the page gives way
 * to black so it does not mark the panel. Pure, so it is unit tested.
 */
class DarkScreen {
    private val state = MutableStateFlow(false)
    val dark: StateFlow<Boolean> = state.asStateFlow()

    private var lastKeyAt: Long? = null
    private var silentSince: Long? = null
    private var waking: Int? = null

    /**
     * A key press or release; true when it is taken. The first key on the dark
     * screen only brings the page back, its release included. Volume and media
     * keys pass through and leave the screen as it is.
     */
    fun key(code: Int, down: Boolean, now: Long): Boolean {
        if (code == waking) {
            if (!down) waking = null
            return true
        }
        lastKeyAt = now
        if (!state.value || code in PASS) return false
        state.value = false
        if (down) waking = code
        return true
    }

    /**
     * Asked every second. A pause shorter than [GRACE_MS] is the gap between two
     * tracks; a longer one brings the page back and lets the TV sleep.
     */
    fun tick(playing: Boolean, now: Long) {
        val since = lastKeyAt ?: now.also { lastKeyAt = it }
        if (!playing) {
            val silent = silentSince ?: now.also { silentSince = it }
            if (now - silent >= GRACE_MS) wake(now)
            return
        }
        silentSince = null
        if (now - since >= IDLE_MS) state.value = true
    }

    fun wake(now: Long) {
        lastKeyAt = now
        state.value = false
    }

    companion object {
        const val IDLE_MS = 5 * 60_000L
        const val GRACE_MS = 5_000L

        private val PASS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND,
        )
    }
}

/** What a remote's media key asks of the audio player. */
enum class AudioKey {
    TOGGLE, PLAY, PAUSE, NEXT, PREVIOUS, FORWARD, BACK;

    companion object {
        fun of(code: Int): AudioKey? = when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> TOGGLE
            KeyEvent.KEYCODE_MEDIA_PLAY -> PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE -> PAUSE
            KeyEvent.KEYCODE_MEDIA_NEXT -> NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PREVIOUS
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> FORWARD
            KeyEvent.KEYCODE_MEDIA_REWIND -> BACK
            else -> null
        }
    }
}
