package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.compose.CompositionCounter
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.WatchState
import org.junit.Assert.assertEquals
import org.junit.Test

/** One title's progress or watched mark redraws its own card on Home and in a grid, and no other. */
class BrowseRecompositionTest {
    private val tapes = List(12) { Item(id = it + 1L, kind = "movie", title = "Tape ${it + 1}", runtimeMs = 6_000_000) }
    private var shown by mutableStateOf(tapes)
    private val open: (Long) -> Unit = {}

    private fun change(id: Long, watch: WatchState) {
        shown = shown.map { if (it.id == id) it.copy(watch = watch) else it }
    }

    /** One film's progress, then watched, then the same answer from the server again. */
    private fun CompositionCounter.cardsDrawn(): List<Int> = listOf(
        during { change(5, WatchState(positionMs = 1_200_000)) },
        during { change(5, WatchState(played = true)) },
        during { shown = shown.map { it.copy() } },
    ).map { it["PosterCard"] ?: 0 }

    @Test
    fun onlyTheCardThatChangedIsRedrawn() = CompositionCounter.of({
        // As HomeScreen and ItemGrid call it.
        shown.forEach { item -> key(item.id) { PosterCard(item, null, onClick = { open(item.id) }) } }
    }) {
        assertEquals(listOf(1, 1, 0), cardsDrawn())
    }

    @Test
    fun controlACardThatHoldsTheWholeListIsRedrawnWithEveryOther() = CompositionCounter.of({
        val all = shown
        all.forEach { item -> key(item.id) { PosterCard(item, null, onClick = { open(all.first().id) }) } }
    }) {
        assertEquals(listOf(12, 12, 0), cardsDrawn())
    }
}
