package io.github.pete_builds.vcrx.net

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Every item of a list the server pages by offset: asks again from where the
 * last page ended until the total is reached, a page comes back empty, or
 * [enough] is true of what has been read. A list that grew between two pages can
 * repeat an item, which is kept once, as a screen keys its rows by id.
 *
 * A page that fails fails the whole read. With [keepRead], a failure after the
 * first page ends the list there instead, for a caller that has no way to offer
 * another try. A refused session and a cancelled read still throw.
 */
suspend fun <T> allPages(
    id: (T) -> Long,
    keepRead: Boolean = false,
    enough: (List<T>) -> Boolean = { false },
    page: suspend (offset: Int) -> Pair<List<T>, Int>,
): List<T> {
    val all = mutableListOf<T>()
    do {
        val (items, total) = try {
            page(all.size)
        } catch (e: ApiException) {
            // A cancelled request can surface as a failed one.
            currentCoroutineContext().ensureActive()
            if (!keepRead || all.isEmpty() || e is ApiException.Unauthorized) throw e
            break
        }
        all += items
    } while (items.isNotEmpty() && all.size < total && !enough(all))
    return all.distinctBy(id)
}
