package io.github.pete_builds.vcrx.tv.ui.podcasts

import io.github.pete_builds.vcrx.tv.music.EpisodeSave
import io.github.pete_builds.vcrx.tv.music.MusicState
import io.github.pete_builds.vcrx.tv.net.MusicTrack
import io.github.pete_builds.vcrx.tv.net.Podcast
import io.github.pete_builds.vcrx.tv.net.PodcastCategories
import io.github.pete_builds.vcrx.tv.net.PodcastCategory
import io.github.pete_builds.vcrx.tv.net.PodcastDirectoryShow
import io.github.pete_builds.vcrx.tv.net.PodcastEpisode
import io.github.pete_builds.vcrx.tv.ui.browse.HomeRows
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import io.github.pete_builds.vcrx.tv.ui.podcasts.PodcastDashboard.PickerBack
import io.github.pete_builds.vcrx.tv.ui.podcasts.PodcastDashboard.Press
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The TV's Podcasts page, in the phone's and the web's order (Pete, 2026-12-10: "podcast tab needs some content"). */
class PodcastDashboardTest {
    private val comedy = PodcastCategory(1303, "Comedy")
    private val news = PodcastCategory(1489, "News")
    private val sports = PodcastCategory(1545, "Sports")

    private fun ep(id: Long) = PodcastEpisode(id = id, podcastId = 3, podcastTitle = "Harbor Talk", title = "Episode $id")
    private fun show(id: Long, feed: String = "https://example.com/$id.xml") = Podcast(id = id, title = "Show $id", feedUrl = feed)
    private fun dir(feed: String, title: String = feed) = PodcastDirectoryShow(title = title, feedUrl = "https://example.com/$feed.xml")
    private fun cats(vararg picked: Int, chosen: Boolean = true) =
        PodcastCategories(categories = listOf(comedy, news, sports), picked = picked.toList(), chosen = chosen)

    private fun page(
        search: Boolean = true,
        continuing: List<PodcastEpisode> = emptyList(),
        fresh: List<PodcastEpisode> = emptyList(),
        shows: List<Podcast> = emptyList(),
        allNew: Boolean = false,
        categories: PodcastCategories? = null,
        charts: Map<Int, LoadState<List<PodcastDirectoryShow>>> = emptyMap(),
    ) = PodcastDashboard.page(search, continuing, fresh, shows, allNew, categories, charts)

    @Test
    fun rowsComeInThePhonesAndTheWebsOrder() {
        val p = page(
            continuing = listOf(ep(1)),
            fresh = listOf(ep(2)),
            shows = listOf(show(3)),
            categories = cats(news.id, comedy.id),
            charts = mapOf(comedy.id to LoadState.Ready(listOf(dir("a"))), news.id to LoadState.Ready(listOf(dir("b")))),
        )
        // Popular rows follow the order the person picked, not the list's.
        assertEquals(listOf("continue", "new", "shows", "chart:1489", "chart:1303"), p.rows.map { it.key })
        assertTrue(p.search)
        assertEquals("Popular in News", (p.rows[3] as PodcastDashboard.PopularRow).title)
    }

    @Test
    fun emptyRowsAreNotDrawn() {
        val p = page(
            shows = listOf(show(3)),
            categories = cats(comedy.id, news.id, sports.id),
            charts = mapOf(
                comedy.id to LoadState.Ready(emptyList()),
                // Shows with no feed cannot be subscribed to, so a chart of only those is empty too.
                news.id to LoadState.Ready(listOf(PodcastDirectoryShow(title = "No feed", feedUrl = " "))),
                sports.id to LoadState.Loading,
            ),
        )
        assertEquals(listOf("shows"), p.rows.map { it.key })
    }

    @Test
    fun noShowsSaysHowToGetOneInsteadOfAnEmptyRow() {
        val withSearch = page(search = true).rows.single() as PodcastDashboard.NoShows
        assertTrue(withSearch.text.contains("Search"))
        val without = page(search = false).rows.single() as PodcastDashboard.NoShows
        assertFalse(without.text.contains("Search"))
    }

