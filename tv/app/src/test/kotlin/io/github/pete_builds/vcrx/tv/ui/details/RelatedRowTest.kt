package io.github.pete_builds.vcrx.tv.ui.details

import io.github.pete_builds.vcrx.net.Item
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedRowTest {
    private fun item(kind: String, showId: Long? = null) = Item(id = 5, kind = kind, title = "Title", showId = showId)

    @Test
    fun aPageShowsItsOwnRowOrItsShows() {
        assertEquals(5L, relatedIdOf(item("movie")))
        assertEquals(5L, relatedIdOf(item("show")))
        assertEquals(9L, relatedIdOf(item("season", showId = 9)))
        assertEquals(9L, relatedIdOf(item("episode", showId = 9)))
        assertEquals(null, relatedIdOf(item("episode")))
    }

    @Test
    fun everyLoadFetchesTheRowAgain() = runBlocking {
        var answer = listOf(Item(id = 7, kind = "movie", title = "Before"))
        val row = RelatedState { answer }
        row.load(item("movie"))
        assertEquals(answer, row.items)

        // Back from a related title that was watched meanwhile.
        answer = listOf(Item(id = 7, kind = "movie", title = "After"))
        row.load(item("movie"))
        assertEquals(answer, row.items)

        val shown = answer
        answer = emptyList()
        row.load(item("movie"))
        assertEquals(shown, row.items)
    }

    @Test
    fun focusIsLostOnlyWhenItsCardLeftTheRow() {
        val row = listOf(Item(id = 7, kind = "movie", title = "Stays"))
        assertEquals(true, cardGone(8, row))
        assertEquals(false, cardGone(7, row))
        assertEquals(false, cardGone(null, row))
    }
}
