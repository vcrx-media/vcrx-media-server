package io.github.pete_builds.vcrx.tv.motion

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test
    fun `each title sits somewhere else than the one before`() {
        for (n in 0..12) assertNotEquals(Motion.corner(n), Motion.corner(n + 1))
        assertEquals(Motion.Corner.entries.toSet(), (0..3).map(Motion::corner).toSet())
    }

    @Test
    fun `a picture always moves and never shows an edge`() {
        for (n in 0..7) {
            val d = Motion.drift(n)
            assertNotEquals(d.fromScale, d.toScale)
            assertNotEquals(d.fromX, d.toX)
            assertNotEquals(d.fromY, d.toY)
            for ((scale, x, y) in listOf(Triple(d.fromScale, d.fromX, d.fromY), Triple(d.toScale, d.toX, d.toY))) {
                assertTrue(abs(x) <= (scale - 1) / 2)
                assertTrue(abs(y) <= (scale - 1) / 2)
            }
        }
        assertNotEquals(Motion.drift(0).toX, Motion.drift(1).toX)
    }

    @Test
    fun `a wandering box keeps moving inside the screen`() {
        var before = -1f
        for (second in 0L..600L) {
            val at = Motion.wander(second * 1000, span = 1920f, box = 400f, perSecond = 23f, start = 100f)
            assertTrue(at in 0f..1520f)
            assertNotEquals(before, at)
            before = at
        }
        assertEquals(0f, Motion.wander(9_000, span = 100f, box = 400f, perSecond = 23f, start = 0f))
    }

    @Test
    fun `every picture comes before any comes again, and none twice running`() {
        repeat(50) { seed ->
            val deck = Motion.Deck(listOf(1, 2, 3, 4), Random(seed))
            val run = List(40) { deck.next() }
            run.chunked(4).forEach { assertEquals(listOf(1, 2, 3, 4), it.map { n -> n!! }.sorted()) }
            run.zipWithNext().forEach { (a, b) -> assertNotEquals(a, b) }
        }
        assertNull(Motion.Deck(emptyList<Int>(), Random(1)).next())
    }

    @Test
    fun `what left the list is never given again, what joined it is`() {
        repeat(50) { seed ->
            val deck = Motion.Deck(listOf(1, 2, 3, 4), Random(seed))
            val first = deck.next()!!
            deck.replace(listOf(1, 2, 5))
            val rest = List(9) { deck.next()!! }
            assertTrue(rest.all { it in listOf(1, 2, 5) })
            assertTrue(5 in rest.take(3))
            assertTrue(first !in rest.take(1))
        }
        val deck = Motion.Deck(listOf(1, 2), Random(1))
        deck.next()
        deck.replace(emptyList())
        assertNull(deck.next())
    }
}
