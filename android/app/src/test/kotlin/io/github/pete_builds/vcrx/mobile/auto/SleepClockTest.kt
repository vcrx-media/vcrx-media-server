package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.mobile.music.SleepTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepClockTest {
    private val sleep = SleepClock()

    @Test
    fun minutesRunOnTheClock() {
        sleep.set(15, nowMs = 1_000, chapterEndS = null)
        assertEquals(901_000L, sleep.at)
        assertFalse(sleep.due(900_999) { null })
        assertTrue(sleep.due(901_000) { null })
        assertTrue(sleep.clear())
        assertFalse("already off", sleep.clear())
        assertFalse(sleep.due(Long.MAX_VALUE) { null })
    }

    @Test
    fun endOfChapterFollowsTheBookNotTheClock() {
        sleep.set(SleepTimer.END_OF_CHAPTER, nowMs = 0, chapterEndS = 600.0)
        assertFalse(sleep.due(Long.MAX_VALUE) { 599.0 })
        assertTrue(sleep.due(0) { 599.8 })
        assertFalse("nothing playing", sleep.due(0) { null })
    }

    @Test
    fun endOfChapterNeedsABook() {
        sleep.set(SleepTimer.END_OF_CHAPTER, nowMs = 0, chapterEndS = null)
        assertEquals(0L, sleep.at)
        sleep.set(SleepTimer.END_OF_CHAPTER, nowMs = 0, chapterEndS = 600.0)
        sleep.noBook()
        assertEquals(0L, sleep.at)
        sleep.set(5, nowMs = 0, chapterEndS = null)
        sleep.noBook()
        assertEquals("minutes stay on with music", 300_000L, sleep.at)
    }
}
