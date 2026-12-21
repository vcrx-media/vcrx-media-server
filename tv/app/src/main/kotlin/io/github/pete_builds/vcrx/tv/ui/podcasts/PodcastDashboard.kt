package io.github.pete_builds.vcrx.tv.ui.podcasts

import io.github.pete_builds.vcrx.tv.music.MusicState
import io.github.pete_builds.vcrx.tv.net.Podcast
import io.github.pete_builds.vcrx.tv.net.PodcastCategories
import io.github.pete_builds.vcrx.tv.net.PodcastCategory
import io.github.pete_builds.vcrx.tv.net.PodcastDirectoryShow
import io.github.pete_builds.vcrx.tv.net.PodcastEpisode
import io.github.pete_builds.vcrx.tv.net.ApiException
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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
     * after every subscribe, so this is the server's word: the phone's marks of its
     * own raced; the web's way did not. The one thing kept besides is [confirmed]:
     * the server's own answer to a subscribe (feed to show id), until a list loaded
     * after it replaces it, so a failed reload does not read Subscribe and post again.
     */
    fun subscribedId(feedUrl: String, shows: List<Podcast>, confirmed: Map<String, Long> = emptyMap()): Long? =
        if (feedUrl.isBlank()) null else shows.firstOrNull { it.feedUrl == feedUrl }?.id ?: confirmed[feedUrl]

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

    // Podcast cards share Browse's focus memory with the other sections, under ids
    // that cannot clash with an item's, an album's, an artist's, a band's or a book's.
    fun podcastKey(id: Long): Long = -(id + (2L shl 40))
    fun episodeKey(id: Long): Long = -(id + (5L shl 40))
    fun directoryKey(feedUrl: String): Long = -((feedUrl.hashCode().toLong() and 0xffffffffL) + (6L shl 40))

    /** Which card takes focus back on return: BrowseFocus.restoreItemId and restoreRowId. */
    data class Restore(val itemId: Long, val rowId: String?)

    /**
     * An episode is found again by its id in whichever row it is in now, not the row
     * it was pressed in: the server moves an episode that was listened to from New
     * episodes (not started) to Continue listening.
     */
    fun episodeRestore(episodeId: Long): Restore = Restore(episodeKey(episodeId), null)

    /** A card on the page, as a restore finds it: by its focus key and row; an episode's in any row ([episodeRestore]). */
    data class Card(val itemId: Long, val rowId: String, val episode: Boolean)

    fun cards(page: Page): Set<Card> = page.rows.flatMapTo(HashSet()) { row ->
        when (row) {
            is ContinueRow -> row.episodes.map { Card(episodeKey(it.id), row.key, episode = true) }
            is NewRow -> row.episodes.map { Card(episodeKey(it.id), row.key, episode = true) }
            is ShowsRow -> row.shows.map { Card(podcastKey(it.id), row.key, episode = false) }
            is PopularRow -> row.shows.map { Card(directoryKey(it.feedUrl), row.key, episode = false) }
            is NoShows, is PopularFailed -> emptyList()
        }
    }

    /**
     * A restore that no card on the page can take: the item in the same row, or for
     * a restore with no row, an episode with that id in any row. A show or a Popular
     * card always names its row, since one show can sit in two Popular rows.
     */
    fun restoreLost(itemId: Long?, rowId: String?, cards: Set<Card>): Boolean =
        itemId != null && cards.none { it.itemId == itemId && (it.rowId == rowId || (rowId == null && it.episode)) }

    enum class RestoreStep { None, Wait, Apply, Lost }

    /**
     * What to do with the card to return to. While the entry's reload is still out
     * ([settled] false) it waits: the rows on screen are the old ones, and an episode
     * may be about to move rows. Then it is applied, or cleared when no card can take
     * it, since left set on Browse's shared focus memory it would stop the rail
     * handing focus to the first card or to Search.
     */
    fun restoreStep(settled: Boolean, itemId: Long?, rowId: String?, cards: Set<Card>): RestoreStep = when {
        itemId == null -> RestoreStep.None
        !settled -> RestoreStep.Wait
        restoreLost(itemId, rowId, cards) -> RestoreStep.Lost
        else -> RestoreStep.Apply
    }

    /** A Try again that worked hands focus to the row only if the button still had it when the answer came. */
    fun focusAfterRetry(retry: Boolean, focusedRetry: Int?, genreId: Int): Boolean = retry && focusedRetry == genreId

    /**
     * Whether a Continue listening press still plays once the server has said where
     * the episode stands: not if something else was put in the player while it asked
     * ([MusicState.session] moved on, or another episode or track is current). The web
     * checks the same (views/podcasts.js, continueCard).
     */
    fun resumeStillApplies(pressed: MusicState, now: MusicState): Boolean =
        pressed.session == now.session && pressed.episode?.id == now.episode?.id &&
            // A music queue moving on by itself (same session, same queue) is not something new (#196).
            (pressed.current?.id == now.current?.id || (pressed.queue.isNotEmpty() && pressed.queue.map { it.id } == now.queue.map { it.id }))

    /** How near the end a paused episode counts as finished: a skip forward stops half a second short of it. */
    const val END_SLACK_MS = 1_000L

    /** The player played its episode to the end, or stopped within [END_SLACK_MS] of it. */
    fun atEnd(s: MusicState): Boolean = s.ended || (!s.playing && s.durationMs > 0 && s.positionMs >= s.durationMs - END_SLACK_MS)

    /**
     * Whether the player holds [episodeId] so a Continue press carries on from the
     * player's own place. One at its end does not count: play would play nothing,
     * so the press asks the server and starts it again from its place there.
     */
    fun holds(s: MusicState, episodeId: Long): Boolean = s.episode?.id == episodeId && !atEnd(s)

    /** How long a Popular chart is shown before it is asked for again; the server keeps each for 4 hours. */
    const val CHART_MAX_AGE_MS = 60 * 60 * 1000L

    fun chartStale(loadedAtMs: Long?, nowMs: Long): Boolean = loadedAtMs == null || nowMs - loadedAtMs >= CHART_MAX_AGE_MS

    /** What Back does on the category picker. */
    sealed interface PickerBack {
        data class Save(val picks: List<Int>) : PickerBack
        data object Close : PickerBack
    }

    /**
     * On first open Back saves the chips toggled so far (none when none are, so the
     * question is asked once, as Skip does); later it closes without saving.
     */
    fun pickerBack(firstOpen: Boolean, picks: List<Int>): PickerBack = if (firstOpen) PickerBack.Save(picks) else PickerBack.Close
}

/**
 * Continue listening's truth is the server's list, as on the web since #182: after
 * the player saves a place, wait [quietMs] for the saves to stop, then ask again and
 * replace the row with the answer. Each ask takes a number and only the newest ask's
 * answer is published, so a refetch never lands over a newer answer, whether that
 * came from another refetch or from the whole page's load, which numbers its own ask
 * with [ask].
 */
class Refetch<T>(
    private val scope: CoroutineScope,
    private val quietMs: Long,
    private val fetch: suspend () -> T,
    /** The newest ask's answer, with that ask's number. */
    private val publish: (T, Int) -> Unit,
) {
    private var job: Job? = null
    private var asked = 0

    /** A number for an ask about to be made; [isLatest] says whether its answer may be published. */
    fun ask(): Int = ++asked

    fun isLatest(token: Int): Boolean = token == asked

    /** Something changed: ask again once things are quiet, replacing a wait or an ask still running. */
    fun poke() {
        job?.cancel()
        job = scope.launch {
            delay(quietMs)
            val token = ask()
            val answer = try {
                fetch()
            } catch (_: ApiException) {
                return@launch
            }
            if (isLatest(token)) publish(answer, token)
        }
    }
}
