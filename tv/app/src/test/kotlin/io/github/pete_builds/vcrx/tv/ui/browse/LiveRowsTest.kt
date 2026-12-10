package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.tv.net.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Test

/** The IPTV screen's rows: Favourites, Recently Watched, then groups in the lineup's order. */
class LiveRowsTest {
    private fun ch(id: Long, number: String?, group: String?) = LiveChannel(id = id, number = number, name = "C$id", group = group)

    // A lineup in the guide's order (by number), as Pete's is numbered: locals,
    // news, sports, then movies, with a backup line far above.
    private val lineup = listOf(
        ch(1, "3", "Locals"),
        ch(2, "4", "Locals"),
        ch(3, "21", "News"),
        ch(4, "40", "Sports"),
        ch(5, "100", "Entertainment"),
        ch(6, "200", "Movies"),
        ch(7, "1003", "Locals Backup"),
        ch(8, "1021", "News"),
        ch(9, null, "Radio"),
        ch(10, null, null),
        ch(11, "12", " "),
    )

    private fun ids(row: LiveRow) = row.channels.map { it.id }

    @Test
    fun groupsComeInOrderOfTheirLowestNumber() {
        val rows = LiveRows.build(lineup, emptySet(), emptyList())
        assertEquals(
            listOf("Locals", "News", "Sports", "Entertainment", "Movies", "Locals Backup", "Radio", LiveRows.NO_GROUP),
            rows.map { it.title },
        )
        // A group keeps the guide's order inside it, a far-off number included.
        assertEquals(listOf(3L, 8L), ids(rows[1]))
        // No group, or a blank one, closes the page.
        assertEquals(listOf(10L, 11L), ids(rows.last()))
    }

    @Test
    fun aLowerNumberLaterInTheListStillLeads() {
        // Sports listed first, but News holds channel 2: News leads.
        val list = listOf(ch(1, "40", "Sports"), ch(2, "2", "News"), ch(3, "4.1", "Locals"), ch(4, "x", "Text"))
        assertEquals(listOf("News", "Locals", "Sports", "Text"), LiveRows.build(list, emptySet(), emptyList()).map { it.title })
    }

    @Test
    fun favouritesThenRecentlyWatchedComeFirst() {
        val rows = LiveRows.build(lineup, favourites = setOf(6, 1, 4), recent = listOf(5, 3, 1))
        assertEquals(listOf(LiveRows.FAVOURITES, LiveRows.RECENT, "group:Locals"), rows.take(3).map { it.id })
        // Favourites in channel order; recents newest first, as the server sent them.
        assertEquals(listOf(1L, 4L, 6L), ids(rows[0]))
        assertEquals(listOf(5L, 3L, 1L), ids(rows[1]))
    }

    @Test
    fun emptyRowsAndChannelsNoLongerListedDropOut() {
        // 99 was a favourite and recently watched, but is turned off now.
        val rows = LiveRows.build(lineup, favourites = setOf(99), recent = listOf(99, 2, 2))
        assertEquals(listOf(LiveRows.RECENT, "group:Locals"), rows.take(2).map { it.id })
        assertEquals(listOf(2L), ids(rows[0]))
        assertEquals(emptyList<LiveRow>(), LiveRows.build(emptyList(), setOf(1), listOf(1)))
    }

    @Test
    fun rowIdsAreUnique() {
        val rows = LiveRows.build(lineup, setOf(1), listOf(1))
        assertEquals(rows.size, rows.map { it.id }.toSet().size)
    }

    @Test
    fun timeLeft() {
        val now = 1_000_000L
        assertEquals("Ending", LiveRows.timeLeft(now + 30_000, now))
        assertEquals("Ending", LiveRows.timeLeft(now - 5_000, now))
        assertEquals("12 min left", LiveRows.timeLeft(now + 12 * 60_000 + 5_000, now))
        assertEquals("2 h left", LiveRows.timeLeft(now + 120 * 60_000, now))
        assertEquals("1 h 5 min left", LiveRows.timeLeft(now + 65 * 60_000, now))
    }
}
