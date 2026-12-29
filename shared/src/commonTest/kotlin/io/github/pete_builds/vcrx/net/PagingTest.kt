package io.github.pete_builds.vcrx.net

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking

class PagingTest {
    private val asked = mutableListOf<Int>()

    private fun read(list: List<Long>, size: Int, total: Int = list.size): List<Long> = runBlocking {
        allPages({ it }) { offset ->
            asked += offset
            list.drop(offset).take(size) to total
        }
    }

    @Test
    fun readsPageAfterPageToTheTotal() {
        val list = (1L..1201L).toList()
        assertEquals(list, read(list, 500))
        assertEquals(listOf(0, 500, 1000), asked)
    }

    @Test
    fun anEmptyListIsOneRequest() {
        assertEquals(emptyList<Long>(), read(emptyList(), 500))
        assertEquals(listOf(0), asked)
    }

    // A total the pages never reach (items removed meanwhile) must not loop for ever.
    @Test
    fun anEmptyPageEndsTheList() {
        assertEquals(listOf(1L, 2L), read(listOf(1L, 2L), 2, total = 9))
        assertEquals(listOf(0, 2), asked)
    }

    // A new episode pushes the last one of a page onto the next.
    @Test
    fun anItemSeenTwiceIsKeptOnce() {
        assertEquals(listOf(3L, 2L, 1L), read(listOf(3L, 2L, 2L, 1L), 2))
    }

    /** Reads 1 to 6, two a page, with the request at [failAt] failing. */
    private fun readFailingAt(failAt: Int, keepRead: Boolean): List<Long> = runBlocking {
        allPages({ it }, keepRead) { offset ->
            if (offset == failAt) throw ApiException.Unreachable(Exception("gone"))
            (1L..6L).toList().drop(offset).take(2) to 6
        }
    }

    @Test
    fun aFailedPageFailsTheList() {
        assertFailsWith<ApiException> { readFailingAt(0, keepRead = false) }
        assertFailsWith<ApiException> { readFailingAt(2, keepRead = false) }
    }

    @Test
    fun aCallerCanKeepWhatWasRead() {
        assertEquals(listOf(1L, 2L, 3L, 4L), readFailingAt(4, keepRead = true))
        // With nothing read there is nothing to keep.
        assertFailsWith<ApiException> { readFailingAt(0, keepRead = true) }
    }

    @Test
    fun aRefusedSessionIsNotAShortList() {
        assertFailsWith<ApiException.Unauthorized> {
            runBlocking {
                allPages({ it }, keepRead = true) { offset ->
                    if (offset > 0) throw ApiException.Unauthorized("signed out")
                    listOf(1L, 2L) to 6
                }
            }
        }
    }

    @Test
    fun aCancelledReadIsNotAShortList() {
        assertFailsWith<CancellationException> {
            runBlocking {
                allPages({ it }, keepRead = true) { offset ->
                    if (offset > 0) {
                        currentCoroutineContext().cancel()
                        throw ApiException.Unreachable(Exception("canceled"))
                    }
                    listOf(1L, 2L) to 6
                }
            }
        }
    }

    @Test
    fun aCancelledFirstPageThrowsAsCancelled() {
        assertFailsWith<CancellationException> {
            runBlocking {
                allPages<Long>({ it }) {
                    currentCoroutineContext().cancel()
                    throw ApiException.Unreachable(Exception("canceled"))
                }
            }
        }
    }

    @Test
    fun readingStopsWhenThereIsEnough() {
        val got = runBlocking {
            allPages({ it }, enough = { read: List<Long> -> 3L in read }) { offset ->
                asked += offset
                (1L..6L).toList().drop(offset).take(2) to 6
            }
        }
        assertEquals(listOf(1L, 2L, 3L, 4L), got)
        assertEquals(listOf(0, 2), asked)
    }
}
