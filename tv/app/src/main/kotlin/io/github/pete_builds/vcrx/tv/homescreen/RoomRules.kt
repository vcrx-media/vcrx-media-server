package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import java.security.MessageDigest

/**
 * Who may have their titles shown where anybody in the room sees them without
 * opening the app. Pure, so it is unit tested.
 */
object RoomRules {
    /**
     * Whether [me]'s titles may show. [household] is "Who's watching?", or null
     * when this user is not in it. A kid's profile and a profile with a PIN
     * show nothing. An invited or paired device has no profiles and no PIN, and
     * the server already limits what it sees. A user outside the household has
     * no kid mark to read, so any content limit on them counts as one.
     */
    fun allowed(me: User, household: List<Profile>?): Boolean {
        if (me.kind == DEVICE) return true
        if (household == null) return !me.contentLimited
        val own = household.firstOrNull { it.id == me.id } ?: return false
        return !own.kid && !own.hasPin
    }

    /** The household for [allowed]: null when the server says this user is not in it. */
    suspend fun household(me: User, profiles: suspend () -> List<Profile>): List<Profile>? {
        if (me.kind == DEVICE) return null
        return try {
            profiles()
        } catch (e: ApiException.Http) {
            if (e.code == "not_household") null else throw e
        }
    }

    /** A short mark for one server or session, so neither the address nor the token is stored or published. */
    fun tag(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private const val DEVICE = "token"
}
