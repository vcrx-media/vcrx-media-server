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
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.WatchState
import io.github.pete_builds.vcrx.tv.settings.HomeLayout
import io.github.pete_builds.vcrx.tv.settings.HomePrefs
import io.github.pete_builds.vcrx.tv.ui.components.CardShape
import io.github.pete_builds.vcrx.tv.ui.components.ItemCard
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * How much of Home and of a poster grid is drawn again when a little changes.
 * The real cards and rows run here; [CompositionCounter] counts them. Each rule
 * has a control: the shape that breaks it, counted the same way.
 */
@OptIn(ExperimentalFoundationApi::class)
class HomeRecompositionTest {
    private val tapes = List(12) { Item(id = it + 1L, kind = "movie", title = "Tape ${it + 1}", runtimeMs = 6_000_000) }
    private var shown by mutableStateOf(tapes)
    private var hero by mutableStateOf<Item?>(tapes[0])
    private val focus = BrowseFocus().apply { toContent = false }

    private fun change(id: Long, watch: WatchState) {
        shown = shown.map { if (it.id == id) it.copy(watch = watch) else it }
    }

    /** One film's progress, then watched, then the same answer from the server again. */
    private fun CompositionCounter.cardsDrawn(): List<Int> = listOf(
        during { change(5, WatchState(positionMs = 1_200_000)) },
        during { change(5, WatchState(played = true)) },
        during { shown = shown.map { it.copy() } },
    ).map { it["ItemCard"] ?: 0 }

    @Test
    fun aHomeRowRedrawsOnlyTheCardThatChanged() = countInBrowse({
        val row = HomeRow("recent", "Recently added", items = shown)
        row.items.forEachIndexed { i, item -> key(item.id) { HomeCard(row.id, item, CardShape.Poster, focus, i == 0, {}, testActions) } }
    }) {
        assertEquals(listOf(1, 1, 0), cardsDrawn())
    }

    @Test
    fun controlACardThatHoldsItsRowIsRedrawnWithEveryOther() = countInBrowse({
        val row = HomeRow("recent", "Recently added", items = shown)
        row.items.forEach { item -> key(item.id) { ItemCard(item, onClick = { focus.restoreRowId = row.id }) } }
    }) {
        assertEquals(listOf(12, 12, 0), cardsDrawn())
    }

    @Test
    fun aPosterGridRedrawsOnlyTheCardThatChanged() = countInBrowse({
        shown.forEachIndexed { i, item -> key(item.id) { GridCard(item, i, focus) } }
    }) {
        assertEquals(listOf(1, 1, 0), cardsDrawn())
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
