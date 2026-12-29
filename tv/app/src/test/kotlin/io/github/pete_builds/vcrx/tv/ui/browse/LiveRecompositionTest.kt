package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.LiveChannel
import org.junit.Assert.assertEquals
import org.junit.Test

/** Adding an IPTV channel to Favourites redraws that channel's cards, not the whole lineup. */
class LiveRecompositionTest {
    private val channels = List(12) { LiveChannel(id = it + 1L, number = "${it + 1}", name = "Channel ${it + 1}", group = if (it < 6) "News" else "Movies") }
    private var favourites by mutableStateOf(setOf(1L))
    private val focus = BrowseFocus().apply { toContent = false }
    private val guideButton = FocusRequester()
    private lateinit var hold: (String, Long) -> Unit

    private fun flip(id: Long) {
        favourites = if (id in favourites) favourites - id else favourites + id
    }

    /** The page's cards; [holding] makes the function a held card calls. */
    @Composable
    private fun Cards(holding: @Composable (List<LiveRow>) -> (String, Long) -> Unit) {
        val rows = remember(favourites) { LiveRows.build(channels, favourites, emptyList()) }
        val onHold = holding(rows)
        hold = onHold
        // Keyed as the lists on the page are.
        rows.forEachIndexed { index, row ->
            key(row.id) {
                row.channels.forEachIndexed { i, c ->
                    key(c.id) {
                        LiveCard(row.id, c, now = 0, c.id in favourites, first = index == 0 && i == 0, focus, { _, _ -> }, onHold, above = if (index == 0) guideButton else null)
                    }
                }
            }
        }
    }

    private fun CompositionCounter.cardsAfterHolding(id: Long) = during { hold("group:News", id) }["LiveCard"] ?: 0

    @Test
    fun aNewFavouriteRedrawsItsOwnCards() = countInBrowse({
        Cards { rows -> rememberFavouriteToggle(rows, focus, rememberLazyListState(), remember { HashMap() }, { favourites }, ::flip) }
    }) {
        // Its star in the News row, and its new card among the Favourites.
        assertEquals(2, cardsAfterHolding(3))
        assertEquals(1, cardsAfterHolding(3))
    }

    /** The Favorites row comes in above the others: only the row that was first is drawn again, as Up no longer goes to Guide from it. */
    @Test
    fun theFirstFavouriteLeavesTheRowsBelowAlone() {
        favourites = emptySet()
        countInBrowse({
            Cards { rows -> rememberFavouriteToggle(rows, focus, rememberLazyListState(), remember { HashMap() }, { favourites }, ::flip) }
        }) {
            assertEquals(1 + 6, cardsAfterHolding(3))
        }
    }

    @Test
    fun controlAFunctionThatHoldsTheRowsRedrawsEveryCard() = countInBrowse({
        Cards { rows -> { _, id -> if (rows.isNotEmpty()) flip(id) } }
    }) {
        // One card for each of the 12 channels, and the two favourites.
        assertEquals(14, cardsAfterHolding(3))
    }
}
