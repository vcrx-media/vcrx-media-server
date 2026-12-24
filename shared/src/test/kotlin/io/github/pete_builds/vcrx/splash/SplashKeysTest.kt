package io.github.pete_builds.vcrx.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplashKeysTest {
    private val ok = 23
    private val keys = SplashKeys()
    private var showing = true
    private var skips = 0

    private fun down(code: Int = ok, repeat: Int = 0) = keys.takes(code, true, repeat, showing) {
        skips++
        showing = false
    }

    private fun up(code: Int = ok) = keys.takes(code, false, 0, showing) {}

    @Test
    fun aPressEndsItAndNeverReachesTheScreenBehind() {
        assertTrue(down())
        assertEquals(1, skips)
        assertTrue("its repeat", down(repeat = 1))
        assertTrue("its release", up())
        assertFalse("the next press is the screen's", down())
        assertFalse(up())
    }

    @Test
    fun theReleaseIsTakenWhenTimeRanOutWhileTheKeyWasHeld() {
        showing = true
        keys.takes(ok, true, 0, showing) {}
        showing = false
        assertTrue(down(repeat = 3))
        assertTrue(up())
    }

    @Test
    fun theKeyThatOpenedTheAppDoesNotEndIt() {
        assertTrue("held from the launcher", down(repeat = 2))
        assertTrue(up())
        assertTrue("a release alone", up(66))
        assertEquals(0, skips)
    }

    @Test
    fun aLostReleaseDoesNotEatTheNextPress() {
        down()
        assertFalse(down())
        assertFalse(up())
    }

    @Test
    fun volumeKeysAreLeftAlone() {
        for (code in listOf(24, 25, 164)) {
            assertFalse(down(code))
            assertFalse(up(code))
        }
        assertEquals(0, skips)
    }
}
