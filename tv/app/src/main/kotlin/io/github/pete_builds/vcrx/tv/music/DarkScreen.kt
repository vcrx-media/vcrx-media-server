package io.github.pete_builds.vcrx.tv.music

import android.view.KeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When audio plays and nobody has pressed a key for a while, the page gives way
 * to black so it does not mark the panel. A dialog or the keyboard over the page
 * does too: their keys come by [key] as well. Pure, so it is unit tested.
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
    fun key(code: Int, down: Boolean, repeat: Int, now: Long): Boolean {
        // A new press of the waking key: its release never came.
        if (code == waking && down && repeat == 0) waking = null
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
     * A key that the black window gets. That window stays a moment after the key
     * that ended the black, and a key in that moment is for nobody: the viewer
     * has not seen what it would act on. While it is dark, [through] has the key.
     */
    fun keyOnBlack(code: Int, down: Boolean, repeat: Int, now: Long, through: () -> Boolean): Boolean {
        if (state.value) return through()
        key(code, down, repeat, now)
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
    TOGGLE, PLAY, PAUSE, STOP, NEXT, PREVIOUS, FORWARD, BACK;

    /**
     * What to do when the player is [playWhenReady]: meant to play, whether it
     * sounds yet or is still buffering. Stop only pauses.
     */
    fun resolve(playWhenReady: Boolean): AudioKey = when (this) {
        TOGGLE -> if (playWhenReady) PAUSE else PLAY
        STOP -> PAUSE
        else -> this
    }

    companion object {
        /**
         * Who gets a key first. The page does, so a page with its own use for a
         * media key keeps it (the TV guide changes day with rewind and fast
         * forward) and the player has what is left. On the dark screen nobody
         * sees the page: a media key is for the player.
         */
        fun route(dark: Boolean, code: Int, page: () -> Boolean, audio: () -> Boolean): Boolean = when {
            of(code) == null -> page()
            dark -> audio() || page()
            else -> page() || audio()
        }

        fun of(code: Int): AudioKey? = when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> TOGGLE
            KeyEvent.KEYCODE_MEDIA_PLAY -> PLAY
            KeyEvent.KEYCODE_MEDIA_PAUSE -> PAUSE
            KeyEvent.KEYCODE_MEDIA_STOP -> STOP
            KeyEvent.KEYCODE_MEDIA_NEXT -> NEXT
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> PREVIOUS
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> FORWARD
            KeyEvent.KEYCODE_MEDIA_REWIND -> BACK
            else -> null
        }
    }
}
