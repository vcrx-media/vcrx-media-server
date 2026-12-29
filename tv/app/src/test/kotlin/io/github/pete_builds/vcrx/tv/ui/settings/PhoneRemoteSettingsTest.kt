package io.github.pete_builds.vcrx.tv.ui.settings

import io.github.pete_builds.vcrx.remote.RemotePhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneRemoteSettingsTest {
    private val sam = RemotePhone(3, "Phone", "sam", pairedAt = 100)
    private val alex = RemotePhone(4, "Tablet", "alex", pairedAt = 200)

    @Test
    fun aNewPhoneHasPaired() = assertEquals(alex, newlyPaired(listOf(sam), listOf(sam, alex)))

    /** The server keeps its pairing and its id, and the code is spent all the same. */
    @Test
    fun aPhoneThatPairsAgainHasPaired() {
        val again = sam.copy(pairedAt = 300)
        assertEquals(again, newlyPaired(listOf(sam, alex), listOf(again, alex)))
    }

    /** Then the code on screen still works, so it stays. */
    @Test
    fun aPhoneRemovedOrRenamedHasNot() {
        assertNull(newlyPaired(listOf(sam, alex), listOf(sam)))
        assertNull(newlyPaired(listOf(sam), listOf(sam.copy(name = "Old phone"))))
    }
}
