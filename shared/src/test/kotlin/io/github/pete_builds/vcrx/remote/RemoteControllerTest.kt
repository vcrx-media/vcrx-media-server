package io.github.pete_builds.vcrx.remote

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.User
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RemoteControllerTest {
    private val server = FakeRemoteServer()

    @Volatile
    private var now = 1_000_000L
    private val remote = RemoteController(server.api) { now }

    /** Not the test's own scope: a stream that does not let go then fails a test instead of holding it. */
    private val scope = CoroutineScope(Dispatchers.Default)

    /** The server's clock is an hour ahead of this phone's. */
    private val ahead = 3_600_000L
    private val playing = """{"now":${1_000_000L + ahead},"devices":[{"id":4,"name":"Den TV","online":true,"can":["pause","seek"],""" +
        """"playback":{"id":"p1","state":"playing","item":{"id":7,"kind":"movie","title":"Paper Trail"},"position_ms":5000,""" +
        """"position_at":${1_000_000L + ahead - 2000},"duration_ms":9000,"new_field":1}}]}"""
    private val duplicate = 409 to """{"error":"duplicate_command","message":"Sent already."}"""

    @Test
    fun theListIsKeptAndPositionsGoByTheServersClock() = runBlocking {
        val job = scope.launch { remote.run() }
        val stream = server.stream()
        stream.event("devices", playing)
        val tv = withTimeout(10_000) { remote.devices.first { it.isNotEmpty() } }.single()
        assertTrue(remote.live.value)
        val playback = tv.playback!!
        assertEquals("Paper Trail", playback.item?.title)
        assertEquals(7000L, remote.positionOf(playback))
        now += 60_000
        assertEquals("never past the end", 9000L, remote.positionOf(playback))
        assertEquals(5000L, remote.positionOf(playback.copy(state = "paused")))
        assertNull(remote.positionOf(RemotePlayback("p2")))

        // Leaving the screen closes the connection although nothing is being sent.
        withTimeout(10_000) {
            job.cancel()
            job.join()
            while (!stream.closed) delay(10)
        }
    }

    @Test
    fun aLostStreamIsOpenedAgain() = runBlocking {
        val job = scope.launch { remote.run() }
        server.stream().end()
        server.stream().event("devices", playing)
        withTimeout(10_000) { remote.devices.first { it.isNotEmpty() } }
        job.cancel()
    }

    @Test
    fun pressesKeepTheirOrderAndEachIsNew() = runBlocking {
        server.answer = {
            if (it.path.endsWith("devices")) {
                200 to playing
            } else {
                Thread.sleep(if (server.calls.size % 2 == 0) 8 else 1)
                202 to ""
            }
        }
        remote.refresh()
        val keys = List(30) { listOf("up", "down", "left")[it % 3] }
        keys.map { async { remote.send(4, RemoteCommand(RemoteType.KEY, key = it)) } }.awaitAll()
        val sent = server.commands()
        assertEquals(keys, sent.map { it.key })
        assertEquals(30, sent.map { it.id }.toSet().size)
        assertTrue(sent.all { it.expiresAt == now + ahead + 5_000 })
        assertFalse("nulls are left out", server.calls.last().body.contains("null"))
    }

    @Test
    fun aPressWhoseAnswerWasLostIsSentAgainAsTheSameOne() = runBlocking {
        server.answer = { if (server.calls.size == 1) null else duplicate }
        remote.send(4, RemoteCommand(RemoteType.PAUSE, playbackId = "p1"))
        assertEquals(2, server.commands().size)
        assertEquals(1, server.commands().map { it.id }.toSet().size)
    }

    /** Playback stops here only when open returns, so it must never return on a guess. */
    @Test
    fun aTitleWhoseAnswerWasLostIsNotTakenAsPlaying() = runBlocking {
        for (call in listOf<suspend () -> Unit>({ remote.open(4, 7, 5000) }, { remote.transfer(4, "p1", 5) })) {
            server.calls.clear()
            server.answer = { if (server.calls.size == 1) null else duplicate }
            assertEquals("no_answer", refusal(call).code)
        }
    }

    @Test
    fun aRefusalIsPassedOnAndNotRepeated() = runBlocking {
        server.answer = { 409 to """{"error":"tv_offline","message":"That TV is not on."}""" }
        assertEquals("That TV is not on.", refusal { remote.send(4, RemoteCommand(RemoteType.PAUSE, playbackId = "p1")) }.message)
        assertEquals(1, server.calls.size)
    }

    @Test
    fun aPressThatWaitedTooLongIsDropped() = runBlocking {
        val bothPressed = CountDownLatch(1)
        server.answer = {
            check(bothPressed.await(10, TimeUnit.SECONDS))
            now += 6_000
            202 to ""
        }
        // Undispatched: each is pressed, and stands in line, before the next line here runs.
        val presses = List(2) { async(start = CoroutineStart.UNDISPATCHED) { remote.send(4, RemoteCommand(RemoteType.KEY, key = "up")) } }
        bothPressed.countDown()
        presses.awaitAll()
        assertEquals(1, server.commands().size)
    }

    /** As a volume key does: the screen keeps the newest one until the one before it is answered. */
    @Test
    fun aPressTheScreenKeptWaitingIsAsOldAsThePress() = runBlocking {
        val kept = remote.pressed(RemoteCommand(RemoteType.VOLUME, level = 30))
        now += 4_000
        remote.send(4, kept)
        assertEquals(kept, server.commands().single())
        val late = remote.pressed(RemoteCommand(RemoteType.VOLUME, level = 35))
        now += 5_000
        remote.send(4, late)
        assertEquals(1, server.commands().size)
    }

    @Test
    fun anOlderServerHasNoRemote() {
        assertFalse(ApiJson.decodeFromString(User.serializer(), """{"id":1,"username":"a"}""").remote)
        assertTrue(ApiJson.decodeFromString(User.serializer(), """{"id":1,"username":"a","remote":true}""").remote)
    }

    private suspend fun refusal(call: suspend () -> Unit): ApiException.Http {
        try {
            call()
        } catch (e: ApiException.Http) {
            return e
        }
        fail("not refused")
        error("unreachable")
    }
}
