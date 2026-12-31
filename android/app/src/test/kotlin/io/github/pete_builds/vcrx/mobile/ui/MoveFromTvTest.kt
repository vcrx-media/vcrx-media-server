package io.github.pete_builds.vcrx.mobile.ui

import io.github.pete_builds.vcrx.mobile.player.HandOver
import io.github.pete_builds.vcrx.remote.FakeRemoteServer
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteDevice
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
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

    private fun toPhone() = move.toPhone(screen, den, "p1") { playback, at ->
        here += playback.item?.title to at
        arrived = move.phoneOpens(den.id, playback.id)
    }

    /** The player here, which waits for the title to play. */
    private var arrived: HandOver? = null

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
        until { here.size == 1 }
        arrived?.left()
        denNow(plays("p1", state = "paused"))
        until { !move.busy }
        toPhone()
        until { here.size == 2 }
        assertEquals(listOf("Paper Trail" to 61_600L, "Paper Trail" to 61_000L), here)
    }

    /** The TV plays on until the title plays here, so another TV would make two. */
    @Test
    fun theNextMoveWaitsUntilThePhoneHasTakenOver() = runBlocking {
        denNow(plays("p1"))
        val stopped = CountDownLatch(1)
        server.answer = {
            if (it.path.endsWith("/transfer")) {
                200 to """{"source_stopped":true}"""
            } else {
                check(stopped.await(10, TimeUnit.SECONDS))
                202 to ""
            }
        }
        toPhone()
        until { arrived != null }
        delay(100) // the question itself is long over
        assertTrue("the player loads", move.busy)
        move.toTv(den, "p1", attic) {}
        arrived?.plays()
        until { server.commands().size == 1 }
        assertTrue("the TV is told to stop", move.busy)
        stopped.countDown()
        until { !move.busy }
        assertEquals(0, server.calls.count { it.path.endsWith("/transfer") })
        var moved = false
        move.toTv(den, "p2", attic) { moved = true }
        until { moved }
    }

    /** Android may refuse to open it, or show the one that is open already. One that did open may load for long. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onlyAPlayerThatNeverOpensIsGivenUp() = runBlocking {
        denNow(plays("p1"))
        val clock = TestCoroutineScheduler()
        val move = MoveFromTv(RemoteController(server.api) { 1_000 }, CoroutineScope(StandardTestDispatcher(clock))) {}
        var asked = 0
        move.toPhone(screen, den, "p1") { _, _ -> asked++ }
        until { asked == 1 }
        clock.advanceTimeBy(9_000)
        assertTrue(move.busy)
        clock.advanceUntilIdle()
        until { !move.busy }
        move.toPhone(screen, den, "p1") { _, _ -> move.phoneOpens(den.id, "p1").also { asked++ } }
        until { asked == 2 }
        delay(100)
        clock.advanceUntilIdle()
        assertTrue(move.busy)
    }

    @Test
    fun anAnswerThatComesAfterThePageWasLeftOpensNothing() = runBlocking {
        val asked = CountDownLatch(1)
        val left = CountDownLatch(1)
        denNow(plays("p1"))
        val list = server.devices!!
        server.devices = {
            asked.countDown()
            check(left.await(10, TimeUnit.SECONDS))
            list()
        }
        toPhone()
        assertTrue(asked.await(10, TimeUnit.SECONDS))
        screen.cancel()
        left.countDown()
        until { !move.busy }
        delay(100)
        assertEquals(emptyList<Any>(), here)
    }

    /** The clock of another server, or of this one after it was set right. */
    @Test
    fun eachMoveGoesByTheServersTimeNow() = runBlocking {
        server.answer = { 200 to """{"source_stopped":true}""" }
        for (now in listOf(5_000_000L, 1_000_000L)) {
            server.calls.clear()
            server.devices = { """{"now":$now,"devices":[]}""" }
            move.toTv(den, "p1", attic) {}
            until { !move.busy }
            val sent = server.calls.single().body
            assertTrue(sent, sent.contains(""""expires_at":${now + 20_000}"""))
        }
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
