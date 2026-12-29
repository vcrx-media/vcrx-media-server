package io.github.pete_builds.vcrx.tv.ui.browse

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Favourite writes: one per channel at a time, rapid holds folded into the newest state. */
@OptIn(ExperimentalCoroutinesApi::class)
class FavouriteWritesTest {
    /** A server whose answers the test lets through one at a time. */
    private class Server(scope: TestScope, private val refuse: Boolean = false, private val refuseOff: Boolean = refuse) {
        val calls = mutableListOf<Pair<Long, Boolean>>()
        val failed = mutableListOf<Pair<Long, Boolean>>()
        private val waiting = ArrayDeque<CompletableDeferred<Unit>>()
        private val inFlight = HashMap<Long, Int>()
        var most = 0
        val writes = FavouriteWrites(scope, send = { id, on ->
            calls += id to on
            val n = (inFlight[id] ?: 0) + 1
            inFlight[id] = n
            most = maxOf(most, n)
            val gate = CompletableDeferred<Unit>()
            waiting += gate
            gate.await()
            inFlight[id] = n - 1
            if (if (on) refuse else refuseOff) error("refused")
        }, failed = { id, on -> failed += id to on }, idle = { idles++ })
        var idles = 0

        fun answer() = waiting.removeFirst().complete(Unit)
        val pending get() = waiting.size
    }

    @Test
    fun oneWriteAtATimeAndHoldsFoldIntoTheNewest() = runTest {
        val s = Server(this)
        s.writes.set(1, true)
        runCurrent()
        // Three more holds while the first write is out: nothing more is sent yet.
        s.writes.set(1, false)
        s.writes.set(1, true)
        s.writes.set(1, false)
        runCurrent()
        assertEquals(listOf(1L to true), s.calls)
        s.answer()
        runCurrent()
        // The newest state, once.
        assertEquals(listOf(1L to true, 1L to false), s.calls)
        s.answer()
        runCurrent()
        assertEquals(2, s.calls.size)
        assertEquals(1, s.most)
        assertEquals(0, s.pending)
    }

    @Test
    fun holdsBackToWhatWasSentSendNothingMore() = runTest {
        val s = Server(this)
        s.writes.set(1, true)
        runCurrent()
        s.writes.set(1, false)
        s.writes.set(1, true)
        s.answer()
        runCurrent()
        assertEquals(listOf(1L to true), s.calls)
    }

    @Test
    fun otherChannelsDoNotWait() = runTest {
        val s = Server(this)
        s.writes.set(1, true)
        s.writes.set(2, true)
        runCurrent()
        assertEquals(listOf(1L to true, 2L to true), s.calls)
        s.answer()
        s.answer()
        runCurrent()
    }

    @Test
    fun aRefusalPutsBackWhatWasThere() = runTest {
        val s = Server(this, refuse = true)
        s.writes.set(1, true)
        s.writes.set(2, false)
        runCurrent()
        s.answer()
        s.answer()
        runCurrent()
        assertEquals(listOf(1L to false, 2L to true), s.failed)
    }

    /** Two holds, both refused: the screen shows the second one's state, which is the server's too. */
    @Test
    fun aHoldAndBackBothRefusedChangeNothing() = runTest {
        for (first in listOf(true, false)) {
            val s = Server(this, refuse = true)
            s.writes.set(1, first)
            runCurrent()
            s.writes.set(1, !first)
            s.answer()
            runCurrent()
            assertEquals(listOf(1L to first, 1L to !first), s.calls)
            s.answer()
            runCurrent()
            assertEquals(emptyList<Pair<Long, Boolean>>(), s.failed)
            assertTrue(s.writes.isIdle)
        }
    }

    @Test
    fun aRefusalAfterAWriteThatWorkedPutsThatBack() = runTest {
        val s = Server(this, refuse = false, refuseOff = true)
        s.writes.set(1, true)
        runCurrent()
        s.writes.set(1, false)
        s.answer()
        runCurrent()
        s.answer()
        runCurrent()
        assertEquals(listOf(1L to true), s.failed)
    }

    @Test
    fun aReloadDoesNotOverwriteAChangeMadeOrOnItsWay() = runTest {
        val s = Server(this)
        val quiet = s.writes.mark()
        assertTrue(s.writes.current(quiet))
        // A hold after the reload began: its answer may predate the change.
        s.writes.set(1, true)
        runCurrent()
        assertFalse(s.writes.current(quiet))
        // A reload begun while a write is out: not even once the write lands.
        val during = s.writes.mark()
        s.answer()
        runCurrent()
        assertFalse(s.writes.current(during))
        // A reload begun with nothing out and nothing since: its answer stands.
        assertTrue(s.writes.current(s.writes.mark()))
    }

    /** #197: idle is called once the last write in flight ends, so a dropped favourites read can be done again. */
    @Test
    fun idleWhenTheLastWriteEnds() = runTest {
        val s = Server(this)
        s.writes.set(1, true)
        s.writes.set(2, true)
        runCurrent()
        assertFalse(s.writes.isIdle)
        s.answer()
        runCurrent()
        assertEquals(0, s.idles) // channel 2 still on its way
        s.answer()
        runCurrent()
        assertEquals(1, s.idles)
        assertTrue(s.writes.isIdle)
    }
}
