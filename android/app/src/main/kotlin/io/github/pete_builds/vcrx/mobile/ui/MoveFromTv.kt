package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.mobile.player.HandOver
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteDevice
import io.github.pete_builds.vcrx.remote.RemotePlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * Moves what a TV plays to another TV or to this phone, one at a time: two moves
 * of the same title at once would leave it playing twice. The app keeps one of
 * these in [app], because the server finishes a move also when the remote has
 * left the screen.
 */
class MoveFromTv(private val controller: RemoteController, private val app: CoroutineScope, private val say: (String?) -> Unit) {
    private val moving = OneAtATime(say)

    /** What holds the next move back while a title is on its way to this phone: the TV plays on until it plays here. */
    private var arriving by mutableStateOf<Any?>(null)

    /** One is under way. */
    val busy: Boolean get() = moving.busy || arriving != null

    fun toTv(from: RemoteDevice, playbackId: String, to: RemoteDevice, onMoved: () -> Unit) = start(app) {
        say("Starting on ${to.name}")
        controller.refresh() // for the server's time: the last move may be long ago, or on another server
        say(moved(from.name, to.name, controller.transfer(from.id, playbackId, to.id)))
        onMoved()
    }

    /**
     * [play] gets the playback as the server has it now, and its place. What is on
     * screen may be old: the connection may have been gone for a while. Leaving the
     * page, which ends [page], calls it off.
     */
    fun toPhone(page: CoroutineScope, from: RemoteDevice, playbackId: String, play: (RemotePlayback, Long) -> Unit) = start(page) {
        val playback = controller.refresh().firstOrNull { it.id == from.id }?.takeIf { it.movable }?.playback
        page.ensureActive()
        if (playback?.id == playbackId) {
            val opening = Any()
            arriving = opening
            app.launch {
                delay(OPENS_MS)
                over(opening) // the player never opened
            }
            play(playback, controller.positionOf(playback) ?: 0L)
        } else {
            say("${from.name} no longer plays this, or it is off. Nothing was moved.")
        }
    }

    /** The player here has opened for the playback on [tv]. The next move waits until this one is over. */
    fun phoneOpens(tv: Long, playbackId: String) = HandOver(controller, app, tv, playbackId, say, ended = ::over).also { arriving = it }

    private fun over(what: Any) {
        if (arriving === what) arriving = null
    }

    private fun start(scope: CoroutineScope, run: suspend () -> Unit) {
        if (!busy) moving.start(scope, run)
    }

    private companion object {
        const val OPENS_MS = 10_000L
    }
}

/** What to say after a move: the first TV may play on when it has not said that it [stopped]. */
internal fun moved(from: String, to: String, stopped: Boolean) = if (stopped) "Playing on $to" else "Playing on $to. $from may still be playing."
