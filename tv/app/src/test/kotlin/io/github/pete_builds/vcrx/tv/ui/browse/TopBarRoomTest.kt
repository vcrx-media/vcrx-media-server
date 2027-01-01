package io.github.pete_builds.vcrx.tv.ui.browse

import androidx.compose.ui.focus.FocusRequester
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.text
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
            val widest = time.right - 2 * 72
            assertTrue("pill $pill, time from $widest", pill.second < widest && pill.second < time.left)
            assertTrue("pill $pill", pill.first > box { it == "VCRX" }.right)
        }
    }
}
