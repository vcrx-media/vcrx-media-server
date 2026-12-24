package io.github.pete_builds.vcrx.tv.screensaver

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Library
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import kotlin.random.Random

/** One picture of the screensaver. */
data class Slide(val itemId: Long, val title: String)

/** The opacity [alpha] at [at], a fraction of one picture's time. */
data class Key(val at: Float, val alpha: Float)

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

    /**
     * Rights and the list are asked again this often, for every profile: the
     * app cannot see every limit a parent may tighten (a rating cap, an allow
     * list, a hidden library), only the server's new answer shows them.
     */
    fun due(now: Long, loadedAt: Long): Boolean = now - loadedAt >= RELOAD_MS

    /** Whether the picture now up may stay: only while the newest list has it. */
    fun stays(shown: Slide?, list: List<Slide>): Boolean = shown != null && shown in list

    /**
     * The pictures of up to [ENOUGH] film and show libraries that have any, taken
     * in a new order each time so that every library gets its turn. At most
     * [MOST_ASKED] libraries are asked.
     */
    suspend fun gather(libraries: List<Library>, random: Random, fetch: suspend (Long) -> List<Item>): List<Slide> {
        val found = mutableListOf<Slide>()
        var giving = 0
        for (library in libraries.filter { it.kind == "movie" || it.kind == "show" }.shuffled(random).take(MOST_ASKED)) {
            val some = slides(fetch(library.id))
            if (some.isEmpty()) continue
            found += some
            if (++giving == ENOUGH) break
        }
        return found.distinctBy { it.itemId }
    }

    /** A title fades in over [fadeMs], holds, and is gone by the time the next picture comes. */
    fun titleFade(slideMs: Long, fadeMs: Long, full: Float): List<Key> {
        val part = fadeMs.toFloat() / slideMs
        return listOf(Key(0f, 0f), Key(part, full), Key(1f - part, full), Key(1f, 0f))
    }

    /** Films and shows that have a wide picture. */
    fun slides(items: List<Item>): List<Slide> =
        items.filter { (it.kind == "movie" || it.kind == "show") && it.hasBackdrop }
            .distinctBy { it.id }
            .map { Slide(it.id, it.title) }

    /** The width to ask the server for: the screen's, within what the server renders. */
    fun pictureWidth(screenWidth: Int): Int = screenWidth.coerceIn(32, 3840)

    const val RELOAD_MS = 5 * 60_000L
    const val ENOUGH = 4
    const val MOST_ASKED = 12
}
