package io.github.pete_builds.vcrx.dlna

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNetworkAccessTest {
    @Test
    fun meSaysWhenContentIsLimited() {
        val capped = ApiJson.decodeFromString(User.serializer(), """{"id":1,"username":"a","content_limited":true}""")
        assertTrue(capped.contentLimited)
        // An older server says nothing: not limited, as before #187.
        assertFalse(ApiJson.decodeFromString(User.serializer(), """{"id":1,"username":"a"}""").contentLimited)
    }

    @Test
    fun adultsOnlyOnceKnown() {
        assertTrue(HomeNetworkAccess.allowed(known = true, invited = false, kid = false, limited = false))
        // A kid profile, an invited device, or anything still unknown: no Home network.
        assertFalse(HomeNetworkAccess.allowed(known = true, invited = false, kid = true, limited = false))
        assertFalse(HomeNetworkAccess.allowed(known = true, invited = true, kid = false, limited = false))
        assertFalse(HomeNetworkAccess.allowed(known = true, invited = false, kid = null, limited = false))
        assertFalse(HomeNetworkAccess.allowed(known = false, invited = false, kid = false, limited = false))
        // An adult whose content is capped by rating or an allow list (#187): no Home network.
        assertFalse(HomeNetworkAccess.allowed(known = true, invited = false, kid = false, limited = true))
    }

    @Test
    fun onlyAYesOnThisVisitOpensTheScreen() {
        assertEquals(HomeNetworkAccess.Visit.Allowed, HomeNetworkAccess.visit(true))
        assertEquals(HomeNetworkAccess.Visit.Refused, HomeNetworkAccess.visit(false))
        assertEquals(HomeNetworkAccess.Visit.Unconfirmed, HomeNetworkAccess.visit(null))
    }

    @Test
    fun kidComesFromTheProfileList() {
        val kids = mapOf(1L to false, 2L to true)
        assertEquals(true, HomeNetworkAccess.kidOf(kids, currentId = 2, userId = 1))
        assertEquals(false, HomeNetworkAccess.kidOf(kids, currentId = 1, userId = 2))
        // No current_id: the account from /me.
        assertEquals(true, HomeNetworkAccess.kidOf(kids, currentId = null, userId = 2))
        // An account outside the household is no kid.
        assertEquals(false, HomeNetworkAccess.kidOf(kids, currentId = null, userId = 9))
        // The list could not be read, or nobody is known: unknown.
        assertNull(HomeNetworkAccess.kidOf(null, currentId = 1, userId = 1))
        assertNull(HomeNetworkAccess.kidOf(kids, currentId = null, userId = null))
    }

    @Test
    fun onlyTheAppItselfMayPlayHomeNetworkIds() {
        val own = "com.example.vcrx"
        assertTrue(HomeNetworkAccess.mayPlay(own, own, allowed = true))
        // Android Auto or another app on the phone.
        assertFalse(HomeNetworkAccess.mayPlay("com.google.android.projection.gearhead", own, allowed = true))
        assertFalse(HomeNetworkAccess.mayPlay("com.example.other", own, allowed = true))
        // The app itself, but the session may not have Home network (kid, invited, offline).
        assertFalse(HomeNetworkAccess.mayPlay(own, own, allowed = false))
    }

    @Test
    fun aQueueWithAHomeNetworkFileIsStoppedOnASwitch() {
        assertTrue(HomeNetworkAccess.holdsHomeNetwork(listOf("album:1/track:2", "dlna:http://192.168.1.20:8200/MediaItems/1.mp3")))
        assertTrue(HomeNetworkAccess.holdsHomeNetwork(listOf("dlna+http://192.168.1.20:8200/MediaItems/1.mp3")))
        assertFalse(HomeNetworkAccess.holdsHomeNetwork(listOf("album:1/track:2", "book:3", "lma:gd1977/track:1")))
        assertFalse(HomeNetworkAccess.holdsHomeNetwork(emptyList()))
    }
}
