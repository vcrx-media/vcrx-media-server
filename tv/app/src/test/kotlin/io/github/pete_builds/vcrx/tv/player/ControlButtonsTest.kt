package io.github.pete_builds.vcrx.tv.player

import android.content.pm.PackageManager
import android.view.KeyEvent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.SemanticsProperties
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.hasFocus
import io.github.pete_builds.vcrx.tv.ui.text
import io.github.pete_builds.vcrx.tv.ui.theme.Focus
import io.github.pete_builds.vcrx.tv.ui.theme.FocusStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pete, 2026-12-29: on a paused film the button the remote is on was cut off. The row
 * scrolls, so it cuts what is outside it: each focused button must fit in it with its
 * growth and its ring, there and back, also with Android's larger text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class ControlButtonsTest {
    @Test
    fun theFocusedButtonIsWhole() = walk(1f)

    @Test
    fun theFocusedButtonIsWholeWithLargerText() = walk(1.3f)

    private fun walk(text: Float) {
        RuntimeEnvironment.setFontScale(text)
        // A TV scrolls to the focused button in its own way.
        shadowOf(RuntimeEnvironment.getApplication().packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        PageInWindow({ null }) {
            val play = remember { FocusRequester() }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomStart) {
                ControlButtons(false, false, 10_000, 30_000, play, remember { FocusRequester() }, {}, {}, {}, {}, {})
            }
            LaunchedEffect(Unit) { play.requestFocus() }
        }.use { page ->
            val seen = mutableListOf(whole(page))
            for (key in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT)) repeat(6) {
                page.press(key)
                seen += whole(page)
            }
            val there = listOf("Play", "Subtitles off", "Subtitle track", "Back 10s", "Forward 30s", "Audio", "Settings")
            assertEquals(there + there.reversed().drop(1), seen)
        }
    }

    /** The focused button's name, once it is known to fit in the row that cuts it. */
    private fun whole(page: PageInWindow): String {
        val row = page.nodes().single { SemanticsProperties.HorizontalScrollAxisRange in it.config }.boundsInRoot
        val button = page.nodes().single { it.hasFocus() }
        val density = page.activity.get().resources.displayMetrics.density
        val room = button.size.width * (Focus.ButtonScale - 1) / 2 + FocusStroke.value * density
        val left = button.positionInRoot.x - room
        val right = button.positionInRoot.x + button.size.width + room
        assertTrue("${button.text()} is drawn from $left to $right, and the row cuts at ${row.left} and ${row.right}", left >= row.left && right <= row.right)
        return button.text()
    }
}
