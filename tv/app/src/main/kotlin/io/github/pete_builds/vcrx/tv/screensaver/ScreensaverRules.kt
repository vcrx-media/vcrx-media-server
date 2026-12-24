package io.github.pete_builds.vcrx.tv.screensaver

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User

/** One picture of the screensaver. */
data class Slide(val itemId: Long, val title: String)

/** Whose library may be on the screensaver, and what from it. Pure, so it is unit tested. */
object ScreensaverRules {
    /**
     * Whether artwork may show for [me]. Not for a profile with a PIN. A kid's
     * profile and any other limit need no rule here: the server only answers
     * with what that session may see. [household] is null when [me] is not in it
     * or is an invited device.
     */
    fun allowed(me: User, household: List<Profile>?): Boolean {
        if (household == null) return true
        val own = household.firstOrNull { it.id == me.id } ?: return false
        return !own.hasPin
    }

    /** Films and shows that have a wide picture. */
    fun slides(items: List<Item>): List<Slide> =
        items.filter { (it.kind == "movie" || it.kind == "show") && it.hasBackdrop }
            .distinctBy { it.id }
            .map { Slide(it.id, it.title) }

    /** The width to ask the server for: the screen's, within what the server renders. */
    fun pictureWidth(screenWidth: Int): Int = screenWidth.coerceIn(32, 3840)
}
