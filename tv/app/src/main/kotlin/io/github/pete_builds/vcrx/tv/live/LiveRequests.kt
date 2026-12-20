package io.github.pete_builds.vcrx.tv.live

import io.github.pete_builds.vcrx.tv.net.LiveWatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.launch

/**
 * The TV's live watch and leave requests, sent one at a time in the order
 * they were asked for, for the whole app. The server counts this TV as one
 * viewer however many channels it has on screen, so a leave that reached it
 * after a later watch of the same channel would stop the picture just
 * started; one queue for every player screen keeps that from happening, even
 * across leaving the player and coming straight back. Leaves are fire and
 * forget and are sent after the screen has gone.
 */
class LiveRequests(
    scope: CoroutineScope,
    private val watchCall: suspend (channelId: Long, small: Boolean) -> LiveWatch,
    private val leaveCall: suspend (channelId: Long, run: String) -> Unit,
) {
    private val queue = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (request in queue) request()
        }
    }

    /** One watch on its way to the server. */
    inner class Ticket internal constructor(private val channelId: Long, private val small: Boolean) {
        internal val answer = CompletableDeferred<LiveWatch>()
        private val state = AtomicInteger(WAITING)
        private val dropped = AtomicBoolean(false)

        /** Given back with [drop]: its answer, if one comes, is not to be played. */
        val isDropped: Boolean get() = dropped.get()

        /** The playlist to play, once the server has answered; throws what the server refused with. */
        suspend fun await(): LiveWatch = answer.await()

        /**
         * Gives this watch's pull back. One not sent yet is never sent; one
         * already sent is left after its answer, before anything asked for later.
         * Nothing to give back if it failed. A second drop does nothing.
         */
        fun drop() {
            if (!dropped.compareAndSet(false, true)) return
            if (state.compareAndSet(WAITING, DROPPED)) {
                answer.completeExceptionally(IllegalStateException("dropped before it was sent"))
                return
            }
            queue.trySend { runCatching { leaveCall(channelId, answer.await().run) } }
        }

        internal suspend fun send() {
            if (!state.compareAndSet(WAITING, SENT)) return
            answer.completeWith(runCatching { watchCall(channelId, small) })
        }
    }

    /**
     * Starts or joins the channel's pull, after every request asked for before
     * it; [small] at split-screen size.
     */
    fun watch(channelId: Long, small: Boolean = false): Ticket {
        val ticket = Ticket(channelId, small)
        queue.trySend { ticket.send() }
        return ticket
    }

    /** Gives a pull back, after every request asked for before it. */
    fun leave(channelId: Long, run: String) {
        queue.trySend { runCatching { leaveCall(channelId, run) } }
    }

    private companion object {
        const val WAITING = 0
        const val SENT = 1
        const val DROPPED = 2
    }
}
