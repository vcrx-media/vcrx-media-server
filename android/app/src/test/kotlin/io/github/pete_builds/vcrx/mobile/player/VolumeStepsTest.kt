package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteType
import io.github.pete_builds.vcrx.remote.RemoteVolume
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun aPressAfterTheSliderCountsFromTheSlider() {
        press(true, 85, 0)
        assertEquals(RemoteCommand(RemoteType.VOLUME, level = 10), steps.slide(10, RemoteVolume(90), 500))
        assertEquals("the TV has not answered yet", 5, press(false, 90, 1_000)?.level)
        steps.slide(10, RemoteVolume(90), 9_000)
        assertEquals(15, press(true, 90, 9_500)?.level)
    }

    @Test
    fun theSliderBringsTheSoundBack() =
        assertEquals(RemoteCommand(RemoteType.VOLUME, level = 30, muted = false), steps.slide(30, RemoteVolume(0, muted = true), 0))

    /** Whatever came before it, and whoever else turns the TV up or down. */
    @Test
    fun quieterIsNeverLouder() {
        val levels = listOf(0, 3, 10, 50, 90, 100)
        for (before in levels) for (slid in levels + null) for (reported in levels) for (later in listOf(100L, 1_999L, 2_000L, 9_000L)) {
            val steps = VolumeSteps()
            var asked = steps.press(true, RemoteVolume(before), 0)!!.level!!
            if (slid != null) asked = steps.slide(slid, RemoteVolume(before), 0).level!!
            val down = steps.press(false, RemoteVolume(reported), later)!!.level!!
            val case = "key from $before, slider $slid, TV at $reported, $later ms later: $down"
            assertTrue(case, down <= reported)
            if (later < 2_000) assertTrue(case, down <= asked)
        }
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
