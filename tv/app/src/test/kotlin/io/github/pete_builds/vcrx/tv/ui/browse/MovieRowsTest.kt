package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.tv.net.CollectionInfo
import io.github.pete_builds.vcrx.tv.net.HomeRow
import io.github.pete_builds.vcrx.tv.net.Item
import io.github.pete_builds.vcrx.tv.net.WatchState
import org.junit.Assert.assertEquals
import org.junit.Test

/** A movie library opens on Home-style rows of movie posters (Pete, 2026-12-10). */
class MovieRowsTest {
    private val films = 1L
    private val other = 4L

    private fun movie(id: Long, lib: Long = films) = Item(id = id, kind = "movie", libraryId = lib, title = "Movie $id", hasPoster = true)
    private fun show(id: Long) = Item(id = id, kind = "show", libraryId = 2, title = "Show $id")
    private fun episode(id: Long) = Item(
        id = id, kind = "episode", libraryId = 2, title = "Ep $id", showId = 7, showTitle = "Show 7",
        watch = WatchState(positionMs = 10),
    )
    private fun row(id: String, vararg items: Item) = HomeRow(id = id, title = id, items = items.toList())
    private fun three(from: Long) = arrayOf(movie(from), movie(from + 1), movie(from + 2))

    @Test
    fun rowsFollowTheMoviesTabsOrder() {
        // Home's own order, which the page rearranges.
        val home = listOf(
            row("top_rated_movies", *three(60)),
            row("unwatched_gems", *three(50)),
            row("recently_released", *three(40)),
            row("seasonal:christmas", *three(30), show(31)),
            row("recently_added_movies:$films", *three(20)),
            row("up_next_movies", *three(10)),
            row("continue_watching", episode(5), movie(1)),
            row("genre:Comedy", *three(70)),
            row("collection:9", *three(80)),
        )
        val collections = listOf(row("collection:9", *three(80)), row("collection:12", *three(90)))
        val genres = listOf("comedy" to three(100).toList(), "Drama" to three(110).toList())
        val rows = MovieRows.build(films, home, collections, setOf(9L, 12L), genres)
        assertEquals(
            listOf(
                "continue_watching", "up_next_movies", "recently_added_movies:$films", "seasonal:christmas", "recently_released",
                "unwatched_gems", "top_rated_movies", "genre:Comedy", "collection:9", "collection:12", "genre:Drama",
            ),
            rows.map { it.id },
        )
        assertEquals("Recently Added", rows[2].title)
        // Every row is this library's films only: the episode and the show drop out.
        assertEquals(listOf(1L), rows[0].items.map { it.id })
        assertEquals(listOf(30L, 31L, 32L), rows[3].items.map { it.id })
        rows.forEach { r -> r.items.forEach { assertEquals("movie", it.kind); assertEquals(films, it.libraryId) } }
    }

    @Test
    fun continueWatchingAndUpNextShowWithOneFilmButOtherRowsNeedThree() {
        val home = listOf(
            row("continue_watching", movie(1)),
            row("up_next_movies", movie(2)),
            row("recently_released", movie(3), movie(4)),
            row("unwatched_gems", movie(5), movie(6), movie(7)),
        )
        val rows = MovieRows.build(films, home, listOf(row("collection:9", movie(8), movie(9))), setOf(9L), listOf("Drama" to listOf(movie(10))))
        assertEquals(listOf("continue_watching", "up_next_movies", "unwatched_gems"), rows.map { it.id })
    }

    @Test
    fun anotherLibrarysFilmsAndShowsNeverAppear() {
        val home = listOf(
            // Only episodes, and a film from another movie library: nothing to continue here.
            row("continue_watching", episode(5), movie(1, lib = other)),
            row("up_next_movies", movie(2, lib = other)),
            // Another library's Recently Added is not this one's.
            row("recently_added_movies:$other", movie(11, lib = other), movie(12, lib = other), movie(13, lib = other)),
            // Mixed rows keep this library's films; a row left short vanishes.
            row(
                "trending", movie(20), movie(21), movie(22), movie(23, lib = other), show(24),
                Item(id = 25, kind = "show", libraryId = films, title = "A show filed with the films"),
            ),
            row("top_rated_shows", show(30), show(31), show(32)),
            row("because_you_watched:9", movie(40), movie(41, lib = other), movie(42, lib = other), show(43)),
        )
        val rows = MovieRows.build(films, home, emptyList(), emptySet(), emptyList())
        assertEquals(listOf("trending"), rows.map { it.id })
        assertEquals(listOf(20L, 21L, 22L), rows[0].items.map { it.id })
    }

    @Test
    fun aRepeatedFilmIsOneCard() {
        val rows = MovieRows.build(films, listOf(row("trending", movie(1), movie(2), movie(1), movie(3))), emptyList(), emptySet(), emptyList())
        assertEquals(listOf(1L, 2L, 3L), rows[0].items.map { it.id })
    }

    @Test
    fun topCollectionsAreFilmSeriesFirstThenTheLargestWithEnoughFilms() {
        val all = listOf(
            CollectionInfo(1, films, "Pair Collection", itemCount = 2, franchise = true),
            CollectionInfo(2, films, "b series", itemCount = 8, franchise = true),
            CollectionInfo(3, films, "A Series", itemCount = 8, franchise = true),
            CollectionInfo(4, films, "Trilogy", itemCount = 3, franchise = true),
            CollectionInfo(5, films, "Every Comedy", itemCount = 300),
            CollectionInfo(6, films, "Five", itemCount = 5),
        )
        assertEquals(listOf(3L, 2L, 4L, 5L), MovieRows.topCollections(all).map { it.id })
    }

    @Test
    fun aHomeCollectionHiddenFromTheLibraryStaysOff() {
        // Collection 9 shows on Home but not on the library's own page; 10 shows on both.
        val home = listOf(row("collection:9", *three(1)), row("collection:10", *three(10)))
        assertEquals(listOf("collection:10"), MovieRows.build(films, home, emptyList(), setOf(10L), emptyList()).map { it.id })
    }

    @Test
    fun aLibrarysOwnPersonalRowsReplaceHomesAndHiddenOnesStayHidden() {
        val home = listOf(
            row("continue_watching", *Array(20) { episode(100L + it) }),
            row("trending", *three(1)),
        )
        val own = listOf(row("continue_watching:$films", movie(50)), row("up_next_movies:$films", movie(60)))
        val merged = LibraryRows.withOwnRows(home, own)
        // Home's twenty episodes crowded the paused film out; the library's own row has it.
        assertEquals(listOf("continue_watching", "trending"), merged.map { it.id })
        assertEquals(listOf(50L), merged[0].items.map { it.id })
        // Up Next was hidden in Customize Home (absent from Home), so it stays out.
        assertEquals(listOf("continue_watching", "trending"), MovieRows.build(films, merged, emptyList(), emptySet(), emptyList()).map { it.id })
        // An own row that did not load leaves Home's.
        assertEquals(home, LibraryRows.withOwnRows(home, emptyList()))
    }
}
