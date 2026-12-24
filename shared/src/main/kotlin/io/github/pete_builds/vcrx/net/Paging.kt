package io.github.pete_builds.vcrx.net

/**
 * Every item of a list the server pages by offset: asks again from where the
 * last page ended until the total is reached or a page comes back empty. A list
 * that grew between two pages can repeat an item, which is kept once, as a
 * screen keys its rows by id.
 */
suspend fun <T> allPages(id: (T) -> Long, page: suspend (offset: Int) -> Pair<List<T>, Int>): List<T> {
    val all = mutableListOf<T>()
    do {
        val (items, total) = page(all.size)
        all += items
    } while (items.isNotEmpty() && all.size < total)
    return all.distinctBy(id)
}
