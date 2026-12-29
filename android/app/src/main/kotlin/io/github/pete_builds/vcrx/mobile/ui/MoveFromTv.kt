package io.github.pete_builds.vcrx.mobile.ui

import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteDevice
import io.github.pete_builds.vcrx.remote.RemotePlayback
import kotlinx.coroutines.CoroutineScope

/**
 * Moves what a TV plays to another TV or to this phone, one at a time: two moves
 * of the same title at once would leave it playing twice. The app keeps one of
 * these in [app], because the server finishes a move also when the remote has
 * left the screen.
 */
class MoveFromTv(private val controller: RemoteController, private val app: CoroutineScope, private val say: (String?) -> Unit) {
    private val moving = OneAtATime(say)

    /** One is under way. */
    val busy: Boolean get() = moving.busy

    fun toTv(from: RemoteDevice, playbackId: String, to: RemoteDevice, onMoved: () -> Unit) = moving.start(app) {
        say("Starting on ${to.name}")
        say(moved(from.name, to.name, controller.transfer(from.id, playbackId, to.id)))
        onMoved()
    }

    /**
     * [play] gets the playback as the server has it now, and its place. What is on
     * screen may be old: the connection may have been gone for a while. Leaving the
     * screen, which ends [screen], calls it off.
     */
    fun toPhone(screen: CoroutineScope, from: RemoteDevice, playbackId: String, play: (RemotePlayback, Long) -> Unit) = moving.start(screen) {
        val playback = controller.refresh().firstOrNull { it.id == from.id }?.takeIf { it.movable }?.playback
        if (playback?.id == playbackId) {
            play(playback, controller.positionOf(playback) ?: 0L)
        } else {
            say("${from.name} no longer plays this, or it is off. Nothing was moved.")
        }
    }
}

/** What to say after a move: the first TV may play on when it has not said that it [stopped]. */
internal fun moved(from: String, to: String, stopped: Boolean) = if (stopped) "Playing on $to" else "Playing on $to. $from may still be playing."
