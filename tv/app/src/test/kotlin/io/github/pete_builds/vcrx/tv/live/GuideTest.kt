package io.github.pete_builds.vcrx.tv.live

import io.github.pete_builds.vcrx.net.LiveProgram
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class GuideTest {
    private val zone = ZoneId.of("Europe/London")
    private fun t(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
    private fun p(title: String, start: String, stop: String) = LiveProgram(t(start), t(stop), title)

    private fun clock(ms: Long): String = ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), zone).toLocalTime().toString()

    private fun show(cells: List<GuideCell>) = cells.map { "${clock(it.start)}-${clock(it.stop)} ${it.program?.title ?: it.kind.name}" }

    private val now = t("2027-05-10T20:10")

    /** Three channels: a full evening, one with a hole, one with no guide at all. */
    private val data = listOf(
        listOf(
            p("Early Film", "2027-05-10T19:00", "2027-05-10T21:00"),
            p("Quiz", "2027-05-10T21:00", "2027-05-10T21:30"),
            p("Late News", "2027-05-10T21:30", "2027-05-10T22:30"),
            p("Night Film", "2027-05-10T22:30", "2027-05-11T01:00"),
        ),
        listOf(
            p("Bulletin", "2027-05-10T20:00", "2027-05-10T20:30"),
            p("Cookery", "2027-05-10T22:00", "2027-05-10T23:00"),
        ),
        emptyList(),
    )
    private val line = Guide.Line { row, from, to -> Guide.cells(data[row], from, to) }

    private fun start() = GuideCursor(row = 0, at = now, view = Guide.slot(now, zone))

    private fun press(c: GuideCursor, vararg keys: GuideKey): GuideCursor =
        keys.fold(c) { at, k -> Guide.move(at, k, data.size, 2, listOf(Guide.ALL, "favourites", "group:News"), now, zone, line) }

    private fun title(c: GuideCursor) = Guide.focused(c, now, zone, line)?.let { it.program?.title ?: it.kind.name }

    @Test
    fun aProgrammeThatBeganBeforeTheViewIsClippedAndOneThatEndsInItIsNot() {
        val cells = Guide.cells(data[0], t("2027-05-10T20:00"), t("2027-05-10T22:00"))
        assertEquals(listOf("20:00-21:00 Early Film", "21:00-21:30 Quiz", "21:30-22:00 Late News"), show(cells))
        // The programme itself keeps its own times for the description.
        assertEquals("19:00", clock(cells[0].program!!.start))
    }

    @Test
    fun overlapsGapsDoublesAndEmptyLengths() {
        val messy = listOf(
            p("Second", "2027-05-10T21:00", "2027-05-10T22:00"),
            p("First", "2027-05-10T20:00", "2027-05-10T21:15"),
            p("First again", "2027-05-10T20:00", "2027-05-10T20:45"),
            p("Nothing", "2027-05-10T22:00", "2027-05-10T22:00"),
            p("After the gap", "2027-05-10T23:00", "2027-05-10T23:30"),
        )
        assertEquals(
            listOf("20:00-21:00 First", "21:00-22:00 Second", "22:00-23:00 Gap", "23:00-23:30 After the gap", "23:30-00:00 Gap"),
            show(Guide.cells(messy, t("2027-05-10T20:00"), t("2027-05-11T00:00"))),
        )
        assertEquals(listOf("20:00-22:00 Gap"), show(Guide.cells(emptyList(), t("2027-05-10T20:00"), t("2027-05-10T22:00"))))
    }

    @Test
    fun leftAndRightStepThroughProgrammesAndUpAndDownKeepTheTime() {
        var c = start()
        assertEquals("Early Film", title(c))
        c = press(c, GuideKey.Right)
        assertEquals("Quiz", title(c))
        c = press(c, GuideKey.Right)
        assertEquals("21:30", clock(c.at))
        c = press(c, GuideKey.Down)
        assertEquals("Gap", title(c))
        assertEquals("21:30", clock(c.at))
        c = press(c, GuideKey.Down)
        assertEquals("21:30", clock(c.at))
        assertEquals(2, c.row)
        c = press(c, GuideKey.Up, GuideKey.Up)
        assertEquals("Late News", title(c))
        c = press(c, GuideKey.Left)
        assertEquals("Quiz", title(c))
        c = press(c, GuideKey.Left)
        assertEquals("Early Film", title(c))
        // Nothing before now takes focus.
        assertEquals(now, c.at)
        assertEquals(c, press(c, GuideKey.Left))
    }

    @Test
    fun aGapIsCrossedHalfAnHourAtATime() {
        var c = press(start(), GuideKey.Down)
        assertEquals("Bulletin", title(c))
        c = press(c, GuideKey.Right)
        assertEquals("20:30" to "Gap", clock(c.at) to title(c))
        c = press(c, GuideKey.Right)
        assertEquals("21:00" to "Gap", clock(c.at) to title(c))
        c = press(c, GuideKey.Right, GuideKey.Right)
        assertEquals("22:00" to "Cookery", clock(c.at) to title(c))
        c = press(c, GuideKey.Left)
        assertEquals("21:30" to "Gap", clock(c.at) to title(c))
        c = press(c, GuideKey.Left, GuideKey.Left)
        assertEquals("20:30" to "Gap", clock(c.at) to title(c))
        c = press(c, GuideKey.Left)
        assertEquals(now to "Bulletin", c.at to title(c))
    }

    @Test
    fun theViewFollowsTheFocusAndNeverShowsThePast() {
        var c = start()
        assertEquals("20:00", clock(c.view))
        c = press(c, GuideKey.Right, GuideKey.Right)
        assertEquals("20:00", clock(c.view))
        c = press(c, GuideKey.Right)
        // Night Film starts at 22:30, past the five half hours on screen: it comes in at the right edge.
        assertEquals("Night Film", title(c))
        assertEquals("20:30", clock(c.view))
        c = press(c, GuideKey.Left, GuideKey.Left, GuideKey.Left)
        assertEquals("Early Film", title(c))
        assertEquals("20:00", clock(c.view))
    }

    @Test
    fun theRowsScrollWithTheFocus() {
        var c = press(start(), GuideKey.Down)
        assertEquals(0, c.top)
        c = press(c, GuideKey.Down)
        assertEquals(1, c.top)
        assertEquals(2, press(c, GuideKey.Down).row)
        c = press(c, GuideKey.PageUp)
        assertEquals(0 to 0, c.row to c.top)
        assertEquals(2 to 1, press(c, GuideKey.PageDown).let { it.row to it.top })
    }

    @Test
    fun upFromTheFirstChannelReachesTheGroups() {
        var c = press(start(), GuideKey.Up)
        assertTrue(c.onGroups)
        c = press(c, GuideKey.Right)
        assertEquals("favourites", c.group)
        c = press(c, GuideKey.Right, GuideKey.Right)
        assertEquals("group:News", c.group)
        c = press(c, GuideKey.Left, GuideKey.Down)
        assertEquals("favourites", c.group)
        assertEquals(false to 0, c.onGroups to c.row)
    }

    @Test
    fun aDayOnKeepsTheClockTimeAndStopsAtTheGuidesEnd() {
        var c = press(start(), GuideKey.DayForward)
        assertEquals(t("2027-05-11T20:10"), c.at)
        assertEquals("Tomorrow", Guide.day(c.view, now, zone, Locale.UK))
        c = press(c, GuideKey.DayBack, GuideKey.DayBack)
        assertEquals(now, c.at)
        repeat(20) { c = press(c, GuideKey.DayForward) }
        assertEquals(now + Guide.AHEAD_MS, c.at)
    }

    @Test
    fun theDayChangesAtMidnight() {
        assertEquals("Today", Guide.day(t("2027-05-10T23:30"), now, zone, Locale.UK))
        assertEquals("Tomorrow", Guide.day(t("2027-05-11T00:00"), now, zone, Locale.UK))
        assertEquals("Wed, May 12", Guide.day(t("2027-05-12T00:00"), now, zone, Locale.UK).replace("12 May", "May 12"))
        assertTrue(Guide.startsDay(t("2027-05-11T00:00"), zone))
        assertEquals(false, Guide.startsDay(t("2027-05-11T00:30"), zone))
        // A programme over midnight is one cell.
        val cells = Guide.cells(data[0], t("2027-05-10T23:00"), t("2027-05-11T01:00"))
        assertEquals(listOf("23:00-01:00 Night Film"), show(cells))
    }

    @Test
    fun theClocksGoForwardAndBack() {
        // 2027-03-28 01:00 does not happen in London: 00:30 is followed by 02:00.
        val spring = Guide.slot(t("2027-03-28T00:10"), zone)
        assertEquals(listOf("00:00", "00:30", "02:00", "02:30", "03:00"), Guide.ticks(spring).map(::clock))
        // 2027-10-31 01:00 to 02:00 happens twice.
        val autumn = Guide.slot(t("2027-10-31T00:40"), zone)
        assertEquals(listOf("00:30", "01:00", "01:30", "01:00", "01:30"), Guide.ticks(autumn).map(::clock))
        // An hour-long programme over the change is an hour wide.
        val from = t("2027-10-31T00:30")
        val long = LiveProgram(from, from + 3 * 3_600_000L, "Overnight")
        val cell = Guide.cells(listOf(long), from, from + Guide.SPAN_MS).single()
        assertEquals(Guide.SPAN_MS, cell.stop - cell.start)
        // A day on from the evening before the change is the same time on the clock.
        val eve = t("2027-03-27T20:00")
        val c = Guide.move(GuideCursor(0, eve, eve), GuideKey.DayForward, 1, 1, listOf(Guide.ALL), eve, zone, line)
        assertEquals("20:00", clock(c.at))
        assertEquals(23 * 3_600_000L, c.at - eve)
    }

    @Test
    fun halfHoursFollowTheWallClockInAZoneNotOnTheHalfHour() {
        val odd = ZoneId.of("Asia/Kathmandu")
        val ms = LocalDateTime.parse("2027-05-10T20:40").atZone(odd).toInstant().toEpochMilli()
        assertEquals(LocalDateTime.parse("2027-05-10T20:30").atZone(odd).toInstant().toEpochMilli(), Guide.slot(ms, odd))
    }

    @Test
    fun theClockMovingOnCarriesTheFocusAndTheViewWithIt() {
        val later = t("2027-05-10T21:05")
        val c = Guide.settle(start(), 3, 2, later, zone)
        assertEquals(later, c.at)
        assertEquals("21:00", clock(c.view))
        // Focus ahead of the clock stays where it was.
        val ahead = press(start(), GuideKey.Right, GuideKey.Right)
        assertEquals("21:30", clock(Guide.settle(ahead, 3, 2, later, zone).at))
    }

    @Test
    fun aShorterLineupBringsTheRowBackInRange() {
        val c = GuideCursor(row = 40, at = now, view = now, top = 36)
        assertEquals(2 to 1, Guide.settle(c, 3, 2, now, zone).let { it.row to it.top })
        assertEquals(0 to 0, Guide.settle(c, 0, 2, now, zone).let { it.row to it.top })
    }

    @Test
    fun okTunesWhatIsOnAndDescribesWhatIsLater() {
        val c = start()
        assertEquals(GuideAction.Tune, Guide.action(Guide.focused(c, now, zone, line), now))
        assertEquals(GuideAction.Details, Guide.action(Guide.focused(press(c, GuideKey.Right), now, zone, line), now))
        // No guide at all: the whole line is what is on, so OK tunes in.
        val none = press(c, GuideKey.Down, GuideKey.Down)
        assertEquals(GuideAction.Tune, Guide.action(Guide.focused(none, now, zone, line), now))
        assertEquals(GuideAction.Tune, Guide.action(Guide.focused(press(none, GuideKey.Right), now, zone, line), now))
        // A hole later on has nothing to tune or describe.
        val hole = press(c, GuideKey.Down, GuideKey.Right)
        assertEquals("Gap", title(hole))
        assertEquals(GuideAction.None, Guide.action(Guide.focused(hole, now, zone, line), now))
        assertEquals(GuideAction.Retry, Guide.action(GuideCell(now, now + 1, GuideCell.Kind.Failed), now))
        assertNull(Guide.key(0))
    }

    // Loading by window.

    private val lineup = (1L..300L).toList()
    private val view = t("2027-05-10T20:00")

    @Test
    fun onlyTheBlocksNearTheScreenAreAskedFor() {
        val cache = GuideCache()
        val first = cache.wanted(lineup, 0, 6, view, now)
        assertEquals(listOf((1L..20L).toList()), first.map { it.channels })
        assertTrue(first.single().from <= view && first.single().to >= view + 2 * Guide.SPAN_MS)
        val far = cache.wanted(lineup, 150, 6, view, now)
        assertEquals((141L..180L).toList(), far.flatMap { it.channels })
        // Across a block of hours, both are asked for.
        assertEquals(2, cache.wanted(lineup, 0, 6, GuideCache.chunk(view) + GuideCache.CHUNK_MS - Guide.SLOT_MS, now).size)
        assertEquals(emptyList<GuideRequest>(), cache.wanted(emptyList(), 0, 6, view, now))
    }

    @Test
    fun whatIsLoadingOrFreshIsNotAskedForAgain() {
        val cache = GuideCache()
        val req = cache.wanted(lineup, 0, 6, view, now).single()
        cache.begin(req)
        assertTrue(cache.loading())
        assertEquals(emptyList<GuideRequest>(), cache.wanted(lineup, 0, 6, view, now))
        assertEquals(listOf(GuideCell.Kind.Loading), cache.line(1, view, view + Guide.SPAN_MS).map { it.kind })
        cache.loaded(req, mapOf(1L to data[0]), now)
        assertEquals(false, cache.loading())
        assertEquals(emptyList<GuideRequest>(), cache.wanted(lineup, 0, 6, view, now + GuideCache.STALE_MS - 1))
        assertEquals(1, cache.wanted(lineup, 0, 6, view, now + GuideCache.STALE_MS).size)
        assertEquals("Early Film", cache.line(1, view, view + Guide.SPAN_MS).first().program?.title)
        // Asked for and not in the answer: nothing on, not forever loading.
        assertEquals(listOf(GuideCell.Kind.Gap), cache.line(2, view, view + Guide.SPAN_MS).map { it.kind })
    }

    @Test
    fun aServerThatSendsTheWholeLineupNeverPushesOutWhatWasAskedFor() {
        val cache = GuideCache(capacity = 50)
        val everything = (1L..200L).associateWith { data[0] }
        // Two blocks of hours, one read after the other.
        val wanted = cache.wanted(lineup, 0, 6, GuideCache.chunk(view) + GuideCache.CHUNK_MS - Guide.SLOT_MS, now)
        assertEquals(2, wanted.size)
        for (request in wanted) {
            cache.begin(request)
            cache.loaded(request, everything, now)
        }
        assertEquals(emptyList<GuideRequest>(), cache.wanted(lineup, 0, 6, GuideCache.chunk(view) + GuideCache.CHUNK_MS - Guide.SLOT_MS, now))
        // With room, what came unasked is kept.
        val roomy = GuideCache()
        roomy.loaded(wanted.first(), everything, now)
        assertEquals(emptyList<GuideRequest>(), roomy.wanted(lineup, 150, 6, view, now).filter { it.from == wanted.first().from })
    }

    @Test
    fun aFailedReadOfFavouritesOrRecentKeepsWhatWasKnown() {
        val extras = GuideExtras()
        extras.take(listOf(1, 2), listOf(3, 1))
        extras.take(null, null)
        assertEquals(setOf(1L, 2L), extras.favourites)
        assertEquals(listOf(3L, 1L), extras.recent)
        // An empty answer is an answer: the last favourite was removed.
        extras.take(emptyList(), listOf(4))
        assertEquals(emptySet<Long>(), extras.favourites)
        assertEquals(listOf(4L), extras.recent)
    }

    @Test
    fun aKeyHeldFromElsewhereDoesNotPressOk() {
        val ok = OkPress()
        // Held since the group bar: only repeats arrive, then the release.
        assertEquals(false, ok.released(down = true, repeat = 1))
        assertEquals(false, ok.released(down = false, repeat = 0))
        assertEquals(false, ok.released(down = true, repeat = 0))
        assertEquals(false, ok.released(down = true, repeat = 3))
        assertEquals(true, ok.released(down = false, repeat = 0))
        assertEquals(false, ok.released(down = false, repeat = 0))
    }

    @Test
    fun onlyTheHalfHourInFocusOfAGapIsLit() {
        val gap = GuideCell(t("2027-05-10T20:10"), t("2027-05-10T23:00"), GuideCell.Kind.Gap)
        assertEquals(gap.start to t("2027-05-10T20:30"), Guide.lit(gap, t("2027-05-10T20:10"), zone))
        assertEquals(t("2027-05-10T21:00") to t("2027-05-10T21:30"), Guide.lit(gap, t("2027-05-10T21:00"), zone))
        val film = GuideCell(t("2027-05-10T20:00"), t("2027-05-10T22:00"), GuideCell.Kind.Programme, p("Film", "2027-05-10T20:00", "2027-05-10T22:00"))
        assertEquals(film.start to film.stop, Guide.lit(film, t("2027-05-10T21:00"), zone))
    }

    @Test
    fun aFailedReadShowsAndIsTriedAgain() {
        val cache = GuideCache()
        val req = cache.wanted(lineup, 0, 6, view, now).single()
        cache.begin(req)
        cache.failed(req, now)
        assertTrue(cache.anyFailed(lineup, view, view + Guide.SPAN_MS))
        // Only what is on screen is reported: not other channels, nor other hours.
        assertEquals(false, cache.anyFailed((100L..110L).toList(), view, view + Guide.SPAN_MS))
        val later = view + 2 * GuideCache.CHUNK_MS
        assertEquals(false, cache.anyFailed(lineup, later, later + Guide.SPAN_MS))
        assertEquals(listOf(GuideCell.Kind.Failed), cache.line(1, view, view + Guide.SPAN_MS).map { it.kind })
        assertEquals(emptyList<GuideRequest>(), cache.wanted(lineup, 0, 6, view, now + GuideCache.RETRY_MS - 1))
        assertEquals(1, cache.wanted(lineup, 0, 6, view, now + GuideCache.RETRY_MS).size)
        cache.retry()
        assertEquals(1, cache.wanted(lineup, 0, 6, view, now).size)
        // A later read that fails leaves what was there.
        cache.loaded(req, mapOf(1L to data[0]), now)
        cache.failed(req, now + 1)
        assertEquals("Early Film", cache.line(1, view, view + Guide.SPAN_MS).first().program?.title)
    }

    @Test
    fun aProgrammeInTwoBlocksOfHoursIsOneCell() {
        val cache = GuideCache()
        val edge = GuideCache.chunk(view) + GuideCache.CHUNK_MS
        val film = LiveProgram(edge - Guide.SLOT_MS, edge + Guide.SLOT_MS, "Across")
        for (from in listOf(edge - GuideCache.CHUNK_MS, edge)) cache.loaded(GuideRequest(listOf(1), from), mapOf(1L to listOf(film)), now)
        val cells = cache.line(1, edge - Guide.SLOT_MS, edge + Guide.SLOT_MS)
        assertEquals(1, cells.size)
        assertEquals("Across", cells[0].program?.title)
        // Only one side read: the rest is still loading.
        val half = GuideCache()
        half.loaded(GuideRequest(listOf(1), edge - GuideCache.CHUNK_MS), emptyMap(), now)
        assertEquals(
            listOf(GuideCell.Kind.Gap, GuideCell.Kind.Loading),
            half.line(1, edge - Guide.SLOT_MS, edge + Guide.SLOT_MS).map { it.kind },
        )
    }

    @Test
    fun aFullCacheDropsWhatWasLeftLongestAgo() {
        // Three lists of 20 channels, with room for two of them.
        val cache = GuideCache(capacity = 40)
        val at = GuideCache.chunk(view)
        fun list(n: Long) = (n * 20 + 1..n * 20 + 20).toList()
        fun show(n: Long) = cache.wanted(list(n), 0, 6, at, now).forEach {
            cache.begin(it)
            cache.loaded(it, list(n).associateWith { data[0] }, now)
        }
        show(0)
        show(1)
        // Back on the first list, which is all known, and then on to the third.
        assertEquals(emptyList<GuideRequest>(), cache.wanted(list(0), 0, 6, at, now))
        show(2)
        fun kinds(n: Long) = cache.line(list(n).first(), at, at + Guide.SLOT_MS).map { it.kind }.toSet()
        assertFalse("the list just left is gone", GuideCell.Kind.Loading in kinds(0))
        assertEquals("the one left before it makes room", setOf(GuideCell.Kind.Loading), kinds(1))
        assertFalse(GuideCell.Kind.Loading in kinds(2))
    }

    @Test
    fun theCacheStaysBoundedAndKeepsAnOlderServersExtraChannels() {
        val cache = GuideCache(capacity = 40)
        val req = GuideRequest((1L..20L).toList(), GuideCache.chunk(view))
        cache.loaded(req, mapOf(99L to data[0]), now)
        assertEquals("Early Film", cache.line(99, view, view + Guide.SPAN_MS).first().program?.title)
        cache.loaded(GuideRequest((21L..60L).toList(), req.from), emptyMap(), now)
        assertEquals(listOf(GuideCell.Kind.Loading), cache.line(1, view, view + Guide.SPAN_MS).map { it.kind })
        assertEquals(listOf(GuideCell.Kind.Gap), cache.line(60, view, view + Guide.SPAN_MS).map { it.kind })
    }
}
