package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ConvertedStart
import io.github.pete_builds.vcrx.net.PlaybackSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Seeking a film: by the player in its own file, by a new stream from the server when it is converted. */
@OptIn(ExperimentalCoroutinesApi::class)
class StreamSeekerTest {
    private val log = mutableListOf<String>()
    private val asked = mutableListOf<CompletableDeferred<ConvertedStart>>()
    private var playerAt = 0L

    private val host = object : StreamSeeker.Host {
        override suspend fun startOf(session: PlaybackSession, targetMs: Long): ConvertedStart {
            log += "ask $targetMs"
            return CompletableDeferred<ConvertedStart>().also { asked += it }.await()
        }

        override fun address(url: String) = url.takeIf { it.startsWith("/") }?.let { "http://192.168.1.20:3750$it" }

        override fun open(session: PlaybackSession, address: String) {
            log += "open $address"
            playerAt = 0
        }

        override fun seekInFile(targetMs: Long) { log += "file $targetMs" }
        override fun onTarget(targetMs: Long) = Unit
        override fun onSeek(fromMs: Long, toMs: Long) { log += "seek $fromMs to $toMs" }
        override fun onOpened() { log += "opened" }
        override fun onFailed(error: ApiException?) { log += "failed ${error?.message}" }
    }

    private fun TestScope.seeker() = StreamSeeker(this, { playerAt }, { 5_000 }, host)

    private fun TestScope.answer(n: Int, startMs: Long, url: String = "/s$n") {
        asked[n].complete(ConvertedStart(startMs, url))
        runCurrent()
    }

    @Test
    fun aDirectFileSeeksInThePlayer() = runTest {
        val s = seeker()
        playerAt = 1_000
        s.seekTo(4_000)
        assertEquals(listOf("file 4000"), log)
        assertFalse(s.reloading)
        assertEquals(1_000L, s.shownPosition())
    }

    @Test
    fun aConvertedSeekReportsBeforeItOpensTheNewStream() = runTest {
        val s = seeker()
        s.openConverted(convertedSession(more = ""","resume_position_ms":60000"""))
        runCurrent()
        assertTrue(s.reloading)
        assertEquals("the bar waits at the resume point", 60_000L, s.shownPosition())
        answer(0, 58_000)
        playerAt = 2_000
        assertEquals(60_000L, s.position())
        s.seekTo(300_000)
        runCurrent()
        answer(1, 298_000)
        assertEquals(
            listOf(
                "ask 60000", "open http://192.168.1.20:3750/s0", "opened",
                "ask 300000", "seek 60000 to 298000", "open http://192.168.1.20:3750/s1", "opened",
            ),
            log,
        )
        assertFalse(s.reloading)
        assertEquals(298_000L, s.shownPosition())
    }

    @Test
    fun theNewestSeekWinsHoweverTheAnswersArrive() = runTest {
        val s = seeker()
        s.openConverted(convertedSession())
        runCurrent()
        answer(0, 0)
        s.seekTo(100_000)
        runCurrent()
        s.seekTo(200_000)
        runCurrent()
        log.clear()
        answer(2, 199_000)
        answer(1, 99_000)
        assertEquals(listOf("seek 0 to 199000", "open http://192.168.1.20:3750/s2", "opened"), log)
        assertEquals(199_000L, s.position())
    }

    @Test
    fun nothingOpensAfterACancelAndThePlaceIsKeptForRetry() = runTest {
        val s = seeker()
        s.openConverted(convertedSession(more = ""","resume_position_ms":60000"""))
        runCurrent()
        s.cancel()
        answer(0, 58_000)
        assertEquals(listOf("ask 60000"), log)
        assertFalse(s.reloading)
        assertEquals(60_000L, s.shownPosition())
        s.reset()
        assertEquals(0L, s.shownPosition())
    }

    @Test
    fun aServerThatDoesNotAnswerIsAFailureAtTheTarget() = runTest {
        val s = seeker()
        s.openConverted(convertedSession())
        runCurrent()
        asked[0].completeExceptionally(ApiException.BadResponse("gone"))
        runCurrent()
        assertEquals("failed gone", log.last())
        s.seekTo(90_000)
        runCurrent()
        answer(1, 90_000, url = "nowhere")
        assertEquals("failed null", log.last())
        assertEquals(90_000L, s.shownPosition())
    }
}
