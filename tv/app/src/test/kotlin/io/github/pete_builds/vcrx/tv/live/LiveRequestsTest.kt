package io.github.pete_builds.vcrx.tv.live

import io.github.pete_builds.vcrx.tv.net.LiveWatch
import kotlinx.coroutines.CompletableDeferred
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
            { id, _ -> log += "watch $id"; LiveWatch("run2", "/p") },
            { id, run -> slowLeave.await(); log += "leave $id $run" },
        )
        // Back closes the right half, then Right opens the same channel again at once.
        requests.leave(7, "run1")
        val ticket = requests.watch(7)
        runCurrent()
        assertEquals("the watch waits for the leave", emptyList<String>(), log)
        slowLeave.complete(Unit)
        assertEquals(LiveWatch("run2", "/p"), ticket.await())
        assertEquals(listOf("leave 7 run1", "watch 7"), log)
    }

    @Test
    fun aHalfClosedMidWatchGivesItBackBeforeTheChannelOpensAgain() = runTest {
        val log = mutableListOf<String>()
        val slowWatch = CompletableDeferred<Unit>()
        var runs = 0
        val requests = LiveRequests(
            backgroundScope,
            { id, _ -> slowWatch.await(); runs++; log += "watch $id run$runs"; LiveWatch("run$runs", "/p") },
            { id, run -> log += "leave $id $run" },
        )
        // Right opens channel 7; Back closes it before the server answers; Right opens 7 again.
        val first = requests.watch(7)
        runCurrent() // the watch has gone to the server and waits for its answer
        first.drop()
        first.drop() // surfing away and then closing drop it twice: one leave
        assertTrue("its answer is not to be played", first.isDropped)
        val second = requests.watch(7)
        slowWatch.complete(Unit)
        assertEquals("run2", second.await().run)
        assertEquals(listOf("watch 7 run1", "leave 7 run1", "watch 7 run2"), log)
    }

    @Test
    fun aWatchDroppedBeforeItWasSentIsNeverSent() = runTest {
        val log = mutableListOf<String>()
        val slowLeave = CompletableDeferred<Unit>()
        val requests = LiveRequests(
            backgroundScope,
            { id, _ -> log += "watch $id"; LiveWatch("run1", "/p") },
            { id, run -> slowLeave.await(); log += "leave $id $run" },
        )
        // A slow leave holds the queue; a half opens on 5 and closes before its watch goes.
        requests.leave(9, "old")
        val ticket = requests.watch(5)
        ticket.drop()
        slowLeave.complete(Unit)
        assertTrue(runCatching { ticket.await() }.isFailure)
        runCurrent()
        assertEquals("no watch and no leave for 5", listOf("leave 9 old"), log)
    }

    @Test
    fun theSecondPictureAsksForSplitScreenSize() = runTest {
        val asked = mutableListOf<String>()
        val requests = LiveRequests(backgroundScope, { id, small -> asked += "$id small=$small"; LiveWatch("r", "/p") }, { _, _ -> })
        requests.watch(3).await()
        requests.watch(4, small = true).await()
        assertEquals(listOf("3 small=false", "4 small=true"), asked)
    }

    @Test
    fun aFailedWatchSaysSoAndTheQueueGoesOn() = runTest {
        val log = mutableListOf<String>()
        val requests = LiveRequests(
            backgroundScope,
            { _, _ -> error("every live stream is in use") },
            { id, _ -> log += "leave $id" },
        )
        val ticket = requests.watch(3)
        val failed = runCatching { ticket.await() }
        assertTrue(failed.exceptionOrNull()?.message.orEmpty().contains("in use"))
        // Dropping a failed watch has nothing to give back, and the next request still goes.
        ticket.drop()
        requests.leave(4, "run1")
        runCurrent()
        assertEquals(listOf("leave 4"), log)
    }
}
