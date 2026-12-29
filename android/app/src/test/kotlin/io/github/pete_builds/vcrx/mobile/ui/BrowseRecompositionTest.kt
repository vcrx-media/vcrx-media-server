package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ItemsResponse
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Search changes while it is on screen, where Home loads again from nothing (a library
 * is in [LibraryModelTest]). The next letter draws the titles it adds, and
 * leaves the cards it keeps alone.
 */
class BrowseRecompositionTest {
    private val tapes = List(12) { Item(id = it + 1L, kind = "movie", title = "Tape ${it + 1}", genres = listOf("Drama"), runtimeMs = 6_000_000) }
    private val open: (Long) -> Unit = {}

    /** What the search gives: new objects each time, changed or not. */
    private fun answer(items: List<Item>): List<Item> =
        ApiJson.decodeFromString<ItemsResponse>(ApiJson.encodeToString(ItemsResponse(items))).items

    private fun cardsDrawn(titles: () -> List<Item>, change: () -> Unit): Int {
        var drawn = 0
        CompositionCounter.of({
            // As ItemGrid calls it.
            titles().forEach { item -> key(item.id) { PosterCard(item, null, onClick = { open(item.id) }) } }
        }) { drawn = during(change)["PosterCard"] ?: 0 }
        return drawn
    }

    @Test
    fun aSearchDrawsOnlyTheTitlesItAdds() {
        val results = SearchResults().apply { show(answer(tapes.take(10))) }
        assertEquals(2, cardsDrawn({ results.titles }) { results.show(answer(tapes.drop(3))) })
    }

    /** The control: the answer as it is decoded, with none of the objects on screen kept. */
    @Test
    fun controlNewObjectsForTheSameTitlesRedrawEveryCard() {
        var titles by mutableStateOf(answer(tapes.take(10)))
        assertEquals(9, cardsDrawn({ titles }) { titles = answer(tapes.drop(3)) })
    }
}
