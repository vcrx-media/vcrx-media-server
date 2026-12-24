package io.github.pete_builds.vcrx.data

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.PlaybackEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackEventSenderTest {
    private class Memory : PendingStore {
        val saved = LinkedHashMap<String, String>()
        override fun all(): Map<String, String> = saved.toMap()
        override fun put(key: String, value: String) {
            saved[key] = value
        }
        override fun remove(key: String) {
            saved.remove(key)
        }
    }

    private val store = Memory()
    private val sent = mutableListOf<Pair<String, Long?>>()

    private fun scope() = CoroutineScope(Dispatchers.Unconfined + Job())

    /** A sender after a restart: it remembers nothing about the sessions. */
    private fun relaunched() = PlaybackEventSender(store, ApiJson, scope(), { null }) { id, _, peer -> sent += id to peer }

    @Test
    fun aStopForAFriendsSessionStillReachesItAfterTheAppIsKilled() {
        val first = scope()
        // The request never finishes before the process dies.
        PlaybackEventSender(store, ApiJson, first, { 3L }) { _, _, _ -> awaitCancellation() }
            .send("abc", PlaybackEvent(type = "stop", positionMs = 5))
        first.cancel()
        relaunched().flushPending()
        assertEquals(listOf("abc" to 3L), sent)
        assertEquals(emptyMap<String, String>(), store.all())
    }

    @Test
    fun aStopSavedBeforeTheFriendWasKeptStillLoads() {
        store.put("abc:1", """{"session_id":"abc","event":{"type":"stop","position_ms":5}}""")
        relaunched().flushPending()
        assertEquals(listOf("abc" to null), sent)
    }
}
