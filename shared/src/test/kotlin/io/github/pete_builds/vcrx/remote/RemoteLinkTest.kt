package io.github.pete_builds.vcrx.remote

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ServerEvent
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RemoteLinkTest {
    private val opened = mutableListOf<Long>()
    private val live = mutableListOf<Boolean>()

    /** Adds nothing, so the waits are exact. */
    private val even = object : Random() {
        override fun nextBits(bitCount: Int) = 0
        override fun nextLong(until: Long) = 0L
    }

    private fun TestScope.link(stream: (attempt: Int) -> Flow<ServerEvent>) =
        RemoteLink({ opened += currentTime; stream(opened.size) }, { live += it }, even)

    private fun down(): Nothing = throw ApiException.Unreachable(IOException("down"))

    @Test
    fun itWaitsLongerEachTimeAndStartsOverOnceItWorked() = runTest {
        val link = link { n -> flow { if (n == 8) emit(ServerEvent("ping", "{}")) else down() } }
        val job = launch { link.run { } }
        advanceTimeBy(100_000)
        // 1, 2, 4, 8, 16, 30, 30 seconds apart; the eighth worked, so 1 again.
        assertEquals(listOf(0L, 1, 3, 7, 15, 31, 61, 91, 92, 94, 98).map { it * 1000 }, opened)
        job.cancel()
    }

    @Test
    fun theServersClockOnlyMovesForwardUntilTheConnectionIsLost() {
        var here = 100L
        val clock = ServerClock { here }
        clock.heard(5_000)
        assertEquals(5_000, clock.now())
        here += 8_000
        clock.heard(5_100) // held up on its way
        assertEquals(13_000, clock.now())
        clock.heard(13_050) // the first one was slow itself
        assertEquals(13_050, clock.now())
        clock.lost()
        clock.heard(2_000) // a server whose clock was set back
        assertEquals(2_000, clock.now())
    }

    @Test
    fun aSignInThatIsOverOrAServerWithoutTheRemoteIsFinal() = runTest {
        for (e in listOf(ApiException.Unauthorized("gone"), ApiException.Http(404, "not_found", ""), ApiException.Http(403, "accounts_only", ""))) {
            opened.clear()
            link { flow { throw e } }.run { }
            assertEquals(1, opened.size)
        }
        assertTrue(live.none { it })
    }

    /** As when remote control is turned off, or the app leaves the screen. */
    @Test
    fun oneThatIsStoppedIsNoLongerLive() = runTest {
        val link = link {
            flow {
                emit(ServerEvent("ping", ""))
                awaitCancellation()
            }
        }
        val job = launch { link.run { } }
        runCurrent()
        assertEquals(listOf(true), live)
        job.cancel()
        runCurrent()
        assertEquals(listOf(true, false), live)
    }

    @Test
    fun aFullServerIsLeftAloneForLonger() = runTest {
        val link = link {
            flow {
                delay(1_000)
                throw ApiException.Http(503, "too_many_streams", "")
            }
        }
        val job = launch { link.run { } }
        advanceTimeBy(500)
        link.retryNow() // the network came back, and then the server said it is full
        advanceTimeBy(10_000)
        link.retryNow()
        advanceTimeBy(20_000)
        assertEquals(1, opened.size)
        advanceTimeBy(1_000)
        assertEquals(2, opened.size)
        job.cancel()
    }

    /** Turned off and on again at once: the old one's end is not the new one's. */
    @Test
    fun aNewStartWaitsUntilTheOldOneHasEnded() = runTest {
        val link = link {
            flow {
                emit(ServerEvent("ping", ""))
                try {
                    awaitCancellation()
                } finally {
                    withContext(NonCancellable) { delay(1_000) }
                }
            }
        }
        val old = launch { link.run { } }
        runCurrent()
        old.cancel()
        val new = launch { link.run { } }
        advanceTimeBy(2_000)
        assertEquals(listOf(true, false, true), live)
        new.cancel()
    }

    @Test
    fun theNetworkComingBackCutsTheWaitShort() = runTest {
        val link = link { n -> flow { if (n > 5) awaitCancellation() else down() } }
        val job = launch { link.run { } }
        advanceTimeBy(15_500)
        assertEquals(5, opened.size)
        link.retryNow()
        runCurrent()
        assertEquals(6, opened.size)
        job.cancel()
    }

    /** Wi-Fi returns while the last attempt is still running into its timeout. */
    @Test
    fun theNetworkComingBackDuringAnAttemptIsNotForgotten() = runTest {
        val link = link { n ->
            flow {
                if (n > 5) awaitCancellation()
                delay(5_000)
                down()
            }
        }
        val job = launch { link.run { } }
        advanceTimeBy(36_000) // the fifth began at 35 s, and 16 s of waiting would follow it
        assertEquals(5, opened.size)
        link.retryNow()
        advanceTimeBy(5_000)
        assertEquals(listOf(0L, 6, 13, 22, 35, 40).map { it * 1000 }, opened)
        job.cancel()
    }

    /** The app came to the front while all was well: no reason to hurry when the server stops an hour later. */
    @Test
    fun aRequestFromWhenTheStreamWasOpenDoesNotCutALaterWait() = runTest {
        val link = link {
            flow {
                emit(ServerEvent("ping", ""))
                delay(10_000)
            }
        }
        val job = launch { link.run { } }
        advanceTimeBy(5_000)
        link.retryNow()
        advanceTimeBy(5_500)
        assertEquals(1, opened.size)
        advanceTimeBy(1_000)
        assertEquals(2, opened.size)
        job.cancel()
    }

    @Test
    fun anEventThisAppCannotReadEndsNothing() = runTest {
        val seen = mutableListOf<String>()
        val link = link {
            flow {
                emit(ServerEvent("odd", ""))
                emit(ServerEvent("ping", ""))
                awaitCancellation()
            }
        }
        val job = launch {
            link.run {
                seen += it.name
                if (it.name == "odd") throw SerializationException("new")
            }
        }
        runCurrent()
        assertEquals(listOf("odd", "ping"), seen)
        assertEquals(1, opened.size)
        job.cancel()
    }
}
