package io.github.pete_builds.vcrx.data

import android.content.Context
import android.util.Log
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.PlaybackEvent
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
 */
class PlaybackEventSender internal constructor(
    private val store: PendingStore,
    private val json: Json,
    private val scope: CoroutineScope,
    private val peerOf: (String) -> Long?,
    private val post: suspend (sessionId: String, event: PlaybackEvent, peerId: Long?) -> Unit,
) {
    constructor(context: Context, api: ServerApi, json: Json, scope: CoroutineScope, friends: FriendSessions? = null) : this(
        PreferencesStore(context),
        json,
        scope,
        { friends?.peerOf(it) },
        { sessionId, event, peerId ->
            if (peerId != null && friends != null) friends.post(peerId, sessionId, event) else api.postEvent(sessionId, event)
        },
    )

    private val queue = Channel<Queued>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (item in queue) deliver(item)
        }
    }

    fun send(sessionId: String, event: PlaybackEvent) {
        val peerId = peerOf(sessionId)
        val key = if (event.type == "stop") persist(sessionId, event, peerId) else null
        queue.trySend(Queued(sessionId, event, peerId, key))
    }

    /** Re-queues stop events that never reached the server. */
    fun flushPending() {
        for ((key, value) in store.all()) {
            val pending = runCatching { json.decodeFromString(Pending.serializer(), value) }.getOrNull()
            if (pending == null) {
                store.remove(key)
                continue
            }
            queue.trySend(Queued(pending.sessionId, pending.event, pending.peerId, key))
        }
    }

    private fun persist(sessionId: String, event: PlaybackEvent, peerId: Long?): String {
        val key = "$sessionId:${System.currentTimeMillis()}"
        store.put(key, json.encodeToString(Pending.serializer(), Pending(sessionId, event, peerId)))
        return key
    }

    private suspend fun deliver(item: Queued) {
        try {
            post(item.sessionId, item.event, item.peerId)
            item.pendingKey?.let(store::remove)
        } catch (e: ApiException) {
            val key = item.pendingKey
            if (EventRetry.permanent(e)) {
                // 404 and 409 mean the server already closed or forgot the session: drop it.
                key?.let(store::remove)
            } else if (key != null) {
                // A TV app's process lives for days, so waiting for the next launch
                // could mean days without the resume position.
                val wait = EventRetry.backoffMs(item.attempt)
                scope.launch {
                    delay(wait)
                    queue.trySend(item.copy(attempt = item.attempt + 1))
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

private class PreferencesStore(context: Context) : PendingStore {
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
