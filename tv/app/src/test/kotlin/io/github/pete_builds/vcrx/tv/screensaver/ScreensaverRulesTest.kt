package io.github.pete_builds.vcrx.tv.screensaver

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreensaverRulesTest {
    private val me = User(id = 2, username = "sam", kind = "profile")

    @Test
    fun `a PIN profile shows no library art, a kid's shows what it may see`() {
        assertFalse(ScreensaverRules.allowed(me, listOf(Profile(2, "Sam", hasPin = true))))
        assertFalse(ScreensaverRules.allowed(me, listOf(Profile(2, "Sam", kid = true, hasPin = true))))
        assertTrue(ScreensaverRules.allowed(me, listOf(Profile(2, "Sam", kid = true))))
        assertTrue(ScreensaverRules.allowed(me, listOf(Profile(1, "Ada", hasPin = true), Profile(2, "Sam"))))
    }

    @Test
    fun `a household that does not list this user shows nothing`() {
        assertFalse(ScreensaverRules.allowed(me, listOf(Profile(1, "Ada"))))
        assertTrue(ScreensaverRules.allowed(me, null))
    }

    @Test
    fun `only films and shows with a wide picture, each once`() {
        val film = Item(id = 1, kind = "movie", title = "Invented Film", hasBackdrop = true)
        val items = listOf(film, film, film.copy(id = 2, hasBackdrop = false), film.copy(id = 3, kind = "episode"),
            film.copy(id = 4, kind = "show", title = "Invented Show"))
        assertEquals(listOf(Slide(1, "Invented Film"), Slide(4, "Invented Show")), ScreensaverRules.slides(items))
    }

    @Test
    fun `pictures are asked for at the screen's width`() {
        assertEquals(1920, ScreensaverRules.pictureWidth(1920))
        assertEquals(3840, ScreensaverRules.pictureWidth(7680))
    }
}
