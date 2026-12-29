package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.HomeResponse
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.WatchState
import io.github.pete_builds.vcrx.tv.settings.HomeLayout
import io.github.pete_builds.vcrx.tv.settings.HomePrefs
import io.github.pete_builds.vcrx.tv.ui.components.CardShape
import io.github.pete_builds.vcrx.tv.ui.components.ItemCard
import io.github.pete_builds.vcrx.tv.ui.components.LoadState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * How much of Home and of a poster grid is drawn again when a little changes.
 * The real cards and rows run here; [CompositionCounter] counts them. Each rule
 * has a control: the shape that breaks it, counted the same way.
 */
@OptIn(ExperimentalFoundationApi::class)
class HomeRecompositionTest {
    private val tapes = List(12) { Item(id = it + 1L, kind = "movie", title = "Tape ${it + 1}", genres = listOf("Drama"), runtimeMs = 6_000_000) }
    private val shown = ShownRows().apply { show(answer(tapes)) }
    private val row get() = (shown.state as LoadState.Ready).value.single()
    private var hero by mutableStateOf<Item?>(tapes[0])
    private val focus = BrowseFocus().apply { toContent = false }

    /** What Home's request gives: every row and title is a new object each time, changed or not. */
    private fun answer(items: List<Item>): List<HomeRow> {
        val sent = ApiJson.encodeToString(HomeResponse(listOf(HomeRow("recent", "Recently added", items = items))))
        return ApiJson.decodeFromString<HomeResponse>(sent).rows
    }

    /** As the view models of Home and of a library do after playback. */
    private fun refresh(change: (Item) -> Item = { it }) {
        shown.show(HomeRows.toShow(answer(row.items.map(change))))
    }

    private fun watch(id: Long, watch: WatchState) = refresh { if (it.id == id) it.copy(watch = watch) else it }

    /** One film's progress, then watched, then the same answer from the server again. */
    private fun CompositionCounter.cardsDrawn(): List<Int> = listOf(
        during { watch(5, WatchState(positionMs = 1_200_000)) },
        during { watch(5, WatchState(played = true)) },
        during { refresh() },
    ).map { it["ItemCard"] ?: 0 }

    @Test
    fun aHomeRowRedrawsOnlyTheCardThatChanged() = countInBrowse({
        val row = row
        row.items.forEachIndexed { i, item -> key(item.id) { HomeCard(row.id, item, CardShape.Poster, focus, i == 0, {}, testActions) } }
    }) {
        assertEquals(listOf(1, 1, 0), cardsDrawn())
    }

    @Test
    fun controlACardThatHoldsItsRowIsRedrawnWithEveryOther() = countInBrowse({
        val row = row
        row.items.forEach { item -> key(item.id) { ItemCard(item, onClick = { focus.restoreRowId = row.id }) } }
    }) {
        assertEquals(listOf(12, 12, 0), cardsDrawn())
    }

    /** The control: the answer as it is decoded, with none of the objects on screen kept. */
    @Test
    fun controlNewObjectsForTheSameTitlesRedrawEveryCard() {
        var rows by mutableStateOf(answer(tapes))
        countInBrowse({
            val row = rows.single()
            row.items.forEachIndexed { i, item -> key(item.id) { HomeCard(row.id, item, CardShape.Poster, focus, i == 0, {}, testActions) } }
        }) {
            assertEquals(12, during { rows = answer(tapes.map { if (it.id == 5L) it.copy(watch = WatchState(played = true)) else it }) }["ItemCard"])
        }
    }

    @Test
    fun theNextPageOfAGridDrawsItsOwnCardsOnly() {
        var items by mutableStateOf(tapes)
        countInBrowse({ items.forEachIndexed { i, item -> key(item.id) { GridCard(item, i, focus) } } }) {
            // As the library's view model adds a page.
            assertEquals(12, during { items = items + tapes.map { it.copy(id = it.id + 12) } }["ItemCard"])
        }
    }

    /** Five presses along a row: the hero follows, the rows stay as they are. */
    private fun CompositionCounter.fivePresses() = run {
        var heroes = 0
        var lists = 0
        for (i in 1..5) during { hero = tapes[i] }.let { runs ->
            heroes += runs["HomeHero"] ?: 0
            lists += runs["LazyColumn"] ?: 0
        }
        heroes to lists
    }

    @Test
    fun movingAlongARowRedrawsTheHeroAndNotTheRows() {
        val rows = listOf(HomeRow("recent", "Recently added", items = tapes))
        countInBrowse({ HomeContent(rows, null, focus, { hero }, { false }, { null }, {}, {}) }) {
            assertEquals(5 to 0, fivePresses())
        }
        // The same with the way in to the picks among them.
        hero = tapes[0]
        countInBrowse({ HomeContent(rows, null, focus, { hero }, { false }, { null }, {}, {}, picks = true) }) {
            assertEquals(5 to 0, fivePresses())
        }
    }

    @Test
    fun controlRowsPutInOrderBesideTheHeroAreBuiltAgain() {
        val loaded = listOf(HomeRow("recent", "Recently added", items = tapes))
        countInBrowse({
            // A new list on every pass, and the hero read in the same function.
            val rows = HomeLayout.arrange(loaded, HomePrefs()) { it.id }
            Column {
                HomeHero(checkNotNull(hero), featured = false)
                LazyColumn { items(rows, key = { it.id }) { row -> HomeRowView(row, focus, false, { hero = it }, RowsSnapThemselves) } }
            }
        }) {
            assertEquals(5 to 5, fivePresses())
        }
    }
}
