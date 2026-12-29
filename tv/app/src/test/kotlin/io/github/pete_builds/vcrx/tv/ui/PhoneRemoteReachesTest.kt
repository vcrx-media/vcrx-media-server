package io.github.pete_builds.vcrx.tv.ui

import android.view.KeyEvent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import io.github.pete_builds.vcrx.remote.FakeRemoteServer
import io.github.pete_builds.vcrx.tv.TvApplication
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.music.DarkScreen
import io.github.pete_builds.vcrx.tv.remote.TvRemote
import io.github.pete_builds.vcrx.tv.ui.components.BrandDialog
import io.github.pete_builds.vcrx.tv.ui.components.LocalDarkScreen
import io.github.pete_builds.vcrx.tv.ui.music.DarkScreenView
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowViewRootImpl

/** What a phone asks for while music plays and the screen has gone black. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TvApplication::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-xhdpi")
class PhoneRemoteReachesTest {
    private val dark = DarkScreen()
    private lateinit var nav: NavHostController
    private var remote: TvRemote? = null
    private var page: PageInWindow? = null

    @After
    fun close() {
        page?.close()
    }

    private fun goDark() {
        dark.tick(playing = true, now = 0)
        dark.tick(playing = true, now = Long.MAX_VALUE / 2)
        assertTrue(dark.dark.value)
    }

    /** The newest dialog has the keys, as the system would have it. */
    private fun focusTopWindow() {
        val top = ShadowDialog.getLatestDialog().window!!.decorView
        Shadow.extract<ShadowViewRootImpl>(top.parent).callWindowFocusChanged(true)
        page!!.settle()
        assertTrue(top.hasWindowFocus())
    }

    @Test
    fun homeAndSearchWakeTheScreen() {
        val remote = TvRemote(RuntimeEnvironment.getApplication(), FakeRemoteServer().api, { false }, MutableStateFlow(null)).apply { start() }
        page = PageInWindow({ null }) {
            nav = rememberNavController()
            CompositionLocalProvider(LocalDarkScreen provides dark) {
                PhoneRemoteReaches(nav, remote)
                NavHost(nav, BrowseRoute) {
                    composable<BrowseRoute> { Box(Modifier.size(9.dp).focusable()) }
                    composable<SettingsRoute> { Box(Modifier.size(9.dp).focusable()) }
                }
            }
        }
        for (ask in listOf({ remote.home() }, { remote.search("harbor") })) {
            nav.navigate(SettingsRoute("x"))
            page!!.settle()
            goDark()
            ask()
            page!!.settle()
            assertTrue(nav.currentDestination!!.hasRoute<BrowseRoute>())
            assertFalse("the page asked for is under the black", dark.dark.value)
        }
    }

    /** The black is a window over the page and its dialogs, so it is where a phone's keys go too. */
    @Test
    fun aPhonesFirstKeyBringsThePageBack() {
        val pressed = mutableListOf<Int>()
        page = PageInWindow({ null }) {
            CompositionLocalProvider(LocalDarkScreen provides dark) { BrandDialog("Speed", {}) { Box(Modifier.size(9.dp).focusable()) } }
            DarkScreenView(dark) { event ->
                dark.key(event.keyCode, event.action == KeyEvent.ACTION_DOWN, 0, 0).also { if (!it) pressed += event.keyCode }
            }
        }
        val phone = page!!.activity.get().graph.phoneRemote
        for (key in listOf("down", "back")) {
            goDark()
            page!!.settle()
            focusTopWindow()
            phone.key(key)
            page!!.settle()
            assertFalse("after $key", dark.dark.value)
        }
        assertEquals("the first key only wakes", emptyList<Int>(), pressed)
    }

    /** Keys pressed on a phone keep a dialog lit as the TV's own do. */
    @Test
    fun aPhonesKeyInADialogIsHeard() {
        page = PageInWindow({ null }) {
            CompositionLocalProvider(LocalDarkScreen provides dark) { BrandDialog("Speed", {}) { Box(Modifier.size(9.dp).focusable()) } }
        }
        focusTopWindow()
        goDark()
        page!!.activity.get().graph.phoneRemote.key("down")
        assertFalse(dark.dark.value)
    }
}
