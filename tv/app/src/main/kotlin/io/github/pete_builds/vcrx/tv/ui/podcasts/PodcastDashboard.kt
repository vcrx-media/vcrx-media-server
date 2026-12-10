package io.github.pete_builds.vcrx.tv.ui.podcasts

import io.github.pete_builds.vcrx.tv.net.Podcast
import io.github.pete_builds.vcrx.tv.net.PodcastCategories
import io.github.pete_builds.vcrx.tv.net.PodcastCategory
import io.github.pete_builds.vcrx.tv.net.PodcastDirectoryShow
import io.github.pete_builds.vcrx.tv.net.PodcastEpisode
import io.github.pete_builds.vcrx.tv.ui.components.LoadState

/**
 * What the TV's Podcasts page draws, kept free of Compose so it has unit tests.
 * The same page as the phone's and the web's (docs/BACKLOG.md item 9): Search
 * and Categories on top while the server's podcast search is on, then Continue
 * listening, New episodes (the first few, then all), Your shows, and a "Popular
 * in" row for each category the person picked. A row with nothing in it is not
 * drawn.
 */
object PodcastDashboard {
    /** How many new episodes show before "All new episodes", and the most loaded. */
    const val NEW_PREVIEW = 5
    const val NEW_LIMIT = 50

    /** One row of the page, top to bottom. [key] is its key in the page's list. */
    sealed interface Row {
        val key: String
    }

    /** Episodes part way through, each one press from playing where it stopped. */
    data class ContinueRow(val episodes: List<PodcastEpisode>) : Row {
        override val key get() = "continue"
    }

    /** The new episodes shown, and the button under them ("All 12 new episodes", "Fewer"), if any. */
    data class NewRow(val episodes: List<PodcastEpisode>, val more: String?) : Row {
        override val key get() = "new"
    }

    data class ShowsRow(val shows: List<Podcast>) : Row {
        override val key get() = "shows"
    }

    /** No subscriptions yet: what to say instead of Your shows. */
    data class NoShows(val text: String) : Row {
        override val key get() = "none"
    }

    data class PopularRow(val category: PodcastCategory, val shows: List<PodcastDirectoryShow>) : Row {
        override val key get() = "chart:${category.id}"
        val title get() = rowTitle(category)
    }

    /** A chart Apple did not answer for: its title, why, and Try again. */
    data class PopularFailed(val category: PodcastCategory, val message: String) : Row {
        override val key get() = "chart:${category.id}"
        val title get() = rowTitle(category)
    }

    /**
     * The page. [search] is GET /me's podcast_search. [categoriesButton] is the
     * button's label, null until the categories have loaded.
     */
    data class Page(val search: Boolean, val categoriesButton: String?, val rows: List<Row>)

    fun page(
        search: Boolean,
        continuing: List<PodcastEpisode>,
        fresh: List<PodcastEpisode>,
        shows: List<Podcast>,
        allNew: Boolean,
        categories: PodcastCategories?,
        charts: Map<Int, LoadState<List<PodcastDirectoryShow>>>,
    ): Page {
        val rows = ArrayList<Row>()
        val going = continuing.distinctBy { it.id }
        if (going.isNotEmpty()) rows += ContinueRow(going)
        val news = fresh.distinctBy { it.id }
        if (news.isNotEmpty()) {
            val more = when {
                news.size <= NEW_PREVIEW -> null
                allNew -> "Fewer"
                // At the limit there may be more than were loaded, so no count.
                news.size >= NEW_LIMIT -> "The ${news.size} newest episodes"
                else -> "All ${news.size} new episodes"
            }
            rows += NewRow(if (allNew) news else news.take(NEW_PREVIEW), more)
        }
        val mine = shows.distinctBy { it.id }
        rows += if (mine.isNotEmpty()) {
            ShowsRow(mine)
        } else {
            NoShows(
                if (search) "No podcasts yet. Search for a show above, or pick one from Popular."
                else "No podcasts yet. Subscribe to a show in VCRX on the web or on your phone, and it shows here.",
            )
        }
        if (search && categories != null) {
            for (c in pickedRows(categories)) {
                when (val chart = charts[c.id]) {
                    is LoadState.Ready -> eachFeedOnce(chart.value).takeIf { it.isNotEmpty() }?.let { rows += PopularRow(c, it) }
                    is LoadState.Failed -> rows += PopularFailed(c, chart.error.message ?: "Apple's podcast charts did not answer.")
                    // Still loading: the row appears when it has shows.
                    else -> Unit
                }
            }
        }
        val button = if (search && categories != null) (if (pickedRows(categories).isEmpty()) "Choose categories" else "Categories") else null
        return Page(search, button, rows)
    }

    /** Ask for categories on opening Podcasts: search is on and this person has never chosen. */
    fun shouldAsk(search: Boolean, c: PodcastCategories?): Boolean = search && c != null && !c.chosen

    /** The person's picked categories, in the order picked, leaving out any the server no longer lists. */
    fun pickedRows(c: PodcastCategories): List<PodcastCategory> {
        val byId = c.categories.associateBy { it.id }
        return c.picked.distinct().mapNotNull { byId[it] }
    }

    /** "Popular in Comedy". */
    fun rowTitle(c: PodcastCategory): String = "Popular in ${c.name}"

    /** Picks or unpicks [id]: a new pick goes last, so rows keep the order they were picked in. */
    fun toggle(picked: List<Int>, id: Int): List<Int> = if (id in picked) picked - id else picked + id

    /** Each feed once, first kept, blank feeds dropped: a list keyed by feed would crash on a repeat. */
    fun eachFeedOnce(shows: List<PodcastDirectoryShow>): List<PodcastDirectoryShow> =
        shows.filter { it.feedUrl.isNotBlank() }.distinctBy { it.feedUrl }

    /**
     * The person's show for a search result or Popular show, by its feed URL in
     * their own list of shows, as the server marks them. That list loads again
     * after every subscribe, so this is always the server's word: the page keeps
     * no marks of its own (the phone's marks raced; the web's way did not).
     */
    fun subscribedId(feedUrl: String, shows: List<Podcast>): Long? =
        if (feedUrl.isBlank()) null else shows.firstOrNull { it.feedUrl == feedUrl }?.id

    /** What a press on a search result or Popular show does. */
    sealed interface Press {
        data class Open(val podcastId: Long) : Press
        data object Subscribe : Press

        /** A subscribe to it is running, or it has no feed: nothing. */
        data object Wait : Press
    }

    fun press(feedUrl: String, subscribedId: Long?, adding: Boolean): Press = when {
        subscribedId != null -> Press.Open(subscribedId)
        adding || feedUrl.isBlank() -> Press.Wait
        else -> Press.Subscribe
    }

    /** The label on a search result or Popular show. */
    fun subscribeLabel(subscribedId: Long?, adding: Boolean): String = when {
        subscribedId != null -> "Subscribed"
        adding -> "Adding"
        else -> "Subscribe"
    }

    /** The line under a directory show's title: its author, its genre in search, Explicit when Apple marks it. */
    fun note(show: PodcastDirectoryShow, withGenre: Boolean = false): String = listOfNotNull(
        show.author.takeIf { it.isNotBlank() },
        show.genre.takeIf { withGenre && it.isNotBlank() },
        "Explicit".takeIf { show.explicit },
    ).joinToString(" · ")
}
