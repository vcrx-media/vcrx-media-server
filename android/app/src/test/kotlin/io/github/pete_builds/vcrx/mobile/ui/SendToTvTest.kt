package io.github.pete_builds.vcrx.mobile.ui

import io.github.pete_builds.vcrx.remote.FakeRemoteServer
import io.github.pete_builds.vcrx.remote.RemoteController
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SendToTvTest {
    private val server = FakeRemoteServer()
    private val said = CopyOnWriteArrayList<String?>()

    /** The player's; what the button is drawn in may go at any time. */
    private val scope = CoroutineScope(Dispatchers.Default)
    private val sender = SendToTv(RemoteController(server.api) { 1_000 }, scope) { said += it }

    @Volatile
    private var stoppedHere = 0
    private val started = CountDownLatch(1)

    private fun tv(id: Int, name: String) = """{"id":$id,"name":"$name","profile":"sam","online":true,"can":["open"]}"""

    /** The TV takes until [started] to show a picture. */
    private fun paired(vararg tvs: String, opened: () -> Pair<Int, String> = { 204 to "" }) {
        server.answer = {
            if (it.path.endsWith("/devices")) {
                200 to """{"now":1000,"devices":[${tvs.joinToString()}]}"""
            } else {
                check(started.await(10, TimeUnit.SECONDS))
                opened()
            }
        }
    }

    private suspend fun until(test: () -> Boolean) = withTimeout(10_000) { while (!test()) delay(10) }

    private fun press(alone: Boolean = false) = sender.send(7, alone, { 61_000 }) { stoppedHere++ }

    @After
    fun leave() = scope.cancel()

    @Test
    fun theFilmHereStopsOnceTheTvPlaysAndNotBefore() = runBlocking {
        paired(tv(4, "Den TV"))
        press()
        until { server.commands().size == 1 }
        // The buttons are drawn afresh meanwhile: they show it is on its way, and send nothing twice.
        assertTrue(sender.busy)
        press()
        assertEquals(0, stoppedHere)
        started.countDown()
        until { !sender.busy }
        assertEquals(1, stoppedHere)
        val sent = server.commands().single()
        assertEquals(7L to 61_000L, sent.itemId to sent.positionMs)
        assertEquals("Playing on Den TV", said.last())
    }

    /** An older server refuses the word, so it is there only when it is true. */
    @Test
    fun aPickForSeveralPeoplePlaysAloneOnTheTv() = runBlocking {
        paired(tv(4, "Den TV"))
        started.countDown()
        for (alone in listOf(true, false)) {
            press(alone)
            until { !sender.busy }
        }
        assertEquals(listOf(true, null), server.commands().map { it.justThis })
    }

    @Test
    fun aTvThatCannotPlayItLeavesTheFilmHerePlaying() = runBlocking {
        paired(tv(4, "Den TV")) { 409 to """{"error":"tv_failed","message":"The TV could not play it."}""" }
        started.countDown()
        press()
        until { said.lastOrNull() == "The TV could not play it." && !sender.busy }
        assertEquals(0, stoppedHere)
    }

    /** On its way is not playing. */
    @Test
    fun anAnswerThatDoesNotSayItPlaysLeavesTheFilmHerePlaying() = runBlocking {
        paired(tv(4, "Den TV")) { 202 to "" }
        started.countDown()
        press()
        until { server.commands().size == 1 && !sender.busy }
        assertEquals(0, stoppedHere)
    }

    /** What plays here goes on while the viewer chooses. */
    @Test
    fun theTvStartsWhereTheFilmIsWhenItIsChosen() = runBlocking {
        paired(tv(4, "Den TV"), tv(5, "Attic TV"))
        started.countDown()
        var here = 61_000L
        sender.send(7, false, { here }) { stoppedHere++ }
        until { sender.choices.size == 2 && !sender.busy }
        here = 95_000
        sender.choose(sender.choices[0])
        until { stoppedHere == 1 && !sender.busy }
        assertEquals(95_000L, server.commands().single().positionMs)
    }

    @Test
    fun severalTvsAreAskedAbout() = runBlocking {
        paired(tv(4, "Den TV"), tv(5, "Attic TV"))
        started.countDown()
        press()
        until { sender.choices.size == 2 && !sender.busy }
        assertTrue(server.commands().isEmpty())
        sender.choose(sender.choices[1])
        until { stoppedHere == 1 && !sender.busy }
        assertTrue(server.calls.any { it.path.contains("/devices/5/") })
        assertFalse(server.calls.any { it.path.contains("/devices/4/") })
    }
}
