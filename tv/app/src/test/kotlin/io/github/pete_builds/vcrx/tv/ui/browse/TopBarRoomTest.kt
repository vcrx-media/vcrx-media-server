package io.github.pete_builds.vcrx.tv.ui.browse

import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The top bar measured with real letters. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TopBarRoomTest {
    @Test
    fun theLongestPillStaysClearOfTheMarkAndTheTime() {
        val libraries = List(4) { Library(it + 1L, "Grandmother's home recordings $it", if (it == 3) "music" else "movie") }
        val menu = TopBarPlaces.menu(libraries, TopBarPlaces.Access(liveTv = true))
        val tabs = menu.bar.associate { it.key to FocusRequester() }
        val under = FocusRequester()
        PageInWindow({ null }) { TopBar(menu.bar, HOME, { tabs.getValue(it) }, under, {}, {}) }.use { page ->
            fun box(what: (String) -> Boolean) = page.nodes().first { what(it.text()) }.boundsInRoot
            val pill = box { it == "Home" }.left to box { it == "Search" }.right
            val time = box { it.matches(Regex("""\d+:\d\d.*""")) }
            // The widest time there is, whatever the hour the test runs at.
            val widest = time.right - 2 * 92
            assertTrue("pill $pill, time from $widest", pill.second < widest && pill.second < time.left)
            assertTrue("pill $pill", pill.first > box { it == "VCRX" }.right)
        }
    }

    /** The libraries come in while the remote is on a tab: it stays on that tab, or on the open page's if the tab went under More. */
    @Test
    fun theRemoteKeepsItsTabAsTheMenuFills() {
        for ((on, after) in listOf(SEARCH to "Search", SETTINGS to "Home")) {
            var menu by mutableStateOf(TopBarPlaces.menu(emptyList(), TopBarPlaces.Access()))
            val tabs = HashMap<String, FocusRequester>()
            val under = FocusRequester()
            val chosen = mutableListOf<String>()
            PageInWindow({ null }) { TopBar(menu.bar, HOME, { tabs.getOrPut(it) { FocusRequester() } }, under, {}, { chosen += it }) }.use { page ->
                tabs.getValue(HOME).requestFocus()
                page.settle()
                page.press(KeyEvent.KEYCODE_DPAD_RIGHT, menu.bar.indexOfFirst { it.key == on })
                menu = TopBarPlaces.menu(List(3) { Library(it + 1L, "Films $it", "movie") }, TopBarPlaces.Access(podcasts = true))
                page.settle()
                assertEquals(after, page.focused())
                page.press(KeyEvent.KEYCODE_DPAD_CENTER)
                assertEquals(listOf(if (on == SEARCH) SEARCH else HOME), chosen)
            }
        }
    }
}
