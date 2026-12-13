package io.github.pete_builds.vcrx.tv.live

import io.github.pete_builds.vcrx.tv.net.LiveWatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Both halves of split screen are one viewer to the server, so a leave that
 * landed after a later watch of the same channel would stop the new picture.
 */
class LiveRequestsTest {
    @Test
    fun aLeaveReachesTheServerBeforeAWatchAskedForAfterIt() = runTest {
        val log = mutableListOf<String>()
        val slowLeave = CompletableDeferred<Unit>()
        val requests = LiveRequests(
            backgroundScope,
            { id -> log += "watch $id"; LiveWatch("run2", "/p") },
            { id, run -> slowLeave.await(); log += "leave $id $run" },
        )
        // Back closes the right half, then Right opens the same channel again at once.
        requests.leave(7, "run1")
        val watched = async { requests.watch(7) }
        runCurrent()
        assertEquals("the watch waits for the leave", emptyList<String>(), log)
        slowLeave.complete(Unit)
        assertEquals(LiveWatch("run2", "/p"), watched.await())
        assertEquals(listOf("leave 7 run1", "watch 7"), log)
    }

    @Test
    fun aFailedWatchSaysSoAndTheQueueGoesOn() = runTest {
        val log = mutableListOf<String>()
        val requests = LiveRequests(
            backgroundScope,
            { error("every live stream is in use") },
            { id, _ -> log += "leave $id" },
        )
        val failed = runCatching { requests.watch(3) }
        assertTrue(failed.exceptionOrNull()?.message.orEmpty().contains("in use"))
        requests.leave(3, "run1")
        runCurrent()
        assertEquals(listOf("leave 3"), log)
    }

    @Test
    fun leavesAskedForBeforeCloseAreStillSent() = runTest {
        val log = mutableListOf<String>()
        val requests = LiveRequests(backgroundScope, { LiveWatch("r", "/p") }, { id, _ -> log += "leave $id" })
        // The player closing: both halves give their channels back, then the queue closes.
        requests.leave(1, "a")
        requests.leave(2, "b")
        requests.close()
        runCurrent()
        assertEquals(listOf("leave 1", "leave 2"), log)
    }
}
