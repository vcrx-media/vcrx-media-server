package io.github.pete_builds.vcrx.mobile.ui

import androidx.navigation.NavController
import androidx.navigation.navOptions

/** What a press on a tab, or on an entry under More, does. */
object TabPress {
    /**
     * Opens the first page of [tab]. The pages opened from a tab are closed before it is left:
     * saved along with it, they would come back in place of its first page, and at once when the
     * tab pressed is the one they were opened from. The first page itself is saved, so typed text
     * and scroll position are still there on return. Back from any tab goes to [home].
     */
    fun open(nav: NavController, tab: Int, home: Int, tabs: Set<Int>) {
        while (nav.currentDestination?.id !in tabs && nav.previousBackStackEntry != null) nav.popBackStack()
        if (nav.currentDestination?.id == tab) return
        nav.navigate(tab, null, navOptions {
            popUpTo(home) { saveState = true }
            launchSingleTop = true
            restoreState = true
        })
    }
}
