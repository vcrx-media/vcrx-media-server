package io.github.pete_builds.vcrx.tv.ui.details

import io.github.pete_builds.vcrx.net.Item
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
}
