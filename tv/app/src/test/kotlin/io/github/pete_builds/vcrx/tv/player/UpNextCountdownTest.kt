package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class UpNextCountdownTest {
    private val next = ApiJson.decodeFromString(Item.serializer(), """{"id":8,"kind":"episode","title":"The Bridge"}""")
    private val shown = mutableListOf<Int?>()
    private var plays = 0
    private var onScreen = true

    @Test
    fun countsDownThenPlays() = runTest {
        UpNextCountdown(this, 3, { shown += it.secondsLeft }, { onScreen }, { plays++ }).start(next)
        advanceTimeBy(2_999)
        runCurrent()
        assertEquals(listOf<Int?>(3, 2, 1) to 0, shown to plays)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, plays)
    }

    @Test
    fun waitsForPlayWithAutoPlayOff() = runTest {
        UpNextCountdown(this, null, { shown += it.secondsLeft }, { onScreen }, { plays++ }).start(next)
        advanceTimeBy(60_000)
        assertEquals(listOf<Int?>(null) to 0, shown to plays)
    }

    @Test
    fun aCancelledCountdownPlaysNothing() = runTest {
        val countdown = UpNextCountdown(this, 3, { shown += it.secondsLeft }, { onScreen }, { plays++ })
        countdown.start(next)
        runCurrent()
        countdown.cancel()
        advanceTimeBy(60_000)
        assertEquals(0, plays)
    }

    /** A seek still on its way can fail behind Up next; the failure stays, and Retry is not cut short. */
    @Test
    fun endsWhenAFailureTakesTheScreen() = runTest {
        UpNextCountdown(this, 3, { shown += it.secondsLeft }, { onScreen }, { plays++ }).start(next)
        advanceTimeBy(500)
        onScreen = false
        advanceTimeBy(60_000)
        assertEquals(listOf<Int?>(3) to 0, shown to plays)
    }

    @Test
    fun aFailureInTheLastSecondStillStopsTheNextEpisode() = runTest {
        UpNextCountdown(this, 3, { shown += it.secondsLeft }, { onScreen }, { plays++ }).start(next)
        advanceTimeBy(2_500)
        onScreen = false
        advanceTimeBy(60_000)
        assertEquals(listOf<Int?>(3, 2, 1) to 0, shown to plays)
    }
}
