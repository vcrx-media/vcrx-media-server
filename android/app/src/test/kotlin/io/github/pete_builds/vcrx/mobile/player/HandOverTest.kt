package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.remote.FakeRemoteServer
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteType
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class HandOverTest {
    private val server = FakeRemoteServer().apply { devices = { """{"now":1000,"devices":[]}""" } }
    private val said = CopyOnWriteArrayList<String?>()
    private var ended = 0
    private val work = Job()
    private val handOver = HandOver(RemoteController(server.api) { 1_000 }, CoroutineScope(work), 4, "p1", { said += it }) { ended++ }

    private fun finishWork() = runBlocking { work.children.toList().joinAll() }

    @Test
    fun theTvStopsOnceWhenTheTitlePlaysHere() {
        repeat(2) { handOver.plays() } // a pause and Play again
        finishWork()
        val stop = server.commands().single()
        assertEquals(RemoteType.STOP to "p1", stop.type to stop.playbackId)
        handOver.left() // Back, later
        assertEquals(1, ended)
        assertEquals(emptyList<String?>(), said)
    }

    /** The player can still start in the moment between Back and its end. */
    @Test
    fun aPlayerThatIsClosingLeavesTheTvPlaying() {
        handOver.left()
        handOver.plays()
        finishWork()
        handOver.left() // Back, and then the end of the page
        assertEquals(0, server.commands().size)
        assertEquals(1, ended)
    }

    @Test
    fun onlyAPlaybackThatEndedNeedsNoWarning() {
        server.answer = { 409 to """{"error":"playback_ended","message":"It ended."}""" }
        handOver.plays()
        finishWork()
        assertEquals(emptyList<String?>(), said)
    }

    /** The server cannot reach the TV. That does not mean that the TV stopped. */
    @Test
    fun aTvThatCannotBeReachedMayStillPlay() {
        server.answer = { 409 to """{"error":"tv_offline","message":"That TV is not on."}""" }
        handOver.plays()
        finishWork()
        assertEquals(listOf("The TV could not be stopped. It may still be playing."), said)
        assertEquals("a stop that failed is over too", 1, ended)
    }
}
