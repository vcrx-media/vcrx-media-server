package io.github.pete_builds.vcrx.data

import android.content.Context
import android.util.Log
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.PlaybackEvent
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json

/**
 * Sends playback events in order from the application scope, so they outlive the
 * player activity. A stop event is written to disk before it is sent and removed
 * only once the server has it, which keeps the resume position even when the user
 * presses Home or the network drops. A stop that fails for a passing reason (no
 * network, the server restarting) is tried again while the app runs, backing off
 * per [EventRetry]; [flushPending] also retries on the next launch. A session
 * on a friend's server is saved with that server, so a stop sent after the app
 * was killed still reaches it.
 *
 * Each friend's events go in a lane of their own, so a friend that does not
 * answer never delays this server's or another friend's. A lane holds only so
 * much: a stop replaces everything waiting for its session, and only the newest
 * progress report waits. A newer stop also replaces the saved copy of an older
 * one, and an older stop coming back for a retry is dropped. A friend's stop is
 * retried a few times a run and a 400 is final. Each friend's saved stops are
 * limited in number and age.
 */
class PlaybackEventSender internal constructor(
    private val store: PendingStore,
    private val json: Json,
    private val scope: CoroutineScope,
    private val peerOf: (String) -> Long?,
    /** A test passes a shorter wait. */
    private val backoffMs: (attempt: Int) -> Long = EventRetry::backoffMs,
    private val now: () -> Long = System::currentTimeMillis,
    private val post: suspend (sessionId: String, event: PlaybackEvent, peerId: Long?) -> Unit,
) {
    constructor(context: Context, api: ServerApi, json: Json, scope: CoroutineScope, friends: FriendSessions? = null) : this(
        PrefsPendingStore(context),
        json,
        scope,
        { friends?.peerOf(it) },
        post = { sessionId, event, peerId ->
            if (peerId != null && friends != null) friends.post(peerId, sessionId, event) else api.postEvent(sessionId, event)
        },
    )

    private val queue = Channel<Queued>(Channel.UNLIMITED)

    /** Called once this server has a stop event of its own: its resume places have changed. */
    @Volatile
    var onStopSent: (() -> Unit)? = null

    /** Each friend's events waiting, in order, while something is sending them; guarded by itself. */
    private val friendLanes = HashMap<Long, ArrayDeque<Queued>>()

    /** The newest friend's stop of each session, by [Queued.order]; guarded by [friendLanes]. */
    private val newestStop = HashMap<String, Long>()
    private val orders = AtomicLong()

    init {
        scope.launch {
            for (item in queue) deliver(item)
        }
    }

    private fun enqueue(item: Queued) {
        val peerId = item.peerId
        if (peerId == null) {
            queue.trySend(item)
            return
        }
        val idle = synchronized(friendLanes) {
            if (item.event.type == "stop") {
                // A retry of a stop that a newer one has replaced says an old place.
                if (item.order < (newestStop[item.sessionId] ?: 0)) return
                newestStop[item.sessionId] = item.order
            }
            val running = friendLanes[peerId]
            val lane = running ?: ArrayDeque<Queued>().also { friendLanes[peerId] = it }
            when (item.event.type) {
                // The stop says where it ended: nothing before it is worth sending.
                "stop" -> lane.removeAll { it.sessionId == item.sessionId }
                "progress" -> lane.removeAll { it.sessionId == item.sessionId && it.event.type == "progress" }
            }
            lane.addLast(item)
            while (lane.size > FRIEND_WAITING) {
                // A stop dropped from here is still saved.
                lane.removeAt(lane.indexOfFirst { it.event.type != "stop" }.coerceAtLeast(0))
            }
            running == null
        }
        if (idle) scope.launch { drain(peerId) }
    }

    /** Sends a friend's waiting events until there are none. */
    private suspend fun drain(peerId: Long) {
        while (true) {
            val next = synchronized(friendLanes) {
                friendLanes[peerId]?.removeFirstOrNull().also { if (it == null) friendLanes.remove(peerId) }
            } ?: return
            deliver(next)
        }
    }

    fun send(sessionId: String, event: PlaybackEvent) {
        val peerId = peerOf(sessionId)
        val key = if (event.type == "stop") persist(sessionId, event, peerId) else null
        enqueue(Queued(sessionId, event, peerId, key, orders.incrementAndGet()))
    }

    /** Re-queues stop events that never reached the server. */
    fun flushPending() {
        forgetSupersededStops()
        pruneFriendStops()
        for ((key, value) in store.all()) {
            val pending = runCatching { json.decodeFromString(Pending.serializer(), value) }.getOrNull()
            if (pending == null) {
                store.remove(key)
                continue
            }
            // Saved before anything this run sends, so never newer than it.
            enqueue(Queued(pending.sessionId, pending.event, pending.peerId, key, SAVED))
        }
    }

    private fun persist(sessionId: String, event: PlaybackEvent, peerId: Long?): String {
        val key = "$sessionId:${now()}"
        store.put(key, json.encodeToString(Pending.serializer(), Pending(sessionId, event, peerId)))
        if (peerId != null) {
            forgetOlderStops(sessionId, peerId, key)
            pruneFriendStops()
        }
        return key
    }

    /** A friend's session needs only its newest stop saved. */
    private fun forgetOlderStops(sessionId: String, peerId: Long, newest: String) {
        store.all().forEach { (key, value) ->
            val saved = runCatching { json.decodeFromString(Pending.serializer(), value) }.getOrNull()
            if (key != newest && saved?.sessionId == sessionId && saved.peerId == peerId) store.remove(key)
        }
    }

    /**
     * Keeps only the newest saved stop of each friend's session, by the time its
     * key ends with. An older one can outlive [forgetOlderStops]: removals are
     * written later, so the process may die with both still on disk.
     */
    private fun forgetSupersededStops() {
        store.all().mapNotNull { (key, value) ->
            val saved = runCatching { json.decodeFromString(Pending.serializer(), value) }.getOrNull()
            saved?.peerId?.let { (it to saved.sessionId) to key }
        }.groupBy({ it.first }, { it.second }).values.forEach { keys ->
            keys.sortedByDescending(::savedAt).drop(1).forEach(store::remove)
        }
    }

    private fun savedAt(key: String): Long = key.substringAfterLast(':').toLongOrNull() ?: 0L

    /** Forgets friends' stops past their number or age. This server's own are all kept. */
    private fun pruneFriendStops() {
        store.all().mapNotNull { (key, value) ->
            val peerId = runCatching { json.decodeFromString(Pending.serializer(), value) }.getOrNull()?.peerId
            peerId?.let { Triple(it, key, savedAt(key)) }
        }.groupBy { it.first }.values.forEach { stops ->
            stops.sortedByDescending { it.third }.forEachIndexed { index, (_, key, savedAt) ->
                if (index >= FRIEND_SAVED || now() - savedAt > FRIEND_SAVED_MS) store.remove(key)
            }
        }
    }

    private suspend fun deliver(item: Queued) {
        try {
            post(item.sessionId, item.event, item.peerId)
            item.pendingKey?.let(store::remove)
            if (item.event.type == "stop" && item.peerId == null) onStopSent?.invoke()
        } catch (e: ApiException) {
            val key = item.pendingKey
            val friend = item.peerId != null
            if (EventRetry.permanent(e) || (friend && e is ApiException.Http && e.status == 400)) {
                // 404 and 409 mean the server already closed or forgot the session: drop it.
                key?.let(store::remove)
            } else if (key != null && !(friend && item.attempt >= FRIEND_RETRIES)) {
                // A TV app's process lives for days, so waiting for the next launch
                // could mean days without the resume position.
                val wait = backoffMs(item.attempt)
                scope.launch {
                    delay(wait)
                    enqueue(item.copy(attempt = item.attempt + 1))
                }
            }
            Log.w(TAG, "Event ${item.event.type} for ${item.sessionId} not sent: ${e.message}")
        }
    }

    private data class Queued(
        val sessionId: String,
        val event: PlaybackEvent,
        val peerId: Long?,
        val pendingKey: String?,
        /** When it was first queued in this run, or [SAVED]; a retry keeps it. */
        val order: Long,
        val attempt: Int = 0,
    )

    @Serializable
    private data class Pending(
        @SerialName("session_id") val sessionId: String,
        val event: PlaybackEvent,
        /** Absent for this server's own sessions, and in events saved before it was kept. */
        @SerialName("peer_id") val peerId: Long? = null,
    )

    private companion object {
        const val TAG = "PlaybackEvents"
        const val SAVED = 0L
        const val FRIEND_RETRIES = 3
        const val FRIEND_WAITING = 16
        const val FRIEND_SAVED = 20
        const val FRIEND_SAVED_MS = 24 * 60 * 60 * 1000L
    }
}

