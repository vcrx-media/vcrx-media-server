package io.github.pete_builds.vcrx.tv.homescreen

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Profile
import io.github.pete_builds.vcrx.net.User
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RoomRulesTest {
    private val me = User(id = 2, username = "sam", kind = "profile")
    private fun profile(id: Long = 2, kid: Boolean = false, pin: Boolean = false) = Profile(id, "Sam", kid = kid, hasPin = pin)

    @Test
    fun `an open profile may show its titles, a rating limit included`() {
        assertTrue(RoomRules.allowed(me, listOf(profile())))
        assertTrue(RoomRules.allowed(me.copy(contentLimited = true), listOf(profile())))
    }

    @Test
    fun `a kid's profile and a profile with a PIN show nothing`() {
        assertFalse(RoomRules.allowed(me, listOf(profile(kid = true))))
        assertFalse(RoomRules.allowed(me, listOf(profile(pin = true))))
    }

    @Test
    fun `only this user's own profile counts, and it must be listed`() {
        assertTrue(RoomRules.allowed(me, listOf(profile(id = 1, pin = true), profile())))
        assertFalse(RoomRules.allowed(me, listOf(profile(id = 1))))
    }

    @Test
    fun `outside the household any content limit counts as a kid's`() {
        assertTrue(RoomRules.allowed(me, null))
        assertFalse(RoomRules.allowed(me.copy(contentLimited = true), null))
    }

    @Test
    fun `an invited device has no profiles to ask about`() = runTest {
        val device = me.copy(kind = "token", contentLimited = true)
        assertNull(RoomRules.household(device) { error("not asked") })
        assertTrue(RoomRules.allowed(device, null))
    }

    @Test
    fun `not in the household is an answer, any other refusal is not`() = runTest {
        assertNull(RoomRules.household(me) { throw ApiException.Http(403, "not_household", "no") })
        try {
            RoomRules.household(me) { throw ApiException.Http(500, "internal", "no") }
            fail("a failed list must not read as not in the household")
        } catch (e: ApiException.Http) {
            assertEquals(500, e.status)
        }
    }
}
