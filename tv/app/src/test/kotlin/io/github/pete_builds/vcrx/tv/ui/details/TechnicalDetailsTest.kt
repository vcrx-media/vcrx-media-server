package io.github.pete_builds.vcrx.tv.ui.details

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import io.github.pete_builds.vcrx.details.Fact
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.text
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pete, 2026-12-29: the Details section repeated the top of the page, so its facts are
 * behind the Technical details button, which is smaller than the page's other buttons.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TechnicalDetailsTest {
    @Test
    fun aSmallButtonOpensTheFactsAndClosesThemAgain() {
        PageInWindow({ null }) {
            val button = remember { FocusRequester() }
            Column {
                BrandButton("Play", onClick = {})
                TechnicalDetails(listOf(Fact("Directed by", "A Director"), Fact("File", "x.mkv")), remember { TechnicalPanel() }, button)
            }
            LaunchedEffect(Unit) { button.requestFocus() }
        }.use { page ->
            fun height(name: String) = page.nodes().single { it.text() == name }.size.height
            fun shown() = page.nodes().any { "A Director" in it.text() }
            assertEquals("Technical details", page.focused())
            assertTrue("${height(BUTTON)} px is not smaller than Play's ${height("Play")}", height(BUTTON) <= height("Play") * 0.8)
            assertEquals("the facts wait for the button", false, shown())
            page.press(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals("Directed by A Director", page.focused())
            page.press(KeyEvent.KEYCODE_DPAD_UP)
            page.press(KeyEvent.KEYCODE_DPAD_CENTER)
            assertEquals(false, shown())
        }
    }

    private companion object {
        const val BUTTON = "Technical details"
    }
}
