package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.WatchState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchNextRulesTest {
    private fun film(id: Long, position: Long = 60_000, played: Long? = 1_000) =
        Item(id = id, kind = "movie", title = "Film $id", runtimeMs = 90_000, hasPoster = true, hasBackdrop = true,
            watch = WatchState(positionMs = position, lastPlayedAt = played))

    private fun next(id: Long, played: Long? = null) =
        Item(id = id, kind = "episode", title = "Part $id", showTitle = "Invented Show", seasonNumber = 1, episodeNumber = 2,
            hasThumb = true, watch = WatchState(lastPlayedAt = played))

    private fun cards(vararg row: Item, published: List<Published> = emptyList()) =
        WatchNextRules.cards(row.toList(), "srv", 7, published, now = 5_000)

    private fun shown(card: Card, rowId: Long = card.itemId, visible: Boolean = true, picture: String? = "p") =
        Published(rowId, card.key, visible, card.print, card.engagedAt, picture, picture?.let { card.art })

    @Test
    fun `a card says whose it is, what it is and which picture`() {
        val (a, b) = cards(film(1), next(2))
        assertEquals("srv:7:1", a.key)
        assertEquals(false, a.episode)
        assertEquals("backdrop", a.art)
        assertEquals(90_000L, a.durationMs)
        assertEquals("Invented Show", b.title)
        assertEquals("Part 2", b.episodeTitle)
        assertEquals("thumb", b.art)
        assertNull(cards(film(3).copy(hasPoster = false, hasBackdrop = false)).single().art)
        assertEquals("poster", cards(film(3).copy(hasBackdrop = false)).single().art)
    }

    @Test
    fun `only films and episodes, each once`() {
        val row = cards(film(1), Item(id = 9, kind = "show", title = "Invented Show"), film(1))
        assertEquals(listOf(1L), row.map { it.itemId })
    }

    @Test
    fun `a title not started keeps the row's order and then its time`() {
        val first = cards(next(2))
        assertEquals(5_000L, first.single().engagedAt)
        val under = cards(film(1, played = 4_000), next(2, played = 100))
        assertEquals(listOf(4_000L, 3_999L), under.map { it.engagedAt })
        val again = WatchNextRules.cards(listOf(next(2)), "srv", 7, listOf(shown(first.single())), now = 9_000)
        assertEquals(5_000L, again.single().engagedAt)
    }

    @Test
    fun `an unchanged row writes nothing`() {
        val row = cards(film(1), next(2))
        val plan = WatchNextRules.plan(row, row.map { shown(it) }, emptyMap())
        assertTrue(plan.insert.isEmpty() && plan.update.isEmpty() && plan.delete.isEmpty())
    }

    @Test
    fun `finished or removed titles come off and new places are written`() {
        val (one, two) = cards(film(1), film(2))
        val moved = cards(film(1, position = 70_000)).single()
        val plan = WatchNextRules.plan(listOf(moved), listOf(shown(one), shown(two)), emptyMap())
        assertEquals(listOf(2L), plan.delete.map { it.rowId })
        assertEquals(listOf(moved), plan.update.map { it.second })
        assertTrue(plan.insert.isEmpty())
    }

    @Test
    fun `a missing picture is tried again, and a second row for a title goes`() {
        val card = cards(film(1)).single()
        val plan = WatchNextRules.plan(listOf(card), listOf(shown(card, picture = null), shown(card, rowId = 99)), emptyMap())
        assertEquals(listOf(99L), plan.delete.map { it.rowId })
        assertEquals(1, plan.update.size)
    }

    @Test
    fun `another artwork is fetched again, and remembered only once it arrives`() {
        val poster = cards(film(1).copy(hasBackdrop = false)).single()
        val wide = cards(film(1)).single()
        val row = shown(poster)
        assertEquals(listOf(wide), WatchNextRules.plan(listOf(wide), listOf(row), emptyMap()).update.map { it.second })
        assertTrue(WatchNextRules.needsPicture(row, wide))
        assertFalse(WatchNextRules.needsPicture(row, poster))
        assertEquals("backdrop", WatchNextRules.heldArt(row, wide, fetched = true))
        assertEquals("poster", WatchNextRules.heldArt(row, wide, fetched = false))
        assertNull(WatchNextRules.heldArt(null, wide, fetched = false))
        assertNull(WatchNextRules.heldArt(row, wide.copy(art = null), fetched = false))
        // Still a poster on the row: asked for again next time, though nothing else changed.
        val after = shown(wide).copy(art = "poster")
        assertEquals(1, WatchNextRules.plan(listOf(wide), listOf(after), emptyMap()).update.size)
    }

    @Test
    fun `rows published for somebody else come off`() {
        val theirs = WatchNextRules.cards(listOf(film(1)), "srv", 8, emptyList(), 5_000).single()
        val mine = cards(film(1)).single()
        val plan = WatchNextRules.plan(listOf(mine), listOf(shown(theirs, rowId = 40)), emptyMap())
        assertEquals(listOf(40L), plan.delete.map { it.rowId })
        assertEquals(listOf(mine), plan.insert)
    }

    @Test
    fun `a card the person removed stays away until they play it again`() {
        val card = cards(film(1, played = 1_000)).single()
        val removed = WatchNextRules.plan(listOf(card), listOf(shown(card, visible = false)), emptyMap())
        assertTrue(removed.insert.isEmpty() && removed.update.isEmpty() && removed.delete.isEmpty())
        assertEquals(mapOf(card.key to 1_000L), removed.dismissed)

        // Still away after the row was taken down and filled again.
        val kept = WatchNextRules.keepDismissals(listOf(shown(card, visible = false)), emptyMap())
        assertTrue(WatchNextRules.plan(listOf(card), emptyList(), kept).insert.isEmpty())

        val later = cards(film(1, position = 80_000, played = 2_000)).single()
        val back = WatchNextRules.plan(listOf(later), listOf(shown(card, visible = false)), removed.dismissed)
        assertEquals(listOf(later), back.insert)
        assertEquals(listOf(1L), back.delete.map { it.rowId })
        assertTrue(back.dismissed.isEmpty())
    }
}
