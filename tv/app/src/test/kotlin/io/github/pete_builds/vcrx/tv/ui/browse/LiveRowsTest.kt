package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.tv.net.LiveChannel
import io.github.pete_builds.vcrx.tv.net.LiveProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /** #197: an unnumbered lineup comes in the guide's name order; its groups follow the provider's order (lowest id). */
    @Test
    fun unnumberedGroupsFollowThePlaylistsOrder() {
        // The playlist listed Sports (ids 1, 2), then News (3), then Kids (4);
        // the guide sorts unnumbered channels by name.
        val byName = listOf(
            LiveChannel(id = 4, name = "Cartoons", group = "Kids"),
            LiveChannel(id = 3, name = "Headlines", group = "News"),
            LiveChannel(id = 1, name = "Match", group = "Sports"),
            LiveChannel(id = 2, name = "Racing", group = "Sports"),
        )
        assertEquals(listOf("Sports", "News", "Kids"), LiveRows.build(byName, emptySet(), emptyList()).map { it.title })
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
    fun groupRowIdsMatchTheRows() {
        val rows = LiveRows.build(lineup, emptySet(), emptyList())
        for (c in lineup) {
            val row = rows.first { it.id == LiveRows.groupRowId(c) }
            assertTrue("C${c.id} in ${row.id}", row.channels.any { it.id == c.id })
        }
    }

    @Test
    fun focusAfterUnfavouriteGoesNextThenBackThenToTheGroup() {
        val rows = LiveRows.build(lineup, favourites = setOf(1, 4, 6), recent = emptyList())
        assertEquals(LiveRows.FAVOURITES to 4L, LiveRows.focusAfterUnfavourite(rows, 1))
        assertEquals(LiveRows.FAVOURITES to 6L, LiveRows.focusAfterUnfavourite(rows, 4))
        assertEquals(LiveRows.FAVOURITES to 4L, LiveRows.focusAfterUnfavourite(rows, 6))
        val last = LiveRows.build(lineup, favourites = setOf(3), recent = emptyList())
        assertEquals("group:News" to 3L, LiveRows.focusAfterUnfavourite(last, 3))
        assertNull(LiveRows.focusAfterUnfavourite(rows, 2))
    }

    @Test
    fun theGuideIsAskedAgainWhenTheFocusedProgrammeEnds() {
        val now = 10_000_000L
        val longAgo = now - 600_000 // the last load: well past the minimum interval
        fun on(stop: Long) = LiveChannel(id = 1, name = "C1", now = LiveProgram(start = now - 60_000, stop = stop, title = "On"))
        fun upNext(start: Long) = LiveChannel(id = 1, name = "C1", next = LiveProgram(start = start, stop = start + 60_000, title = "Next"))
        val slack = LiveRows.BOUNDARY_SLACK_MS
        assertEquals(300_000L + slack, LiveRows.reloadDelay(on(now + 300_000), now, longAgo, lastFailed = false))
        // Nothing on now: the next programme's start.
        assertEquals(120_000L + slack, LiveRows.reloadDelay(upNext(now + 120_000), now, longAgo, lastFailed = false))
        // Focus moved to a channel whose programme has ended: at once.
        assertEquals(0L, LiveRows.reloadDelay(on(now - 5_000), now, longAgo, lastFailed = false))
        // No guide, or no channel: no timer.
        assertNull(LiveRows.reloadDelay(LiveChannel(id = 1, name = "C1"), now, longAgo, lastFailed = false))
        assertNull(LiveRows.reloadDelay(null, now, longAgo, lastFailed = false))
    }

    @Test
    fun reloadsAreAtLeastAMinuteApartAndAFailureRetries() {
        val now = 10_000_000L
        val ended = LiveChannel(id = 1, name = "C1", now = LiveProgram(start = now - 60_000, stop = now - 1_000, title = "On"))
        val soon = LiveChannel(id = 1, name = "C1", now = LiveProgram(start = now - 60_000, stop = now + 5_000, title = "On"))
        // The last load began 20 s ago: the next waits out the minute.
        assertEquals(40_000L, LiveRows.reloadDelay(ended, now, now - 20_000, lastFailed = false))
        assertEquals(40_000L, LiveRows.reloadDelay(soon, now, now - 20_000, lastFailed = false))
        // A failed reload tries again even with the programme already past, and with no guide at all.
        assertEquals(LiveRows.RETRY_MS, LiveRows.reloadDelay(ended, now, now - 600_000, lastFailed = true))
        assertEquals(LiveRows.RETRY_MS, LiveRows.reloadDelay(LiveChannel(id = 1, name = "C1"), now, now - 600_000, lastFailed = true))
        // ... but still not within the minute.
        assertEquals(LiveRows.MIN_RELOAD_MS, LiveRows.reloadDelay(ended, now, now, lastFailed = true))
    }

    /** #197: the server's answer still shows a programme ended by this TV's clock: wait five minutes, not one. */
    @Test
    fun aGuideBehindTheTvIsAskedAgainLessOften() {
        val now = 10_000_000L
        val ended = LiveChannel(id = 1, name = "C1", now = LiveProgram(start = now - 600_000, stop = now - 120_000, title = "On"))
        // The last load began after the programme ended and still showed it.
        assertEquals(LiveRows.STALE_RETRY_MS - 90_000, LiveRows.reloadDelay(ended, now, now - 90_000, lastFailed = false))
        // A load from before it ended: ask at once (focus moved to it).
        assertEquals(0L, LiveRows.reloadDelay(ended, now, now - 600_000, lastFailed = false))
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
