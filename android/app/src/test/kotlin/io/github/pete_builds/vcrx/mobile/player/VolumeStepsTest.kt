package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteType
import io.github.pete_builds.vcrx.remote.RemoteVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VolumeStepsTest {
    private val steps = VolumeSteps()

    private fun press(up: Boolean, level: Int, now: Long, muted: Boolean = false) = steps.press(up, RemoteVolume(level, muted), now)

    @Test
    fun pressesInARowCountFromTheLastOne() {
        // The TV still reports 40: it has not answered yet.
        assertEquals(45, press(true, 40, 0)?.level)
        assertEquals(50, press(true, 40, 200)?.level)
        assertEquals(45, press(false, 45, 400)?.level)
    }

    @Test
    fun aPressAfterAWhileCountsFromTheTv() {
        press(true, 40, 0)
        assertEquals(15, press(true, 10, 5_000)?.level)
    }

    @Test
    fun itStaysInRange() {
        assertEquals(100, press(true, 98, 0)?.level)
        assertEquals(0, press(false, 2, 5_000)?.level)
    }

    @Test
    fun louderOnAMutedTvOnlyBringsTheSoundBack() {
        press(true, 40, 0)
        assertEquals(RemoteCommand(RemoteType.VOLUME, muted = false), press(true, 0, 200, muted = true))
        assertNull(press(false, 0, 400, muted = true))
        // The level it had, not the one asked for before it was muted.
        assertEquals(65, press(true, 60, 600)?.level)
    }
}
