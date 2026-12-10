package io.github.pete_builds.vcrx.tv.ui.podcasts

import io.github.pete_builds.vcrx.tv.net.Podcast
import io.github.pete_builds.vcrx.tv.net.PodcastCategories
import io.github.pete_builds.vcrx.tv.net.PodcastCategory
import io.github.pete_builds.vcrx.tv.net.PodcastDirectoryShow
import io.github.pete_builds.vcrx.tv.net.PodcastEpisode
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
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
}
