package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput

/**
 * A finger on the music slider, or on the phone remote's. The drag belongs to what
 * played when it began: once the next song or episode plays, the slider follows that
 * one, and letting go seeks nowhere.
 */
internal class SliderDrag {
    private class Held(val of: String, val at: Float)

    private var held by mutableStateOf<Held?>(null)

    /** What played when the finger came down; null for a move without one. */
    private var touched: String? = null

    /** The finger comes down while [playing] plays. The slider says nothing before it moves. */
    fun touch(playing: String) {
        touched = playing
    }

    /** Where the finger holds the slider of [playing], from 0 to 1; null when it does not. */
    fun at(playing: String): Float? = held?.takeIf { it.of == playing }?.at

    fun move(playing: String, to: Float) {
        // The same finger, still down in the next song: only a new touch counts there.
        val of = held?.of ?: touched ?: playing
        if (held == null || of == playing) held = Held(of, to)
    }

    /** The finger lets go while [playing] plays: where to seek, or null. */
    fun end(playing: String?): Float? = playing?.let(::at).also {
        held = null
        touched = null
    }
}

/** Tells [drag] when a finger comes down on this slider, before the slider itself hears of it. */
internal fun Modifier.takes(drag: SliderDrag, playing: String) = pointerInput(drag, playing) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        drag.touch(playing)
    }
}
