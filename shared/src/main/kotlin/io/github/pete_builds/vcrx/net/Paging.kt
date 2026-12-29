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

/**
 * A long list a screen fills as it scrolls. The server pages by offset, so a title that
 * a scan adds or removes above the end moves every later one. Each page therefore starts
 * at the last item held: when something else stands there, the list has moved, and all
 * that is held is read again, with the page that follows. A read that the list moves
 * under starts over too, [PASSES] times at most, and then fails rather than hide a title.
 * What a failed call leaves is the list as it was. One call at a time.
 */
class PagedList<T>(
    private val id: (T) -> Long,
    private val page: suspend (offset: Int) -> Pair<List<T>, Int>,
) {
    var items: List<T> = emptyList()
        private set

    /** Whether the last page has been read. */
    var complete = false
        private set

    suspend fun loadMore() {
        if (complete) return
        val (more, end) = after(items) ?: return read(items.size + 1)
        items = more
        complete = end
    }

    /** Reads from the start until [count] items are held, or all there are. */
    suspend fun read(count: Int) {
        repeat(PASSES) {
            var read = emptyList<T>()
            do {
                val (more, end) = after(read) ?: return@repeat
                read = more
                if (end || read.size >= count) {
                    items = read
                    complete = end
                    return
                }
            } while (true)
        }
        throw ApiException.BadResponse("The list kept changing while it was read.")
    }

    /** [held] and the page that follows it, and whether that is the end; null when the list has moved. */
    private suspend fun after(held: List<T>): Pair<List<T>, Boolean>? {
        val last = held.lastOrNull()
        val offset = if (last == null) 0 else held.size - 1
        val (answer, total) = page(offset)
        if (last != null && answer.firstOrNull()?.let(id) != id(last)) return null
        val end = answer.size <= (if (last == null) 0 else 1) || offset + answer.size >= total
        return (held + answer).distinctBy(id) to end
    }

    private companion object {
        const val PASSES = 5
    }
}
