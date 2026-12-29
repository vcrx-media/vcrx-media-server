package io.github.pete_builds.vcrx.tv.ui.picks

import android.content.Intent
import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.navigation.NavController
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.player.BeforeMovieActivity
import io.github.pete_builds.vcrx.tv.player.PlayerActivity
import io.github.pete_builds.vcrx.tv.ui.AppActions
import io.github.pete_builds.vcrx.tv.ui.LocalAppActions
import io.github.pete_builds.vcrx.tv.ui.PageInWindow
import io.github.pete_builds.vcrx.tv.ui.hasFocus
import io.github.pete_builds.vcrx.tv.ui.text
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "What should we watch?" with the remote: where the focus is after the page changed under it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PicksPageTest {
    @Volatile private var films: List<Int>? = listOf(1, 2, 3)
    @Volatile private var restricted = false
    @Volatile private var episode = "null"

    private val page = PageInWindow({ path ->
        when (path) {
            "/api/v1/picks/options" -> """{"genres":[],"decades":[],"people":[],"sharing":null}"""
            "/api/v1/picks/dismissed" -> """{"items":[{"id":9,"kind":"movie","title":"Film 9"}]}"""
            "/api/v1/picks" -> films?.joinToString(",") { """{"item":{"id":$it,"kind":"movie","title":"Film $it"},"episode":$episode,"overview":"$ABOUT","reasons":[$WHY,$WHY,$WHY]}""" }
                ?.let { """{"seed":7,"restricted":$restricted,"more":true,"picks":[$it]}""" }
            else -> null
        }
    }) {
        val activity = checkNotNull(LocalActivity.current)
        CompositionLocalProvider(LocalAppActions provides AppActions(NavController(activity), activity)) { PicksScreen() }
    }

    @After
    fun close() = page.close()

    private fun press(key: Int, times: Int = 1) {
        page.press(key, times)
        page.settle()
    }

    /** The button with the remote, and the film it belongs to. */
    private fun focused(): String {
        val nodes = page.nodes()
        val button = nodes.singleOrNull { it.hasFocus() } ?: return "nothing"
        val film = nodes.filter { Regex("Film \\d").matches(it.text()) && it.boundsInRoot.left > 600 && it.boundsInRoot.top < button.boundsInRoot.top }
            .maxByOrNull { it.boundsInRoot.top }
        return listOfNotNull(button.text(), film?.text()).joinToString(" ")
    }

    private fun find() {
        assertEquals("Find something", focused())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("Play Film 1", focused())
    }

    /** Leaves for the player and comes back. */
    private fun away() {
        page.activity.pause()
        page.activity.resume()
        page.settle()
    }

    @Test
    fun theRemoteComesBackToAPickFurtherDown() {
        find()
        press(KeyEvent.KEYCODE_DPAD_DOWN, 2)
        assertEquals("Play Film 3", focused())
        away()
        assertEquals("Play Film 3", focused())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        away()
        assertEquals("Details Film 3", focused())
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Show me others", focused().substringBefore(" Film"))
        away()
        assertEquals("Show me others", focused().substringBefore(" Film"))
    }

    @Test
    fun theRemoteStaysOnItsPickWhenTheFirstOneGoes() {
        find()
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        films = listOf(2, 3)
        away()
        assertEquals("Play Film 2", focused())
        films = listOf(3)
        away()
        assertEquals("its own pick is gone", "Play Film 3", focused())
    }

    @Test
    fun anErrorOffersTheChoicesAgain() {
        films = null
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("Retry", focused())
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("Change choices", focused())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("Find something", focused())
    }

    /** The list of dismissed titles goes on the way back, and the remote may have been in it. */
    @Test
    fun theRemoteIsNotLostWithTheDismissedList() {
        press(KeyEvent.KEYCODE_DPAD_DOWN, 5)
        assertEquals("Dismissed titles", focused())
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        press(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("Take back Film 9", focused())
        away()
        assertEquals("Dismissed titles", focused())
    }

    private fun started(): String? = shadowOf(page.activity.get()).nextStartedActivity.let { i: Intent -> i.component?.className }

    /** As Play on the film's own page does: the profile's trailers come first. */
    @Test
    fun aFilmPickedForOneselfAsksForItsTrailers() {
        find()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(BeforeMovieActivity::class.java.name, started())
    }

    @Test
    fun aFilmPickedForKidsHasNoTrailers() {
        restricted = true
        find()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(PlayerActivity::class.java.name, started())
    }

    /** Nothing comes before an episode, so the player opens without asking. */
    @Test
    fun anEpisodeGoesStraightToThePlayer() {
        episode = """{"id":50,"kind":"episode","title":"Part one"}"""
        find()
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals(PlayerActivity::class.java.name, started())
    }

    private companion object {
        const val WHY = """{"text":"You have not watched it"}"""
        const val ABOUT = "A keeper leaves the light burning for a boat that is years late, and the whole harbor waits up with her to see who is on it."
    }
}
