package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A finger on the music slider, or on the phone remote's. The drag belongs to what
 * played when it began: once the next song or episode plays, the slider follows that
 * one, and letting go seeks nowhere.
 */
internal class SliderDrag {
    private class Held(val of: String, val at: Float)

    private var held by mutableStateOf<Held?>(null)

    /** Where the finger holds the slider of [playing], from 0 to 1; null when it does not. */
    fun at(playing: String): Float? = held?.takeIf { it.of == playing }?.at

    fun move(playing: String, to: Float) {
        // The same finger, still down in the next song: only a new touch counts there.
        if (held.let { it == null || it.of == playing }) held = Held(playing, to)
    }

    /** The finger lets go while [playing] plays: where to seek, or null. */
    fun end(playing: String?): Float? = playing?.let(::at).also { held = null }
}
