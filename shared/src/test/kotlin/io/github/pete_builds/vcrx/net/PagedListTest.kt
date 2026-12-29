package io.github.pete_builds.vcrx.net

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A list the server pages by offset, read while it changes. */
class PagedListTest {
    private var there = (1L..10L).toList()
    private var down = false
    private val asked = mutableListOf<Int>()
    private val list = PagedList<Long>({ it }) { offset ->
        if (down) throw IOException("no route")
        asked += offset
        there.drop(offset).take(4) to there.size
    }

    private fun more() = runBlocking { list.loadMore() }

    private fun toTheEnd() {
        repeat(20) { more() }
        assertTrue(list.complete)
    }

    @Test
    fun aPageStartsAtTheLastItemHeldAndNothingIsAskedPastTheEnd() {
        toTheEnd()
        assertEquals(there, list.items)
        assertEquals(listOf(0, 3, 6), asked)
    }

    @Test
    fun anEmptyListIsOneRequest() {
        there = emptyList()
        toTheEnd()
        assertEquals(emptyList<Long>(), list.items)
        assertEquals(listOf(0), asked)
    }

    @Test
    fun anItemAddedAboveIsShownAndNoneIsRepeated() {
        more()
        there = listOf(99L) + there
        toTheEnd()
        assertEquals(there, list.items)
    }

    @Test
    fun anItemRemovedAboveMakesNoOtherOneMissing() {
        more()
        there = there - 2L
        toTheEnd()
        assertEquals(there, list.items)
    }

    // The total stays the same, so only the place of the last item shows it.
    @Test
    fun oneRemovedAboveAndOneAddedBelow() {
        more()
        there = there - 2L + 99L
        toTheEnd()
        assertEquals(there, list.items)
    }

    @Test
    fun theLastItemHeldIsRemoved() {
        more()
        there = there - 4L
        toTheEnd()
        assertEquals(there, list.items)
    }

    @Test
    fun aFailedPageLeavesTheListAndIsNotTheEnd() {
        more()
        down = true
        assertThrows(IOException::class.java) { more() }
        assertEquals(listOf(1L, 2L, 3L, 4L), list.items)
        assertFalse(list.complete)
        down = false
        toTheEnd()
        assertEquals(there, list.items)
    }

    @Test
    fun readsAsFarAsAsked() {
        runBlocking { list.read(6) }
        assertEquals((1L..8L).toList(), list.items)
        assertFalse(list.complete)
    }

    // A total the pages never reach must not hold the end open for ever.
    @Test
    fun aTotalThatIsNeverReachedEnds() {
        val wrong = PagedList<Long>({ it }) { offset -> there.drop(offset).take(4) to 50 }
        runBlocking { repeat(20) { wrong.loadMore() } }
        assertTrue(wrong.complete)
        assertEquals(there, wrong.items)
    }
}
