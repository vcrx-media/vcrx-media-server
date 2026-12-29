package io.github.pete_builds.vcrx.mobile.ui

import io.github.pete_builds.vcrx.remote.FakeRemoteServer
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteDevice
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveFromTvTest {
    private val server = FakeRemoteServer()
    private val said = CopyOnWriteArrayList<String?>()
    private val app = CoroutineScope(Dispatchers.Default)
    private val screen = CoroutineScope(Dispatchers.Default)
    private val move = MoveFromTv(RemoteController(server.api) { 1_000 }, app) { said += it }
    private val den = RemoteDevice(4, "Den TV")
    private val attic = RemoteDevice(5, "Attic TV")
    private val porch = RemoteDevice(6, "Porch TV")

    /** The title and place the player here was opened with. */
    private val here = CopyOnWriteArrayList<Pair<String?, Long>>()

    private fun toPhone() = move.toPhone(screen, den, "p1") { playback, at -> here += playback.item?.title to at }

    private fun denNow(rest: String) {
        server.devices = { """{"now":1000,"devices":[{"id":4,"name":"Den TV",$rest}]}""" }
    }

    private fun plays(id: String, state: String = "playing") = """"online":true,"can":["stop"],"playback":{"id":"$id","state":"$state",""" +
        """"item":{"id":7,"kind":"movie","title":"Paper Trail"},"position_ms":61000,"position_at":400}"""

    private suspend fun until(test: () -> Boolean) = withTimeout(10_000) { while (!test()) delay(10) }

    @After
    fun leave() {
        app.cancel()
        screen.cancel()
    }

    /** With three TVs, a second move of the same title would leave two of them playing. */
    @Test
    fun oneMoveAtATimeAlsoAfterTheRemoteHasLeftTheScreen() = runBlocking {
        denNow(plays("p1"))
        val plays = CountDownLatch(1)
        server.answer = {
            check(plays.await(10, TimeUnit.SECONDS))
            200 to """{"source_stopped":true}"""
        }
        var arrived = 0
        move.toTv(den, "p1", attic) { arrived++ }
        until { server.calls.size == 1 }
        screen.cancel()
        assertTrue(move.busy)
        move.toTv(den, "p1", porch) { arrived++ }
        toPhone()
        plays.countDown()
        until { !move.busy }
        assertEquals(1, server.calls.size)
        assertEquals(1, arrived)
        assertEquals(emptyList<Any>(), here)
        assertEquals("Playing on Attic TV", said.last())
        move.toTv(den, "p2", porch) { arrived++ }
        until { arrived == 2 }
    }

    @Test
    fun aMoveToThisPhoneStartsWhereTheTvIsNow() = runBlocking {
        denNow(plays("p1"))
        toPhone()
        until { !move.busy }
        denNow(plays("p1", state = "paused"))
        toPhone()
        until { !move.busy }
        assertEquals(listOf("Paper Trail" to 61_600L, "Paper Trail" to 61_000L), here)
    }

    /** What the screen shows may be from before the connection was lost. */
    @Test
    fun aMoveToThisPhoneOfWhatTheTvNoLongerPlaysDoesNothing() = runBlocking {
        val now = listOf(plays("p2"), """"online":true,"can":["open"]""", """"online":false""")
        for (tv in now) {
            denNow(tv)
            toPhone()
            until { !move.busy }
        }
        assertEquals(emptyList<Any>(), here)
        assertEquals(List(3) { "Den TV no longer plays this, or it is off. Nothing was moved." }, said)
    }

    @Test
    fun aMoveToThisPhoneWithNoServerDoesNothing() = runBlocking {
        server.answer = { null }
        toPhone()
        until { !move.busy }
        assertEquals(emptyList<Any>(), here)
        assertEquals(1, said.size)
    }

    @Test
    fun aMoveCalledOffBeforeItBeganDoesNotBlockTheNext() = runBlocking {
        denNow(plays("p1"))
        screen.cancel()
        toPhone()
        until { !move.busy }
        assertEquals(emptyList<Any>(), here)
    }

    @Test
    fun aMoveSaysWhenTheFirstTvMayStillPlay() {
        assertEquals("Playing on Attic TV", moved("Den TV", "Attic TV", stopped = true))
        assertEquals("Playing on Attic TV. Den TV may still be playing.", moved("Den TV", "Attic TV", stopped = false))
    }
}
