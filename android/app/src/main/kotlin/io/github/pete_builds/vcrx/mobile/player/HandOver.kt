package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * A title that moves here from the TV [tv]. The TV stops once the title plays
 * here. Leaving before that leaves the TV playing. The stop is sent in [scope],
 * which outlives the player. [ended] runs once: the TV was told, or is left alone.
 */
class HandOver(
    private val controller: RemoteController,
    private val scope: CoroutineScope,
    private val tv: Long,
    private val playbackId: String,
    private val say: (String?) -> Unit,
    private val ended: (HandOver) -> Unit = {},
) {
    private var over = false

    /** The player is closing. It can still start to play until it is gone. */
    fun left() {
        if (over) return
        over = true
        ended(this)
    }

    fun plays() {
        if (over) return
        over = true
        scope.launch {
            try {
                // The time is asked for first: a slow answer to that must not make the stop too old to send.
                controller.refresh()
                controller.send(tv, RemoteCommand(RemoteType.STOP, playbackId = playbackId))
            } catch (e: ApiException) {
                // A TV the server cannot reach may be playing on: only this answer says that it is over there.
                if (e is ApiException.Http && e.code == "playback_ended") return@launch
                say("The TV could not be stopped. It may still be playing.")
            }
        }.invokeOnCompletion { ended(this) }
    }
}
