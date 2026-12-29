package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ItemsResponse
import io.github.pete_builds.vcrx.net.keeping
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Search is the phone's one list that changes while it is on screen: Home and a
 * library load again from nothing. The next letter draws the titles it adds, and
 * leaves the cards it keeps alone.
 */
class BrowseRecompositionTest {
    private val tapes = List(12) { Item(id = it + 1L, kind = "movie", title = "Tape ${it + 1}", genres = listOf("Drama"), runtimeMs = 6_000_000) }
    private var shown by mutableStateOf(tapes.take(10))
    private val open: (Long) -> Unit = {}

    /** What the search gives: new objects each time, changed or not. */
    private fun answer(items: List<Item>): List<Item> =
        ApiJson.decodeFromString<ItemsResponse>(ApiJson.encodeToString(ItemsResponse(items))).items

    private fun cardsDrawn(expected: Int, change: () -> Unit) = CompositionCounter.of({
        // As ItemGrid calls it.
        shown.forEach { item -> key(item.id) { PosterCard(item, null, onClick = { open(item.id) }) } }
    }) {
        assertEquals(expected, during(change)["PosterCard"] ?: 0)
    }

    @Test
    fun aSearchDrawsOnlyTheTitlesItAdds() = cardsDrawn(2) { shown = answer(tapes.drop(3)).keeping(shown) }

    @Test
    fun controlNewObjectsForTheSameTitlesRedrawEveryCard() = cardsDrawn(9) { shown = answer(tapes.drop(3)) }
}
