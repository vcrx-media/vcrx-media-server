package io.github.pete_builds.vcrx.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionGateTest {
    @Test
    fun aRefreshFromBeforeASwitchPublishesNothing() = runBlocking {
        val gate = SessionGate()
        var me: String? = null
        var kid: Boolean? = null
        // A refresh for the adult: it notes the session, then waits on the server.
        val adultAnswer = CompletableDeferred<Pair<String, Boolean>>()
        val adultRefresh = launch {
            val session = gate.begin()
            val (who, isKid) = adultAnswer.await()
            gate.publish(session) {
                me = who
                kid = isKid
            }
        }
        yield()
        // Meanwhile the household switches to the kid, whose own refresh answers first.
        gate.bump()
        val kidSession = gate.begin()
        assertTrue(gate.publish(kidSession) {
            me = "kid"
            kid = true
        })
        // The adult's answer arrives late: it must not land.
        adultAnswer.complete("adult" to false)
        adultRefresh.join()
        assertEquals("kid", me)
        assertEquals(true, kid)
    }

    @Test
    fun theGenerationMovesOnEachSwitch() {
        val gate = SessionGate()
        val before = gate.generation.value
        val token = gate.begin()
        gate.bump()
        assertEquals(before + 1, gate.generation.value)
        assertFalse(gate.publish(token) { throw AssertionError("stale write") })
        assertTrue(gate.publish(gate.begin()) {})
    }

    /** Two refreshes overlap in one session, with a rating cap added between them (#187). */
    @Test
    fun anOlderAnswerNeverReplacesANewerOne() {
        val gate = SessionGate()
        var capped: Boolean? = null
        val before = gate.begin()
        val after = gate.begin()
        assertTrue(gate.publish(after) { capped = true })
        assertFalse(gate.publish(before) { capped = false })
        assertEquals(true, capped)
        // In order, both land.
        assertTrue(gate.publish(gate.begin()) { capped = false })
        assertEquals(false, capped)
    }

    @Test
    fun aFailureNeverUndoesANewerAnswerNorBlocksAnOlderOne() {
        val gate = SessionGate()
        var online: Boolean? = null
        val slow = gate.begin()
        val quick = gate.begin()
        assertTrue(gate.publish(quick) { online = true })
        gate.publishFailure(slow) { online = false }
        assertEquals(true, online)
        val first = gate.begin()
        gate.publishFailure(gate.begin()) { online = false }
        assertEquals(false, online)
        assertTrue(gate.publish(first) { online = true })
        val older = gate.begin()
        gate.publishFailure(gate.begin()) { online = true }
        gate.publishFailure(older) { online = false }
        assertEquals(true, online)
        val old = gate.begin()
        gate.bump()
        gate.publishFailure(old) { throw AssertionError("another session") }
    }

    @Test
    fun aLostRefreshDoesNotHoldBackTheOneBefore() {
        val gate = SessionGate()
        val first = gate.begin()
        gate.begin() // never answered
        assertTrue(gate.publish(first) {})
    }
}
