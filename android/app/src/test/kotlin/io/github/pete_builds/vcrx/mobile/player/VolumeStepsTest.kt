package io.github.pete_builds.vcrx.mobile.player

import org.junit.Assert.assertEquals
import org.junit.Test

class VolumeStepsTest {
    private val steps = VolumeSteps()

    @Test
    fun pressesInARowCountFromTheLastOne() {
        // The TV still reports 40: it has not answered yet.
        assertEquals(45, steps.press(up = true, reported = 40, now = 0))
        assertEquals(50, steps.press(up = true, reported = 40, now = 200))
        assertEquals(45, steps.press(up = false, reported = 45, now = 400))
    }

    @Test
    fun aPressAfterAWhileCountsFromTheTv() {
        steps.press(up = true, reported = 40, now = 0)
        assertEquals(15, steps.press(up = true, reported = 10, now = 5_000))
    }

    @Test
    fun itStaysInRange() {
        assertEquals(100, steps.press(up = true, reported = 98, now = 0))
        assertEquals(0, VolumeSteps().press(up = false, reported = 2, now = 0))
    }
}
