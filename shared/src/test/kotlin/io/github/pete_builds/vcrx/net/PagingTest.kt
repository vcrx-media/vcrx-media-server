package io.github.pete_builds.vcrx.net

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
}
