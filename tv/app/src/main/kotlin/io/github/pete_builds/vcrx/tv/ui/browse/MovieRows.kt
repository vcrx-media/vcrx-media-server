package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.tv.net.CollectionInfo
import io.github.pete_builds.vcrx.tv.net.HomeRow
import io.github.pete_builds.vcrx.tv.net.Item

/**
 * The rows a movie library opens on, as a TV library does ([ShowRows]) (Pete,
 * 2026-12-10: "movies tab is still vanilla. needs to show continue watching,
 * up next, holidays, genres like the tv tab"). Built on the client from Home's
 * rows narrowed to this library's films, then the library's largest
 * collections and leading genres. Every card is a movie poster.
 */
object MovieRows {
    /** The server's Up Next row for films: the next film of each series you have started. */
    const val UP_NEXT = "up_next_movies"

    /** Whether [rowId] is Up Next for films: Home's, or one library's ("up_next_movies:3"). */
    fun isUpNext(rowId: String): Boolean = rowId == UP_NEXT || rowId.startsWith("$UP_NEXT:")

    /** How many of the library's own collections the page adds, film series first, then the largest. */
    const val COLLECTION_ROWS = 4

    /** How many films each collection row asks for. */
    const val COLLECTION_ROW_ITEMS = 20

    /** [items] that are films in this library, each once. */
    fun movies(items: List<Item>, libraryId: Long): List<Item> =
        items.filter { it.kind == "movie" && it.libraryId == libraryId }.distinctBy { it.id }

    /**
     * The page: Continue Watching, Up Next (both worth a row with one film),
     * this library's Recently Added, the seasonal rows in season, Recently
     * Released, Unwatched Gems, then Home's other rows narrowed to this
     * library in Home's own order, then [collections], then [genres] (name to
     * its newest films) for the genres no earlier row covers. Other rows
     * under [ShowRows.MIN_ITEMS] films are dropped, and so is a Home
     * collection row whose collection is not in [shelf], the ids of the
     * library's own collections (one shown on Home but hidden from the
     * library's page).
     */
    fun build(
        libraryId: Long,
        home: List<HomeRow>,
        collections: List<HomeRow>,
        shelf: Set<Long>,
        genres: List<Pair<String, List<Item>>>,
    ): List<HomeRow> {
        val page = LibraryRows(libraryId) { movies(it, libraryId) }
        fun lead(id: String, min: Int = ShowRows.MIN_ITEMS, title: String? = null) {
            home.firstOrNull { it.id == id }?.let { page.add(it, min, title ?: it.title) }
        }
        lead(ShowRows.CONTINUE, min = 1)
        lead(UP_NEXT, min = 1)
        lead("recently_added_movies:$libraryId", title = "Recently Added")
        home.filter { it.id.startsWith("seasonal:") }.forEach { page.add(it) }
        lead("recently_released")
        lead("unwatched_gems")
        for (row in home) {
            if (row.id == ShowRows.CONTINUE || row.id.startsWith("recently_added")) continue
            if (row.id.startsWith("collection:") && row.id.removePrefix("collection:").toLongOrNull() !in shelf) continue
            page.add(row)
        }
        collections.forEach { page.add(it) }
        page.addGenres(genres)
        return page.rows
    }

    /**
     * The collections worth a row: those with enough films, film series
     * (TMDb collections) before the rest, which are often large smart lists,
     * then the largest first, at most [COLLECTION_ROWS].
     */
    fun topCollections(all: List<CollectionInfo>): List<CollectionInfo> =
        all.filter { it.itemCount >= ShowRows.MIN_ITEMS }
            .sortedWith(
                compareByDescending<CollectionInfo> { it.franchise }.thenByDescending { it.itemCount }.thenBy { it.name.lowercase() },
            )
            .take(COLLECTION_ROWS)
}
