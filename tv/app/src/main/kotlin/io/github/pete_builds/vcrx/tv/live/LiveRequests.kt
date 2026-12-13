package io.github.pete_builds.vcrx.tv.live

import io.github.pete_builds.vcrx.tv.net.LiveWatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * The live player's watch and leave requests, sent one at a time in the
 * order they were asked for. The server counts this TV as one viewer however
 * many channels it has on screen, so a leave that reached it after a later
 * watch of the same channel would stop the picture just started. Leaves are
 * fire and forget, and still sent after the screen has gone.
 */
internal class LiveRequests(
    scope: CoroutineScope,
    private val watchCall: suspend (channelId: Long) -> LiveWatch,
    private val leaveCall: suspend (channelId: Long, run: String) -> Unit,
) {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (request in queue) request()
        }
    }

    /** Starts or joins the channel's pull, after every request asked for before it. */
    suspend fun watch(channelId: Long): LiveWatch {
        val answer = CompletableDeferred<LiveWatch>()
        queue.trySend { answer.completeWith(runCatching { watchCall(channelId) }) }
        return answer.await()
    }

    /** Gives the pull back, after every request asked for before it. */
    fun leave(channelId: Long, run: String) {
        queue.trySend { runCatching { leaveCall(channelId, run) } }
    }

    /** No more requests; those already asked for are still sent. */
    fun close() {
        queue.close()
    }
}