/** Sessions an app has open on friends' servers; an app that plays none passes no implementation. */
interface FriendSessions {
    fun peerOf(sessionId: String): Long?

    suspend fun post(peerId: Long, sessionId: String, event: PlaybackEvent)
}

/** Where stop events wait until the server has them. */
internal interface PendingStore {
    fun all(): Map<String, String>

    /** Written before this returns: the process may die right after onStop. */
    fun put(key: String, value: String)

    fun remove(key: String)
}

private class PrefsPendingStore(context: Context) : PendingStore {
    private val prefs = context.getSharedPreferences("pending_events", Context.MODE_PRIVATE)

    // Anything that is not text reads as unreadable, and is dropped.
    override fun all(): Map<String, String> = prefs.all.mapValues { it.value as? String ?: "" }

    override fun put(key: String, value: String) {
        prefs.edit().putString(key, value).commit()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

/** Which failed events are worth sending again, and when. Pure, so it is unit tested. */
object EventRetry {
    /**
     * The server answered and will not take it: signed out, or a 4xx for this session.
     * Not a 400: for an event that is a body the server could not read, such as a
     * field an older server does not know yet. The event itself is fine, so a stop
     * is kept and sent again; it goes through once the server or the app is updated
     * (a stop kept on disk is encoded afresh on the next launch).
     */
    fun permanent(e: ApiException): Boolean =
        e is ApiException.Unauthorized || (e is ApiException.Http && e.status in 401..499)

    /** 15 s, doubling to at most 10 minutes. */
    fun backoffMs(attempt: Int): Long = (FIRST_MS shl attempt.coerceIn(0, 6)).coerceAtMost(MAX_MS)

    private const val FIRST_MS = 15_000L
    private const val MAX_MS = 600_000L
}
