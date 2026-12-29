package io.github.pete_builds.vcrx.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class KeepingTest {
    private fun tape(id: Long, positionMs: Long = 0) =
        Item(id = id, kind = "movie", title = "Tape $id", genres = listOf("Drama"), watch = WatchState(positionMs = positionMs))

    @Test
    fun anUnchangedTitleKeepsItsObjectAndTheNewOrderStands() {
        val shown = listOf(tape(1), tape(2), tape(3))
        val sent = listOf(tape(4), tape(3), tape(1, positionMs = 60_000))
        val next = sent.keeping(shown)
        assertEquals(sent, next)
        assertSame(shown[2], next[1])
        assertSame(sent[2], next[2])
    }

    @Test
    fun aRowIsKeptWholeOrOnlyItsUnchangedTitlesAre() {
        val shown = listOf(HomeRow("continue", "Continue Watching", items = listOf(tape(1), tape(2))), HomeRow("recent", "Recently added", items = listOf(tape(1))))
        val sent = listOf(HomeRow("continue", "Continue Watching", items = listOf(tape(2, positionMs = 60_000), tape(1))), HomeRow("recent", "Recently added", items = listOf(tape(1))), HomeRow("new", "New", items = listOf(tape(2))))
        val next = sent.keepingRows(shown)
        assertEquals(sent, next)
        assertSame(shown[1], next[1])
        assertSame(shown[0].items[0], next[0].items[1])
        assertNotSame(shown[0].items[1], next[0].items[0])
    }
}
