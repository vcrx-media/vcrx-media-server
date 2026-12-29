package io.github.pete_builds.vcrx.mobile.ui

import android.app.Activity
import androidx.arch.core.executor.ArchTaskExecutor
import androidx.arch.core.executor.TaskExecutor
import androidx.navigation.NavGraph
import androidx.navigation.NavGraphNavigator
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** The rule on the real navigation library. Pages go by id: routes need Android's Uri. */
class TabPressTest {
    @Before
    fun noMainThread() = ArchTaskExecutor.getInstance().setDelegate(object : TaskExecutor() {
        override fun executeOnDiskIO(runnable: Runnable) = runnable.run()
        override fun postToMainThread(runnable: Runnable) = runnable.run()
        override fun isMainThread() = true
    })

    @After
    fun restoreMainThread() = ArchTaskExecutor.getInstance().setDelegate(null)

    private val tabs = setOf(HOME, SEARCH, MUSIC)

    private fun nav(start: Int = HOME) = NavHostController(Activity()).apply {
        val pages = ComposeNavigator()
        navigatorProvider.addNavigator(pages)
        graph = NavGraph(navigatorProvider.getNavigator(NavGraphNavigator::class.java)).apply {
            id = 100
            for (page in listOf(HOME, SEARCH, MUSIC, ITEM, SETTINGS, LOGIN)) {
                addDestination(ComposeNavigator.Destination(pages) {}.also { it.id = page })
            }
            setStartDestination(start)
        }
    }

    private fun NavHostController.press(tab: Int) = TabPress.open(this, tab, HOME, tabs)
    private val NavHostController.at get() = currentDestination?.id

    @Test
    fun everyTabOpensItsFirstPageFromAPageOfAnyTab() {
        for (from in tabs) for (pressed in tabs) {
            val nav = nav()
            nav.press(from)
            nav.navigate(ITEM)
            nav.navigate(ITEM)
            nav.navigate(SETTINGS)
            nav.press(pressed)
            assertEquals("tab $pressed from a page of tab $from", pressed, nav.at)
            // Back goes to Home, and from Home out of the app.
            if (pressed != HOME) {
                nav.popBackStack()
                assertEquals("Back from tab $pressed", HOME, nav.at)
            }
            assertNull(nav.previousBackStackEntry)
        }
    }

    @Test
    fun aTabLeftOnAnInnerPageOpensOnItsFirstPageLater() {
        val nav = nav()
        nav.press(SEARCH)
        nav.navigate(ITEM)
        nav.press(MUSIC)
        nav.press(SEARCH)
        assertEquals(SEARCH, nav.at)
    }

    @Test
    fun theFirstPageItselfIsKept() {
        val nav = nav()
        nav.press(SEARCH)
        val search = nav.currentBackStackEntry?.id
        nav.navigate(ITEM)
        nav.press(MUSIC)
        nav.press(SEARCH)
        assertEquals("the same page with what was typed in it", search, nav.currentBackStackEntry?.id)
        nav.press(SEARCH)
        assertEquals("a second press leaves it alone", search, nav.currentBackStackEntry?.id)
    }

    @Test
    fun withoutHomeUnderneathTheLastPageStays() {
        val nav = nav(start = LOGIN)
        nav.press(MUSIC)
        assertEquals(MUSIC, nav.at)
        nav.popBackStack()
        assertEquals(LOGIN, nav.at)
    }

    private companion object {
        const val HOME = 1
        const val SEARCH = 2
        const val MUSIC = 3
        const val ITEM = 4
        const val SETTINGS = 5
        const val LOGIN = 6
    }
}
