package io.github.pete_builds.vcrx.splash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun lastsThreeSecondsAndLessWhenStill() {
        assertEquals(3000L, SplashPlan.durationMs(still = false))
        assertTrue(SplashPlan.durationMs(still = true) in 300L..700L)
    }

    /** Each letter is spelled out in code before it turns solid. */
    @Test
    fun theCodeFillsTheNameBeforeItTurnsSolid() {
        eachCell { col, row ->
            assertEquals(0f, SplashPlan.codeAlpha(col, row, 0), 0f)
            assertTrue("$col,$row", SplashPlan.codeAlpha(col, row, 1950) > 0.3f)
        }
        val written = cells.count { (col, row) -> SplashPlan.codeAlpha(col, row, SplashPlan.CODE_MS) > 0.3f }
        assertTrue("$written of ${cells.size}", written > cells.size * 0.9)
        assertEquals(0f, SplashPlan.solid(SplashPlan.CODE_MS), 0f)
        assertEquals(1f, SplashPlan.solid(SplashPlan.NAME_OUT_MS), 0f)
        assertEquals(0f, SplashPlan.coverAlpha(SplashPlan.MOVING_MS), 0f)
    }

    @Test
    fun theCodeIsAlwaysDrawable() {
        for (ms in 0L..SplashPlan.MOVING_MS step 50) {
            eachCell { col, row ->
                assertTrue(SplashPlan.codeAlpha(col, row, ms) in 0f..1f)
                assertTrue(SplashPlan.headAlpha(col, row, ms) in 0f..1f)
                assertTrue(SplashPlan.character(col, row, ms) >= 0)
            }
        }
    }

    private val cells = (0 until SplashPlan.COLS).flatMap { col -> (0 until SplashPlan.ROWS).map { col to it } }

    private fun eachCell(check: (Int, Int) -> Unit) = cells.forEach { (col, row) -> check(col, row) }

    /** The end is black, not the name over Home: the name is gone before the cover starts to go. */
    @Test
    fun theNameFadesToBlackBeforeHomeShows() {
        assertEquals(1f, SplashPlan.nameAlpha(SplashPlan.NAME_OUT_MS), 0f)
        assertEquals(0f, SplashPlan.nameAlpha(2800), 0f)
        assertEquals(1f, SplashPlan.coverAlpha(2800), 0f)
        for (ms in 0L..SplashPlan.MOVING_MS) {
            assertTrue("at $ms", SplashPlan.coverAlpha(ms) == 1f || SplashPlan.nameAlpha(ms) == 0f)
        }
    }

    /** No flashing: the name and the cover move one way only (the name once up, once away), so nothing can blink or shake. */
    @Test
    fun nothingGoesBackAndForth() {
        for (ms in 16L..SplashPlan.MOVING_MS step 16) {
            val was = ms - 16
            assertTrue(SplashPlan.solid(ms) >= SplashPlan.solid(was))
            val up = SplashPlan.nameAlpha(ms) - SplashPlan.nameAlpha(was)
            assertTrue("name at $ms", if (ms <= SplashPlan.NAME_OUT_MS) up >= 0f else up <= 0f)
            assertTrue(SplashPlan.coverAlpha(ms) <= SplashPlan.coverAlpha(was))
        }
    }
}
