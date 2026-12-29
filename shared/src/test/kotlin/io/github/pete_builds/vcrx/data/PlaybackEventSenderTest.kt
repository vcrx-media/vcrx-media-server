package io.github.pete_builds.vcrx.data

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.PlaybackEvent
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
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

    /** Sessions named "friend..." are on friend 3's server. */
    private fun sender(backoff: (Int) -> Long = { 0 }, post: suspend (String, PlaybackEvent, Long?) -> Unit) =
        PlaybackEventSender(store, ApiJson, scope(), { id -> 3L.takeIf { id.startsWith("friend") } }, backoff, post = post)

    private fun event(type: String, position: Long = 0) = PlaybackEvent(type = type, positionMs = position)

    /** Sessions "friend..." are on friend 3's server, "other..." on friend 4's. */
    private fun two(post: suspend (String, PlaybackEvent, Long?) -> Unit) = PlaybackEventSender(
        store,
        ApiJson,
        scope(),
        { id -> if (id.startsWith("friend")) 3L else if (id.startsWith("other")) 4L else null },
        { 0 },
        { clock },
        post,
    )

    private var clock = 1_000_000_000L

    @Test
    fun oneStalledFriendDoesNotSilenceAnother() {
        val got = mutableListOf<String>()
        val sender = two { id, e, peer -> if (peer == 3L) awaitCancellation() else got += "$id ${e.type}" }
        sender.send("friend", event("start"))
        sender.send("other", event("start"))
        sender.send("other", event("stop"))
        assertEquals(listOf("other start", "other stop"), got)
    }

    @Test
    fun aStopReplacesWhatWaitedForItsSession() {
        val gate = CompletableDeferred<Unit>()
        val got = mutableListOf<String>()
        val sender = two { id, e, _ ->
            gate.await()
            got += "$id ${e.type}"
        }
        sender.send("friendA", event("start"))
        sender.send("friendB", event("seek"))
        sender.send("friendB", event("pause"))
        sender.send("friendC", event("seek"))
        sender.send("friendB", event("stop"))
        gate.complete(Unit)
        assertEquals(listOf("friendA start", "friendC seek", "friendB stop"), got)
    }

    @Test
    fun onlySoMuchWaitsForAFriendAndStopsAreKeptFirst() {
        val gate = CompletableDeferred<Unit>()
        val got = mutableListOf<String>()
        val sender = two { id, e, _ ->
            gate.await()
            got += "$id ${e.type} ${e.positionMs}"
        }
        sender.send("friend", event("start"))
        sender.send("friendA", event("stop"))
        for (at in 1L..40L) sender.send("friend", event("seek", at))
        gate.complete(Unit)
        // The one already being sent, then sixteen: the stop and the newest.
        assertEquals(17, got.size)
        assertEquals("friendA stop 0", got[1])
        assertEquals("friend seek 40", got.last())
    }

    @Test
    fun aFriendsSavedStopsAreFewAndRecentAndThisServersAllStay() {
        val quiet = PlaybackEventSender(store, ApiJson, scope(), { id -> 3L.takeIf { id.startsWith("friend") } }, { 0 }, { clock }) { _, _, _ -> awaitCancellation() }
        for (i in 1..30) {
            clock++
            quiet.send("mine$i", event("stop"))
            quiet.send("friend$i", event("stop"))
        }
        fun saved(prefix: String) = store.all().keys.filter { it.startsWith(prefix) }.map { it.substringBefore(':') }
        assertEquals((11..30).map { "friend$it" }.toSet(), saved("friend").toSet())
        assertEquals(30, saved("mine").size)
        clock += 24 * 60 * 60 * 1000L + 1
        quiet.flushPending()
        assertEquals(emptyList<String>(), saved("friend"))
        assertEquals(30, saved("mine").size)
    }

    private fun savedAt() = store.all().values.map { Regex(""""position_ms":(\d+)""").find(it)!!.groupValues[1].toLong() }.sorted()

    @Test
    fun aFriendsNewerStopReplacesTheSavedOneAndThisServersStopsAllStay() {
        val quiet = two { _, _, _ -> awaitCancellation() }
        for (at in 1L..3L) {
            clock++
            quiet.send("friend", event("stop", at))
        }
        assertEquals(listOf(3L), savedAt())
        for (at in 4L..5L) {
            clock++
            quiet.send("mine", event("stop", at))
        }
        assertEquals(listOf(3L, 4L, 5L), savedAt())
    }

    /** On the test's own clock, so the retry cannot come before the newer stop on a slow machine. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aRetryOfAnOlderStopNeverFollowsANewerOne() = runTest(UnconfinedTestDispatcher()) {
        val got = mutableListOf<Long>()
        var tries = 0
        val sender = PlaybackEventSender(store, ApiJson, backgroundScope, { 3L }, { 20 }, { clock }) { _, e, _ ->
            if (++tries == 1) throw ApiException.Unreachable(IOException("down"))
            got += e.positionMs
        }
        sender.send("friend", event("stop", 1))
        clock++
        sender.send("friend", event("stop", 2))
        assertEquals(listOf(2L), got)
        // Past the older one's retry.
        advanceTimeBy(21)
        assertEquals(listOf(2L), got)
        assertEquals(emptyList<Long>(), savedAt())
    }

    /** A stop as it is on disk, saved at [at] and saying that position. */
    private fun saved(session: String, at: Long) =
        store.put("$session:$at", """{"session_id":"$session","event":{"type":"stop","position_ms":$at},"peer_id":3}""")

    @Test
    fun ofTwoSavedStopsForAFriendsSessionOnlyTheNewerIsSent() {
        clock = 300
        // Out of order, as a store may give them.
        saved("friend", 200)
        saved("friend", 100)
        val got = mutableListOf<Long>()
        two { _, e, _ -> got += e.positionMs }.flushPending()
        assertEquals(listOf(200L), got)
        assertEquals(emptyList<Long>(), savedAt())
        two { _, e, _ -> got += e.positionMs }.flushPending()
        assertEquals(listOf(200L), got)
    }

    @Test
    fun aStopSentWhileSavedOnesAreQueuedIsNotFollowedByAnOlderOne() {
        clock = 300
        saved("friendA", 100)
        saved("friendB", 200)
        val gate = CompletableDeferred<Unit>()
        val got = mutableListOf<String>()
        lateinit var sender: PlaybackEventSender
        sender = two { id, e, _ ->
            got += "$id ${e.positionMs}"
            if (id == "friendA") {
                sender.send("friendB", event("stop", 250))
                gate.await()
            }
        }
        sender.flushPending()
        gate.complete(Unit)
        assertEquals(listOf("friendA 100", "friendB 250"), got)
    }

    @Test
    fun onlyThisServersStopsSayItsResumePlacesChanged() {
        var said = 0
        val sender = sender { _, _, _ -> }
        sender.onStopSent = { said++ }
        sender.send("friend", event("stop"))
        sender.send("mine", event("progress"))
        assertEquals(0, said)
        sender.send("mine", event("stop"))
        assertEquals(1, said)
    }

    @Test
    fun aFriendThatDoesNotAnswerNeverDelaysThisServersEvents() {
        val own = mutableListOf<String>()
        val sender = sender { id, e, peer -> if (peer != null) awaitCancellation() else own += "$id ${e.type}" }
        sender.send("friend", event("start"))
        sender.send("mine", event("progress", 1))
        sender.send("mine", event("stop", 2))
        assertEquals(listOf("mine progress", "mine stop"), own)
    }

    @Test
    fun onlyTheNewestProgressReportWaitsForAFriend() {
        val gate = CompletableDeferred<Unit>()
        val got = mutableListOf<String>()
        val sender = sender { _, e, _ ->
            gate.await()
            got += "${e.type} ${e.positionMs}"
        }
        sender.send("friend", event("start"))
        for (at in 1L..3L) sender.send("friend", event("progress", at))
        sender.send("friend", event("pause", 4))
        sender.send("friend", event("progress", 5))
        gate.complete(Unit)
        assertEquals(listOf("start 0", "pause 4", "progress 5"), got)
    }

    @Test
    fun thisServersProgressReportsAllGo() {
        val gate = CompletableDeferred<Unit>()
        val got = mutableListOf<Long>()
        val sender = sender { _, e, _ ->
            gate.await()
            got += e.positionMs
        }
        for (at in 1L..3L) sender.send("mine", event("progress", at))
        gate.complete(Unit)
        assertEquals(listOf(1L, 2L, 3L), got)
    }

    @Test
    fun aFriendsStopIsRetriedAFewTimesThenLeftForTheNextLaunch() {
        var tries = 0
        sender { _, _, _ ->
            tries++
            if (tries < 20) throw ApiException.Unreachable(IOException("down"))
        }.send("friend", event("stop", 5))
        assertEquals(4, tries)
        assertEquals(1, store.all().size)
    }

    @Test
    fun a400FromAFriendIsFinalAndOneFromThisServerIsNot() {
        var tries = 0
        val sender = sender { _, _, _ ->
            tries++
            if (tries < 20) throw ApiException.Http(400, "bad_request", "No.")
        }
        sender.send("friend", event("stop"))
        assertEquals(1, tries)
        assertEquals(0, store.all().size)
        tries = 18
        sender.send("mine", event("stop"))
        assertEquals(20, tries)
    }

    @Test
    fun aStopSavedBeforeTheFriendWasKeptStillLoads() {
        store.put("abc:1", """{"session_id":"abc","event":{"type":"stop","position_ms":5}}""")
        relaunched().flushPending()
        assertEquals(listOf("abc" to null), sent)
    }
}