    @Test
    fun searchOffHidesSearchCategoriesAndPopular() {
        val p = page(
            search = false,
            shows = listOf(show(3)),
            categories = cats(comedy.id),
            charts = mapOf(comedy.id to LoadState.Ready(listOf(dir("a")))),
        )
        assertFalse(p.search)
        assertNull(p.categoriesButton)
        assertEquals(listOf("shows"), p.rows.map { it.key })
    }

    @Test
    fun categoriesButtonWaitsForTheCategoriesAndSaysChooseWhenNoneArePicked() {
        assertNull(page(categories = null).categoriesButton)
        assertEquals("Choose categories", page(categories = cats()).categoriesButton)
        assertEquals("Categories", page(categories = cats(comedy.id)).categoriesButton)
        // A pick the server no longer lists is no pick.
        assertEquals("Choose categories", page(categories = cats(9999)).categoriesButton)
    }

    @Test
    fun aFailedChartKeepsItsRowWithTryAgain() {
        val p = page(shows = listOf(show(3)), categories = cats(comedy.id), charts = mapOf(comedy.id to LoadState.Failed(RuntimeException("Apple is down"))))
        val failed = p.rows.last() as PodcastDashboard.PopularFailed
        assertEquals("Popular in Comedy", failed.title)
        assertEquals("Apple is down", failed.message)
    }

    @Test
    fun newEpisodesShowTheFirstFiveThenAll() {
        val seven = (1L..7L).map(::ep)
        val few = page(fresh = seven).rows.first() as PodcastDashboard.NewRow
        assertEquals(PodcastDashboard.NEW_PREVIEW, few.episodes.size)
        assertEquals("All 7 new episodes", few.more)
        val all = page(fresh = seven, allNew = true).rows.first() as PodcastDashboard.NewRow
        assertEquals(7, all.episodes.size)
        assertEquals("Fewer", all.more)
        assertNull((page(fresh = seven.take(5)).rows.first() as PodcastDashboard.NewRow).more)
        // At the limit there may be more than were loaded: no count.
        val full = page(fresh = (1L..50L).map(::ep)).rows.first() as PodcastDashboard.NewRow
        assertEquals("The 50 newest episodes", full.more)
    }

    @Test
    fun repeatsAreDroppedSoListKeysNeverClash() {
        val p = page(
            continuing = listOf(ep(1), ep(1)),
            shows = listOf(show(3), show(3)),
            categories = cats(comedy.id),
            charts = mapOf(comedy.id to LoadState.Ready(listOf(dir("a"), dir("a", "again")))),
        )
        assertEquals(1, (p.rows[0] as PodcastDashboard.ContinueRow).episodes.size)
        assertEquals(1, (p.rows[1] as PodcastDashboard.ShowsRow).shows.size)
        assertEquals(listOf("a"), (p.rows[2] as PodcastDashboard.PopularRow).shows.map { it.title })
    }

    @Test
    fun categoriesNeverChosenOpenThePicker() {
        assertTrue(PodcastDashboard.shouldAsk(search = true, cats(chosen = false)))
        // Skip saved a choice of none: asked once only.
        assertFalse(PodcastDashboard.shouldAsk(search = true, cats(chosen = true)))
        assertFalse(PodcastDashboard.shouldAsk(search = false, cats(chosen = false)))
        assertFalse(PodcastDashboard.shouldAsk(search = true, null))
    }

    @Test
    fun picksKeepTheirOrder() {
        assertEquals(listOf(1489, 1303), PodcastDashboard.toggle(listOf(1489), 1303))
        assertEquals(listOf(1303), PodcastDashboard.toggle(listOf(1489, 1303), 1489))
    }

    @Test
    fun subscribedIsTheServersListMatchedByFeed() {
        val mine = listOf(show(3, "https://example.com/a.xml"))
        assertEquals(3L, PodcastDashboard.subscribedId("https://example.com/a.xml", mine))
        assertNull(PodcastDashboard.subscribedId("https://example.com/b.xml", mine))
        assertNull(PodcastDashboard.subscribedId("", listOf(show(4, ""))))
        // Unsubscribed elsewhere: once the list reloads without it, it reads Subscribe again.
        assertNull(PodcastDashboard.subscribedId("https://example.com/a.xml", emptyList()))
    }

