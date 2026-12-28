package io.github.pete_builds.vcrx.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SplashPlanTest {
    private val main = "android.intent.action.MAIN"
    private val launcher = setOf("android.intent.category.LAUNCHER")

    private fun shows(
        first: Boolean = true,
        restored: Boolean = false,
        action: String? = main,
        categories: Set<String> = launcher,
        request: Boolean = false,
    ) = SplashPlan.shows(first, restored, action, categories, request)

    @Test
    fun showsOnAColdStartFromThePhoneOrTvLauncher() {
        assertTrue(shows())
        assertTrue(shows(categories = setOf("android.intent.category.LEANBACK_LAUNCHER")))
    }

    @Test
    fun staysAwayOtherwise() {
        assertFalse("the process already had a screen", shows(first = false))
        assertFalse("rotation or a restored screen", shows(restored = true))
        assertFalse("something to open", shows(request = true))
        assertFalse("a notification's bare intent", shows(action = null, categories = emptySet()))
        assertFalse("voice search", shows(action = "android.media.action.MEDIA_PLAY_FROM_SEARCH"))
        assertFalse("a link", shows(action = "android.intent.action.VIEW"))
        assertFalse("MAIN from another app", shows(categories = emptySet()))
    }

    @Test
    fun lastsAsLongAsPlexsAndLessWhenStill() {
        assertEquals(1370L, SplashPlan.durationMs(still = false))
        assertTrue(SplashPlan.durationMs(still = true) in 300L..700L)
    }

    @Test
    fun theNameSettlesBeforeTheCoverFades() {
        assertTrue((0 until SplashPlan.BANDS).any { SplashPlan.shift(it, 0) != 0f })
        for (band in 0 until SplashPlan.BANDS) assertEquals(0f, SplashPlan.shift(band, 1100), 0f)
        assertEquals(1f, SplashPlan.nameAlpha(1100), 0f)
        assertNull(SplashPlan.line(1100))
        assertEquals(1f, SplashPlan.coverAlpha(1100), 0f)
        assertEquals(0f, SplashPlan.coverAlpha(SplashPlan.MOVING_MS), 0f)
    }

    /** No flashing: every value moves one way only, so nothing can blink or shake. */
    @Test
    fun nothingGoesBackAndForth() {
        for (ms in 16L..SplashPlan.MOVING_MS step 16) {
            val was = ms - 16
            for (band in 0 until SplashPlan.BANDS) {
                val now = SplashPlan.shift(band, ms)
                val before = SplashPlan.shift(band, was)
                assertTrue("band $band at $ms", abs(now) <= abs(before) && now * before >= 0f)
            }
            assertTrue(SplashPlan.nameAlpha(ms) >= SplashPlan.nameAlpha(was))
            assertTrue(SplashPlan.coverAlpha(ms) <= SplashPlan.coverAlpha(was))
            val line = SplashPlan.line(ms)
            if (line != null) assertTrue(line >= SplashPlan.line(was)!!)
        }
    }
}
