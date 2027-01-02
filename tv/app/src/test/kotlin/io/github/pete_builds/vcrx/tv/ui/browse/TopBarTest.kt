package io.github.pete_builds.vcrx.tv.ui.browse

import android.view.KeyEvent
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.HomeResponse
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.remote.RemoteWant
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.text
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The remote's way between the top bar and the pages under it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TopBarTest {
    private val rows = List(3) { r ->
        HomeRow("seasonal:$r", "Row $r", items = List(9) { Item(id = r * 100L + it + 1, libraryId = 7, kind = "movie", title = "Row $r tape $it") })
    }
    private val page = PageInWindow({ path ->
        when (path) {
            "/api/v1/home" -> ApiJson.encodeToString(HomeResponse(rows))
            "/api/v1/libraries" -> """{"libraries":[{"id":9,"name":"TV Shows","kind":"show"},{"id":7,"name":"Movies","kind":"movie"}]}"""
            "/api/v1/me" -> """{"id":1,"username":"sam","is_admin":true}"""
            else -> null
        }
    }) { BrowseScreen() }

    @After
    fun close() = page.close()

    @Test
    fun upFromTheFirstRowIsTheOpenTabAndDownGoesBackToTheCard() {
        assertEquals("Row 0 tape 0", page.focused())
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT, 6)
        assertEquals("Row 0 tape 6", page.focused())
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Home", page.focused())
        page.press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Row 0 tape 6", page.focused())
    }

    @Test
    fun theTabsAreInOrderAndTheEndsHold() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        val seen = mutableListOf(page.focused())
        repeat(4) {
            page.press(KeyEvent.KEYCODE_DPAD_RIGHT)
            seen += page.focused()
        }
        assertEquals(listOf("Home", "Movies", "Shows", "More", "Search"), seen)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Search", page.focused())
    }

    /** A tab only passed over is not where the remote comes back in. */
    @Test
    fun comingBackInStartsOnTheOpenPage() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT, 2)
        page.press(KeyEvent.KEYCODE_DPAD_DOWN)
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("Home", page.focused())
    }

    @Test
    fun backWalksOutward() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        page.press(KeyEvent.KEYCODE_DPAD_CENTER)
        page.settle()
        assertEquals("Row 0 tape 0", page.focused())
        page.press(KeyEvent.KEYCODE_BACK)
        assertEquals("Movies", page.focused())
        page.press(KeyEvent.KEYCODE_BACK)
        page.settle()
        assertEquals("Home", page.focused())
    }

    /** More draws no cards of its own, so a page being left that took the focus showed here too. */
    @Test
    fun moreTakesTheFocus() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT, 3)
        page.press(KeyEvent.KEYCODE_DPAD_CENTER)
        page.settle()
        assertEquals("Activity", page.focused())
        // Nothing stands to its right: the menu above is not it.
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Activity", page.focused())
        page.press(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals("Activity", page.focused())
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("More", page.focused())
    }

    /** The shows' page is called what its tab is, not the library's own "TV Shows". */
    @Test
    fun aLibraryPageHasItsTabsName() {
        page.press(KeyEvent.KEYCODE_DPAD_UP)
        page.press(KeyEvent.KEYCODE_DPAD_RIGHT, 2)
        page.press(KeyEvent.KEYCODE_DPAD_CENTER)
        page.settle()
        val words = page.nodes().map { it.text() }
        assertEquals(words.toString(), 2, words.count { it == "Shows" })
        assertFalse(words.toString(), "TV Shows" in words)
    }

    /** From a lower row, Back is the short way up, and the bar is on screen. */
    @Test
    fun backFromALowerRow() {
        page.press(KeyEvent.KEYCODE_DPAD_DOWN, 2)
        assertEquals("Row 2 tape 0", page.focused())
        page.press(KeyEvent.KEYCODE_BACK)
        assertEquals("Home", page.focused())
    }

    /** Home asked for from a phone, over a title opened in a library: the library starts afresh next time. */
    @Test
    fun aPhonesHomeForgetsTheCardThatWasOpen() {
        val graph = page.activity.get().graph
        val vm = BrowseViewModel(graph)
        vm.section = librarySection(7)
        vm.focus.restoreItemId = 5
        vm.focus.restoreRowId = "row"
        graph.phoneRemote.want.value = RemoteWant.Home
        page.settle()
        assertEquals(HOME, vm.section)
        vm.section = librarySection(7)
        assertNull(vm.focus.restoreItemId)
        assertNull(vm.focus.restoreRowId)
        graph.phoneRemote.want.value = null
    }
}
