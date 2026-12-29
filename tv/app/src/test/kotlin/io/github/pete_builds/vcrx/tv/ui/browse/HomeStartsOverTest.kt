package io.github.pete_builds.vcrx.tv.ui.browse

import android.app.Application
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.github.pete_builds.vcrx.net.HomeRow
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PeerTitle
import io.github.pete_builds.vcrx.net.PeersHome
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.theme.BrandTheme
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Home pressed on a phone, or in the rail, while Home is already open: the first card
 * takes focus, also when it was scrolled away and its row or its place in the row is gone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class HomeStartsOverTest {
    private val focus = BrowseFocus()
    private var details by mutableStateOf(false)
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).also { it.get().setTheme(android.R.style.Theme_Black_NoTitleBar_Fullscreen) }.setup().get()
    private val rows = List(8) { r -> HomeRow("row$r", "Row $r", items = List(14) { Item(id = r * 100L + it, kind = "movie", title = "Row $r tape $it") }) }

    private fun show(rows: List<HomeRow> = this.rows, friends: PeersHome? = null, picks: Boolean = false) {
        activity.setContent {
            BrandTheme {
                CompositionLocalProvider(LocalAppActions provides testActions) {
                    // As the app's navigation keeps a page that is behind another.
                    val pages = rememberSaveableStateHolder()
                    if (!details) pages.SaveableStateProvider("home") { HomeRowList(rows, friends, focus, picks, underHero = false, {}, {}) }
                }
            }
        }
        settle()
    }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun press(key: Int, times: Int) = repeat(times) {
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) activity.dispatchKeyEvent(KeyEvent(action, key))
        settle()
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun focused(): String? = views(activity.window.decorView).filterIsInstance<RootForTest>().single()
        .semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).firstOrNull { it.config.getOrNull(SemanticsProperties.Focused) == true }
        ?.config?.run { getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull() ?: getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }

    /** As BrowseViewModel does for a phone's Home button. */
    private fun home() {
        focus.toContent = true
        settle()
    }

    @Test
    fun fromSeveralRowsDown() {
        show()
        assertEquals("Row 0 tape 0", focused())
        press(KeyEvent.KEYCODE_DPAD_DOWN, 5)
        assertEquals("Row 5 tape 0", focused())
        home()
        assertEquals("Row 0 tape 0", focused())
        assertFalse("nothing may pull the focus later", focus.toContent)
    }

    @Test
    fun fromTheEndOfTheFirstRowAndFromARowBelowIt() {
        show()
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
        assertEquals("Row 0 tape 12", focused())
        home()
        assertEquals("Row 0 tape 0", focused())
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
        press(KeyEvent.KEYCODE_DPAD_DOWN, 4)
        home()
        assertEquals("Row 0 tape 0", focused())
    }

    /** Home is not on screen behind the page, and is drawn anew at the place it was left. */
    @Test
    fun fromATitlesPageOpenedOnALowerRow() {
        show()
        press(KeyEvent.KEYCODE_DPAD_DOWN, 5)
        details = true
        settle()
        details = false
        home()
        assertEquals("Row 0 tape 0", focused())
        assertFalse(focus.toContent)
    }

    private val friends = PeersHome(items = List(14) { PeerTitle(it + 1L, "movie", "Friend tape $it", peerId = 1, peerName = "Harbor") })

    /** "What should we watch?" comes after the first row, and is first only where there is none. */
    @Test
    fun withTheButtonThatPicksATitle() {
        show(picks = true)
        press(KeyEvent.KEYCODE_DPAD_DOWN, 5)
        home()
        assertEquals("Row 0 tape 0", focused())
        show(emptyList(), friends, picks = true)
        press(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        assertEquals("Friend tape 0", focused())
        home()
        assertEquals("What should we watch?", focused())
        assertFalse(focus.toContent)
    }

    @Test
    fun withOnlyTheFriendsRow() {
        show(emptyList(), friends)
        press(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
        home()
        assertEquals("Friend tape 0", focused())
    }
}
