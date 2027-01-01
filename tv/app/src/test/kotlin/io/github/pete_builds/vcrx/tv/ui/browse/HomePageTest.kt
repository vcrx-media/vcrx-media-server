package io.github.pete_builds.vcrx.tv.ui.browse

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.github.pete_builds.vcrx.net.CastMember
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.WatchState
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.hasFocus
import io.github.pete_builds.vcrx.tv.ui.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Home as it is laid out on a TV: 960 by 540dp, two pixels to each. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class HomePageTest {
    private val long = "A harbor town waits for a light that has not been lit in forty years. ".repeat(6)
    private val film = Item(
        id = 900, kind = "episode", title = "The Long Way Back to the Harbor at the End of the Winter Season", showTitle = "Harbor Lights",
        seasonNumber = 1, episodeNumber = 2, runtimeMs = 6_000_000, overview = long,
        cast = List(3) { CastMember(name = "Player $it") }, watch = WatchState(positionMs = 2_530_000),
    )
    private val rows = List(3) { r ->
        HomeRow("row$r", "Row $r", items = List(14) { Item(id = r * 100L + it, kind = "movie", title = "Row $r tape $it") })
    }

    private fun home(rows: List<HomeRow> = this.rows, test: PageInWindow.() -> Unit) =
        PageInWindow({ null }) { HomeContent(rows, null, BrowseFocus(), { film }, { false }, { null }, {}, {}) }.use(test)

    private fun PageInWindow.counters() = nodes().map { it.text() }.filter { it.matches(Regex("""\d+ / \d+""")) }

    @Test
    fun theFirstRowFitsWholeUnderTheHeroAndNothingIsUnderTheMenu() = home {
        val card = nodes().single { it.hasFocus() }
        assertEquals("Row 0 tape 0", card.text())
        assertTrue("the card ends at ${card.boundsInRoot.bottom / 2}dp", card.positionInRoot.y / 2 + card.size.height / 2 <= 540)
        assertEquals("the page edge", 48f, card.positionInRoot.x / 2, 1f)
        val said = nodes().filter { it.text().isNotBlank() }
        assertTrue(said.any { it.text() == "Stopped at 0:42:10" })
        said.forEach { assertTrue("${it.text()} starts at ${it.positionInRoot.y / 2}dp", it.positionInRoot.y / 2 >= HERO_TEXT_TOP.value) }
        // The longest name and plot still leave the cast above the rows.
        val cast = said.single { it.text().startsWith("Player 0") }
        assertTrue(cast.size.height > 0 && cast.positionInRoot.y / 2 + cast.size.height / 2 <= HERO_HEIGHT.value)
    }

    @Test
    fun onlyTheRowWithFocusSaysWhichCardTheRemoteIsOn() = home {
        assertEquals(listOf("01 / 14"), counters())
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 2)
        assertEquals(listOf("03 / 14"), counters())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(1, counters().size)
        assertEquals("Row 1", focused()?.take(5))
    }

    @Test
    fun onlyContinueWatchingSaysHowLongIsLeft() {
        val half = rows[0].items[0].copy(runtimeMs = 6_000_000, watch = WatchState(positionMs = 3_480_000))
        home(listOf(HomeRow(ShowRows.CONTINUE, "Continue Watching", items = listOf(half)), HomeRow("recent", "Recently added", items = listOf(half)))) {
            assertEquals(1, nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.count { it.text == "42 min left" })
        }
    }
}