    @Test
    fun theLabelAndWhatAPressDoes() {
        assertEquals("Subscribed", PodcastDashboard.subscribeLabel(3, adding = false))
        assertEquals("Subscribed", PodcastDashboard.subscribeLabel(3, adding = true))
        assertEquals("Adding", PodcastDashboard.subscribeLabel(null, adding = true))
        assertEquals("Subscribe", PodcastDashboard.subscribeLabel(null, adding = false))

        assertEquals(Press.Open(3), PodcastDashboard.press("https://example.com/a.xml", 3, adding = false))
        assertEquals(Press.Subscribe, PodcastDashboard.press("https://example.com/a.xml", null, adding = false))
        // A second press while the first subscribe runs sends nothing.
        assertEquals(Press.Wait, PodcastDashboard.press("https://example.com/a.xml", null, adding = true))
        assertEquals(Press.Wait, PodcastDashboard.press("", null, adding = false))
    }

    @Test
    fun theLineUnderADirectoryShow() {
        val s = PodcastDirectoryShow(title = "T", author = "Mara Quill", feedUrl = "https://example.com/t.xml", genre = "Comedy", explicit = true)
        assertEquals("Mara Quill · Explicit", PodcastDashboard.note(s))
        assertEquals("Mara Quill · Comedy · Explicit", PodcastDashboard.note(s, withGenre = true))
        assertEquals("", PodcastDashboard.note(PodcastDirectoryShow(title = "T", feedUrl = "x")))
    }

    // The player as a Continue press sees it: an episode is its one track, under the id -episodeId.
    private fun holding(episodeId: Long, session: Int = 4, playing: Boolean = false, positionMs: Long = 60_000, durationMs: Long = 600_000, ended: Boolean = false) =
        MusicState(
            queue = listOf(MusicTrack(id = -episodeId, title = "Episode $episodeId")),
            position = 0,
            playing = playing,
            positionMs = positionMs,
            durationMs = durationMs,
            episode = ep(episodeId),
            ended = ended,
            session = session,
        )

    @Test
    fun aResumeAnswerPlaysOnlyIfNothingElseStartedMeanwhile() {
        val pressed = holding(1)
        assertTrue(PodcastDashboard.resumeStillApplies(pressed, pressed.copy(positionMs = 90_000, playing = true)))
        assertTrue(PodcastDashboard.resumeStillApplies(MusicState(), MusicState()))
        // Something new was put in the player while the server answered: an album, another episode, a stop.
        assertFalse(PodcastDashboard.resumeStillApplies(pressed, pressed.copy(session = 5)))
        assertFalse(PodcastDashboard.resumeStillApplies(pressed, holding(2)))
        assertFalse(PodcastDashboard.resumeStillApplies(MusicState(), holding(2, session = 0)))
        assertFalse(PodcastDashboard.resumeStillApplies(pressed, pressed.copy(queue = listOf(MusicTrack(id = 77, title = "Song")))))
    }

    @Test
    fun anEpisodeAtItsEndIsNotHeld() {
        assertTrue("paused part way: carry on from the player", PodcastDashboard.holds(holding(1), 1))
        assertTrue("playing near the end still plays", PodcastDashboard.holds(holding(1, playing = true, positionMs = 599_800), 1))
        assertFalse("another episode", PodcastDashboard.holds(holding(1), 2))
        assertFalse("played to the end", PodcastDashboard.holds(holding(1, positionMs = 600_000, ended = true), 1))
        // Skipped forward to the end and paused: the skip stops half a second short.
        assertFalse(PodcastDashboard.holds(holding(1, positionMs = 599_500), 1))
        // An unknown length is never at its end by position.
        assertTrue(PodcastDashboard.holds(holding(1, positionMs = 599_500, durationMs = 0), 1))
        assertFalse(PodcastDashboard.holds(MusicState(), 1))
    }

