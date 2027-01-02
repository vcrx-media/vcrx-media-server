package io.github.pete_builds.vcrx.tv.ui.browse

import android.view.KeyEvent
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.HomeResponse
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ItemPage
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A library chosen in the bar while it is already open: its first card takes focus, from anywhere in it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class LibraryStartsOverTest {
    private val focus = BrowseFocus()
    private val rows = List(8) { r ->
        HomeRow("seasonal:$r", "Row $r", items = List(14) { Item(id = r * 100L + it + 1, libraryId = 7, kind = "movie", title = "Row $r tape $it") })
    }
    private val page = PageInWindow({ path ->
        when (path) {
            "/api/v1/home" -> ApiJson.encodeToString(HomeResponse(rows))
            "/api/v1/libraries/7/items" -> ApiJson.encodeToString(rows.flatMap { it.items }.let { ItemPage(it, it.size) })
            else -> null
        }
    }) { LibraryRowsSection(Library(7, "Movies", "movie"), "Movies", focus) }

    @After
    fun close() = page.close()

    /** As the bar does. */
    private fun chooseAgain() {
        focus.toContent = true
        page.settle()
        assertEquals("Row 0 tape 0", page.focused())
        assertFalse("nothing may pull the focus later", focus.toContent)
    }

    @Test
    fun fromALowerRow() {
        page.press(KeyEvent.KEYCODE_DPAD_DOWN, 5)
        assertEquals("Row 5 tape 0", page.focused())
        chooseAgain()
    }

    @Test
    fun fromTheEndOfTheFirstRow() {
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
        assertEquals("Row 0 tape 12", page.focused())
        chooseAgain()
    }

    @Test
    fun fromTheGridOfAllMovies() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("All movies", page.focused())
        page.press(KeyEvent.KEYCODE_DPAD_CENTER)
        page.settle()
        page.press(KeyEvent.KEYCODE_DPAD_DOWN, 9)
        assertEquals("Row 3 tape 6", page.focused())
        chooseAgain()
    }

    /** From the first line of the grid, whose own first card is there to take the focus. */
    @Test
    fun backFromTheGrid() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        page.press(KeyEvent.KEYCODE_DPAD_CENTER)
        page.settle()
        page.press(KeyEvent.KEYCODE_DPAD_DOWN, 2)
        page.press(KeyEvent.KEYCODE_BACK)
        page.settle()
        assertEquals("Row 0 tape 0", page.focused())
        // The card of the rows, not the grid's of the same name.
        page.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Row 1 tape 0", page.focused())
    }
}
