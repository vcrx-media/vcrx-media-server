package io.github.pete_builds.vcrx.tv.ui.browse

import io.github.pete_builds.vcrx.tv.net.HomeRow
import io.github.pete_builds.vcrx.tv.net.Item

/**
 * A library page's rows as they are collected ([ShowRows], [MovieRows]): each
 * row once, its cards narrowed to this library by [cards], left out when
 * fewer than its minimum remain.
 */
internal class LibraryRows(private val libraryId: Long, private val cards: (List<Item>) -> List<Item>) {
    val rows = ArrayList<HomeRow>()

    companion object {
        /**
         * Home's rows with its personal rows swapped for this library's own
         * ([own], from the row route as "continue_watching:<library id>"),
         * which the server narrows to the library before the row's limit, so
         * a paused film is not lost behind twenty episodes. A row Home does
         * not have (hidden in Customize Home, or empty) stays out, and one
         * whose own version did not load keeps Home's.
         */
        fun withOwnRows(home: List<HomeRow>, own: List<HomeRow>): List<HomeRow> = home.map { row ->
            own.firstOrNull { it.id.substringBefore(':') == row.id }?.copy(id = row.id) ?: row
        }
    }

    fun add(row: HomeRow, min: Int = ShowRows.MIN_ITEMS, title: String = row.title) {
        val items = cards(row.items)
        if (items.size >= min && rows.none { it.id == row.id }) rows += row.copy(title = title, items = items, libraryId = libraryId)
    }

    /** A row per genre (name to its newest titles), for the genres no row added so far covers. */
    fun addGenres(genres: List<Pair<String, List<Item>>>) {
        val covered = rows.filter { it.id.startsWith("genre:") }.map { it.id.removePrefix("genre:").lowercase() }.toSet()
        for ((name, items) in genres) {
            if (name.lowercase() in covered) continue
            add(HomeRow(id = "genre:$name", title = name, kind = "genre", items = items))
        }
    }
}
