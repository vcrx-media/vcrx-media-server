package io.github.pete_builds.vcrx.net

import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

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
            if (offset == failAt) throw ApiException.Unreachable(IOException("gone"))
            (1L..6L).toList().drop(offset).take(2) to 6
        }
    }

    @Test
    fun aFailedPageFailsTheList() {
        assertThrows(ApiException::class.java) { readFailingAt(0, keepRead = false) }
        assertThrows(ApiException::class.java) { readFailingAt(2, keepRead = false) }
    }

    @Test
    fun aCallerCanKeepWhatWasRead() {
        assertEquals(listOf(1L, 2L, 3L, 4L), readFailingAt(4, keepRead = true))
        // With nothing read there is nothing to keep.
        assertThrows(ApiException::class.java) { readFailingAt(0, keepRead = true) }
    }

    @Test
    fun aRefusedSessionIsNotAShortList() {
        assertThrows(ApiException.Unauthorized::class.java) {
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
        assertThrows(CancellationException::class.java) {
            runBlocking {
                allPages({ it }, keepRead = true) { offset ->
                    if (offset > 0) {
                        currentCoroutineContext().cancel()
                        throw ApiException.Unreachable(IOException("canceled"))
                    }
                    listOf(1L, 2L) to 6
                }
            }
        }
    }

    @Test
    fun aCancelledFirstPageThrowsAsCancelled() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                allPages<Long>({ it }) {
                    currentCoroutineContext().cancel()
                    throw ApiException.Unreachable(IOException("canceled"))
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
