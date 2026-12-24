package io.github.pete_builds.vcrx.tv.screensaver

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import kotlin.random.Random
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    @Test
    fun `rights are asked again every five minutes, and a change is a different answer`() {
        assertFalse(ScreensaverRules.due(299_999, 0))
        assertTrue(ScreensaverRules.due(300_000, 0))
        val before = ScreensaverRules.rights(me, listOf(Profile(2, "Sam")))
        assertEquals(before, ScreensaverRules.rights(me, listOf(Profile(1, "Ada"), Profile(2, "Sam"))))
        assertNotEquals(before, ScreensaverRules.rights(me, listOf(Profile(2, "Sam", hasPin = true))))
        assertNotEquals(before, ScreensaverRules.rights(me, listOf(Profile(2, "Sam", kid = true))))
        assertNotEquals(before, ScreensaverRules.rights(me.copy(contentLimited = true), listOf(Profile(2, "Sam"))))
    }

    private fun libraries(n: Int) = (1L..n).map { Library(it, "Invented $it", if (it % 2 == 0L) "show" else "movie") }

    private fun picture(id: Long) = listOf(Item(id = id, kind = "movie", title = "Invented Film $id", hasBackdrop = true))

    @Test
    fun `every library gets its turn`() = runTest {
        val seen = mutableSetOf<Long>()
        repeat(40) { seed ->
            val got = ScreensaverRules.gather(libraries(9), Random(seed), ::picture)
            assertEquals(ScreensaverRules.ENOUGH, got.size)
            seen += got.map { it.itemId }
        }
        assertEquals((1L..9L).toSet(), seen)
    }

    @Test
    fun `libraries without pictures are passed over, up to a limit`() = runTest {
        val asked = mutableListOf<Long>()
        val got = ScreensaverRules.gather(libraries(9), Random(3)) { id ->
            asked += id
            if (id == 7L) picture(id) else emptyList()
        }
        assertEquals(listOf(7L), got.map { it.itemId })
        assertEquals(9, asked.size)
        asked.clear()
        ScreensaverRules.gather(libraries(40), Random(3)) { asked += it; emptyList() }
        assertEquals(ScreensaverRules.MOST_ASKED, asked.size)
        val music = ScreensaverRules.gather(listOf(Library(1, "Invented Tunes", "music")), Random(1), ::picture)
        assertEquals(emptyList<Slide>(), music)
    }

    @Test
    fun `a title fades in within two seconds and is gone when the next comes`() {
        assertEquals(
            listOf(Key(0f, 0f), Key(0.1f, 0.7f), Key(0.9f, 0.7f), Key(1f, 0f)),
            ScreensaverRules.titleFade(20_000, 2_000, 0.7f),
        )
    }
}
