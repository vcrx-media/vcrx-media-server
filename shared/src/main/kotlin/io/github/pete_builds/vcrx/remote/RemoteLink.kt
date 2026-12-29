package io.github.pete_builds.vcrx.remote

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ServerEvent
import kotlin.random.Random
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException

/**
 * The server's clock, which expiry times and positions go by, from the time each
 * event carries. An event that was held up on its way carries an old time, so
 * within one connection the clock is only ever moved forward: moved back, it
 * would make an old press held up with that event look new. [clock] must count
 * through sleep and never jump, as the time of day does when a device corrects it.
 */
internal class ServerClock(private val clock: () -> Long) {
    private var offset = 0L
    private var fresh = true

    /** False until the server has told the time once. Before that [now] means nothing. */
    @get:Synchronized
    var known = false
        private set

    @Synchronized
    fun heard(serverNow: Long) {
        val said = serverNow - clock()
        offset = if (fresh) said else maxOf(offset, said)
        fresh = false
        known = true
    }

    /** The connection is over. The next one may be to a server whose clock was set. */
    @Synchronized
    fun lost() {
        fresh = true
    }

    fun now(): Long = at(clock())

    /** The server's time at [local] on this device's clock. */
    @Synchronized
    fun at(local: Long): Long = local + offset
}

/**
 * Holds one of the server's event streams open: when it ends or fails it is opened
 * again after 1 s, then 2, 4 and so on up to 30 s, each with up to half as much
 * again so a household does not return all at once after a restart. A sign-in that
 * is over, and a server without the remote, are final.
 */
internal class RemoteLink(
    private val open: () -> Flow<ServerEvent>,
    private val onLive: (Boolean) -> Unit,
    private val random: Random = Random.Default,
) {
    private val hurry = Channel<Unit>(Channel.CONFLATED)
    private val turn = Mutex()

    @Volatile
    private var stream: Job? = null

    /** The network is back or the app is in front: try now rather than at the next turn. */
    fun retryNow() {
        hurry.trySend(Unit)
    }

    /** The server says this stream is over, though it looks open here: let go of it and open another. */
    fun reopen() {
        stream?.cancel()
    }

    /**
     * Returns only when trying again is no use. However it ends, it is no longer live.
     * One started while another is still ending begins after that: the end of the old
     * one would otherwise be taken for the new one's.
     */
    suspend fun run(onEvent: suspend (ServerEvent) -> Unit) = turn.withLock {
        try {
            hold(onEvent)
        } finally {
            onLive(false)
        }
    }

    private suspend fun hold(onEvent: suspend (ServerEvent) -> Unit) {
        var wait = FIRST_WAIT_MS
        while (true) {
            var full = false
            var worked = false
            try {
                coroutineScope {
                    stream = launch {
                        open().collect {
                            wait = FIRST_WAIT_MS
                            worked = true
                            onLive(true)
                            try {
                                onEvent(it)
                            } catch (_: SerializationException) {
                                // A newer server's event that this app cannot read is left out.
                            }
                        }
                    }
                }
            } catch (e: ApiException) {
                if (e is ApiException.Unauthorized || e is ApiException.Http && e.status in FINAL) return
                full = e is ApiException.Http && e.status == 503
            }
            onLive(false)
            // Asked for while it was still open, which is over. After an attempt that failed it is for now.
            if (worked) forgetHurry()
            if (full) {
                // A server without room is left alone, however good the network is.
                delay(MAX_WAIT_MS + random.nextLong(MAX_WAIT_MS / 2))
                forgetHurry()
            } else {
                withTimeoutOrNull(wait + random.nextLong(wait / 2)) { hurry.receive() }
            }
            wait = (wait * 2).coerceAtMost(MAX_WAIT_MS)
        }
    }

    private fun forgetHurry() {
        while (hurry.tryReceive().isSuccess) Unit
    }

    private companion object {
        const val FIRST_WAIT_MS = 1_000L
        const val MAX_WAIT_MS = 30_000L
        val FINAL = setOf(403, 404)
    }
}