    @Test
    fun aChartIsAskedForAgainAfterAnHour() {
        val hour = PodcastDashboard.CHART_MAX_AGE_MS
        assertTrue("never loaded", PodcastDashboard.chartStale(null, 5_000))
        assertFalse(PodcastDashboard.chartStale(1_000, 1_000 + hour - 1))
        assertTrue(PodcastDashboard.chartStale(1_000, 1_000 + hour))
    }

    @Test
    fun backOnTheFirstOpenPickerSavesWhatWasToggled() {
        assertEquals(PickerBack.Save(listOf(1489, 1303)), PodcastDashboard.pickerBack(firstOpen = true, listOf(1489, 1303)))
        // Nothing toggled: a choice of none, as Skip, so it is asked once.
        assertEquals(PickerBack.Save(emptyList()), PodcastDashboard.pickerBack(firstOpen = true, emptyList()))
        // Opened from Categories: Back is Cancel, nothing saved.
        assertEquals(PickerBack.Close, PodcastDashboard.pickerBack(firstOpen = false, listOf(1303)))
    }

    @Test
    fun anEpisodeIsFoundAgainInWhicheverRowItMovedTo() {
        val r = PodcastDashboard.episodeRestore(9)
        assertEquals(PodcastDashboard.episodeKey(9), r.itemId)
        assertNull(r.rowId)
        // Pressed in New episodes, back in Continue listening once it was started.
        assertTrue(HomeRows.restores(r.itemId, r.rowId, PodcastDashboard.episodeKey(9), "continue"))
        assertTrue(HomeRows.restores(r.itemId, r.rowId, PodcastDashboard.episodeKey(9), "new"))
        assertFalse(HomeRows.restores(r.itemId, r.rowId, PodcastDashboard.episodeKey(10), "continue"))
    }

    @Test
    fun aRestoreNoCardCanTakeIsLost() {
        val p = page(continuing = listOf(ep(1)), fresh = listOf(ep(2)), shows = listOf(show(3)), categories = cats(comedy.id),
            charts = mapOf(comedy.id to LoadState.Ready(listOf(dir("a")))))
        val keys = PodcastDashboard.focusKeys(p)
        assertEquals(
            setOf(PodcastDashboard.episodeKey(1), PodcastDashboard.episodeKey(2), PodcastDashboard.podcastKey(3), PodcastDashboard.directoryKey("https://example.com/a.xml")),
            keys,
        )
        assertFalse(PodcastDashboard.restoreLost(PodcastDashboard.episodeKey(2), keys))
        assertFalse(PodcastDashboard.restoreLost(null, keys))
        // Played to the end: gone from both rows after the reload.
        assertTrue(PodcastDashboard.restoreLost(PodcastDashboard.episodeKey(7), keys))
        // The ids never clash across kinds.
        assertEquals(4, keys.size)
    }

    @Test
    fun continueListeningFollowsSavesAndReloadsWhenOneFinishesOrIsNew() {
        val row = listOf(ep(1), ep(2))
        val moved = PodcastDashboard.afterSave(row, EpisodeSave(2, 120.0, played = false))!!
        assertEquals(listOf(0.0, 120.0), moved.map { it.positionSeconds })
        assertNull("finished: leaves the row", PodcastDashboard.afterSave(row, EpisodeSave(2, 0.0, played = true)))
        assertNull("not in the row yet", PodcastDashboard.afterSave(row, EpisodeSave(3, 30.0, played = false)))
    }

    @Test
    fun aConfirmedSubscribeHoldsUntilTheListReplacesIt() {
        val confirmed = mapOf("https://example.com/a.xml" to 8L)
        // The reload after the subscribe failed: the server's own answer stands.
        assertEquals(8L, PodcastDashboard.subscribedId("https://example.com/a.xml", emptyList(), confirmed))
        assertEquals(Press.Open(8), PodcastDashboard.press("https://example.com/a.xml", 8, adding = false))
        // The list has it: the list's word.
        assertEquals(3L, PodcastDashboard.subscribedId("https://example.com/a.xml", listOf(show(3, "https://example.com/a.xml")), confirmed))
        assertNull(PodcastDashboard.subscribedId("https://example.com/b.xml", emptyList(), confirmed))
    }
}
