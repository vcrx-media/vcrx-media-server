package io.github.pete_builds.vcrx.player

import io.github.pete_builds.vcrx.net.ApiException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BurnSwitchTest {
    private class Session(val name: String, val burned: Long?, val playable: Boolean)

    private val running = mutableSetOf("first")
    private var screen = "first"
    private val refusals = mutableListOf<Pair<String?, Boolean>>()
    private val asked = mutableListOf<Long?>()
    private var answer = CompletableDeferred<Session>()
    private var stopped = false

    /** Holds the check of the session on screen until completed. */
    private var checking: CompletableDeferred<Unit>? = null

    /** Holds the stop of a session nothing will play until completed. */
    private var discarding: CompletableDeferred<Unit>? = null
    private var made = 0

    private val switch = BurnSwitch<Session>(
        scope = CoroutineScope(Dispatchers.Unconfined),
        alive = {
            checking?.await()
            if (stopped) throw ApiException.Http(410, "session_terminated", "stopped")
        },
        request = { track ->
            asked += track
            answer = CompletableDeferred()
            answer.await()
        },
        burnedIn = { it.burned },
        playable = { it.playable },
        discard = {
            discarding?.await()
            running -= it.name
        },
        adopt = {
            running -= screen
            screen = it.name
        },
        refused = { why, dead -> refusals += (why as? ApiException.Http)?.code to dead },
    )

    /** The server answers the request that is out. */
    private fun answer(burned: Long? = asked.last(), playable: Boolean = true) {
        val s = Session("s${++made}", burned, playable)
        running += s.name
        answer.complete(s)
    }

    private fun refuse(code: String = "busy") {
        answer.completeExceptionally(ApiException.Http(503, code, "no"))
    }

    @Test
    fun aPickAsksAndTheNewSessionReplacesTheOld() {
        switch.pick(7)
        assertEquals("first", screen)
        assertEquals(7L, switch.selected)
        assertTrue(switch.asking)
        answer()
        assertEquals("s1", screen)
        assertEquals(setOf("s1"), running)
        assertEquals(7L, switch.shown)
        assertTrue(switch.loading)
        switch.played()
        assertFalse(switch.loading)
    }

    @Test
    fun aSecondPickWhileTheFirstIsAskedWins() {
        switch.pick(7)
        switch.pick(8)
        assertEquals(listOf<Long?>(7), asked)
        assertEquals(8L, switch.selected)
        answer(7)
        assertEquals("first", screen)
        assertEquals(listOf<Long?>(7, 8), asked)
        answer()
        assertEquals("s2", screen)
        assertEquals(setOf("s2"), running)
    }

    @Test
    fun pickingBackToWhatIsOnScreenKeepsIt() {
        switch.pick(7)
        switch.pick(null)
        answer(7)
        assertEquals(listOf<Long?>(7), asked)
        assertEquals("first", screen)
        assertEquals(setOf("first"), running)
        assertNull(switch.selected)
        assertFalse(switch.asking)
    }

    @Test
    fun aRefusalKeepsWhatPlays() {
        switch.pick(7)
        refuse()
        assertEquals("first", screen)
        assertNull(switch.selected)
        assertEquals(listOf("busy" to false), refusals.toList())
        switch.pick(7)
        answer()
        assertEquals("s1", screen)
    }

    @Test
    fun aRefusalOfAnOvertakenPickIsNotShown() {
        switch.pick(7)
        switch.pick(8)
        refuse()
        assertTrue(refusals.isEmpty())
        answer()
        assertEquals(8L, switch.shown)
    }

    @Test
    fun anAnswerWithoutTheTrackIsNotPlayed() {
        switch.pick(7)
        answer(burned = null)
        assertEquals("first", screen)
        assertEquals(setOf("first"), running)
        assertEquals(listOf<Pair<String?, Boolean>>(null to false), refusals.toList())
    }

    @Test
    fun leavingWhileAskedStopsTheSessionThatArrives() {
        switch.pick(7)
        switch.close()
        answer()
        assertEquals("first", screen)
        assertEquals(setOf("first"), running)
        assertTrue(refusals.isEmpty())
        switch.pick(8)
        assertEquals(listOf<Long?>(7), asked)
    }

    @Test
    fun upNextDuringASwitchWithAPickWaitingAsksNothingMore() {
        switch.pick(7)
        switch.pick(8)
        switch.close()
        answer(7)
        assertEquals(listOf<Long?>(7), asked)
        assertEquals(setOf("first"), running)
    }

    @Test
    fun leavingDuringTheCheckAsksForNothing() {
        val check = CompletableDeferred<Unit>()
        checking = check
        switch.pick(7)
        switch.close()
        check.complete(Unit)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aPickOvertakenDuringTheCheckIsNotAskedFor() {
        val check = CompletableDeferred<Unit>()
        checking = check
        switch.pick(7)
        switch.pick(8)
        check.complete(Unit)
        assertEquals(listOf<Long?>(8), asked)
    }

    @Test
    fun aSessionThisAppCannotPlayLeavesTheScreenAlone() {
        switch.pick(7)
        answer(playable = false)
        assertEquals("first", screen)
        assertEquals(setOf("first"), running)
        assertNull(switch.shown)
        assertNull(switch.selected)
        assertFalse(switch.loading)
        assertEquals(listOf<Pair<String?, Boolean>>(null to false), refusals.toList())
        switch.pick(7)
        assertEquals(listOf<Long?>(7, 7), asked)
    }

    @Test
    fun anUnplayableSessionForADeadStreamSaysItIsDead() {
        switch.pick(7)
        answer()
        switch.failed()
        answer(playable = false)
        assertEquals(setOf("s1"), running)
        assertEquals(listOf<Pair<String?, Boolean>>(null to true), refusals.toList())
    }

    @Test
    fun aPickWhileAnUnplayableSessionIsStoppedOvertakesItsRefusal() {
        switch.pick(7)
        answer()
        switch.failed()
        val stop = CompletableDeferred<Unit>()
        discarding = stop
        answer(playable = false)
        switch.pick(8)
        stop.complete(Unit)
        assertTrue(refusals.isEmpty())
        assertEquals(listOf<Long?>(7, null, 8), asked)
        answer()
        assertEquals("s3", screen)
        assertEquals(setOf("s3"), running)
    }

    @Test
    fun leavingWhileAnUnplayableSessionIsStoppedSaysNothing() {
        switch.pick(7)
        val stop = CompletableDeferred<Unit>()
        discarding = stop
        answer(playable = false)
        switch.close()
        stop.complete(Unit)
        assertTrue(refusals.isEmpty())
        assertEquals(setOf("first"), running)
    }

    @Test
    fun aStoppedStreamIsNeverReplaced() {
        stopped = true
        switch.pick(7)
        assertTrue(asked.isEmpty())
        assertEquals(listOf("session_terminated" to true), refusals.toList())
        stopped = false
        switch.pick(8)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun aStopWhileAskedTakesTheNewSessionWithIt() {
        switch.pick(7)
        stopped = true
        answer()
        assertEquals("first", screen)
        assertEquals(setOf("first"), running)
        assertEquals(listOf("session_terminated" to true), refusals.toList())
    }

    @Test
    fun aBurnThatNeverPlaysGivesWayToNoSubtitle() {
        switch.pick(7)
        answer()
        assertTrue(switch.failed())
        assertEquals(listOf<Long?>(7, null), asked)
        answer()
        assertEquals("s2", screen)
        assertEquals(setOf("s2"), running)
        assertNull(switch.shown)
        // That one failing too is the viewer's to see.
        assertFalse(switch.failed())
    }

    @Test
    fun aSecondFailureWhileTheReplacementIsAskedForIsCoveredToo() {
        switch.pick(7)
        answer()
        assertTrue(switch.failed())
        assertTrue(switch.failed())
        answer()
        assertEquals("s2", screen)
        assertEquals(setOf("s2"), running)
        assertEquals(listOf<Long?>(7, null), asked)
    }

    @Test
    fun afterARefusedReplacementAFailureIsShown() {
        switch.pick(7)
        answer()
        switch.failed()
        refuse()
        assertFalse(switch.failed())
    }

    @Test
    fun whenNothingCanBeHadTheFailureIsShown() {
        switch.pick(7)
        answer()
        switch.failed()
        refuse()
        assertEquals(listOf("busy" to true), refusals.toList())
    }

    @Test
    fun aFailureAfterItPlayedIsNotTakenOver() {
        switch.pick(7)
        answer()
        switch.played()
        assertFalse(switch.failed())
        assertEquals(listOf<Long?>(7), asked)
    }

    @Test
    fun aPickWhileTheNewStreamLoadsReplacesItAndCoversItsFailure() {
        switch.pick(7)
        answer()
        switch.pick(8)
        assertTrue(switch.failed())
        answer()
        assertEquals("s2", screen)
        assertEquals(setOf("s2"), running)
        assertEquals(listOf<Long?>(7, 8), asked)
    }

    @Test
    fun pickingTheDeadTracksPredecessorStillAsks() {
        switch.pick(7)
        answer()
        switch.pick(8)
        switch.failed()
        switch.pick(7)
        answer(8)
        assertEquals(listOf<Long?>(7, 8, 7), asked)
        answer()
        assertEquals("s3", screen)
        assertEquals(setOf("s3"), running)
    }
}
