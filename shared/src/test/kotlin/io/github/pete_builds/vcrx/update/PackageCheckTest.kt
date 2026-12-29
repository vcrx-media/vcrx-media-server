package io.github.pete_builds.vcrx.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PackageCheckTest {
    private val running = PackageFacts("org.example.app", versionCode = 40, signers = setOf("aa"))
    private val update = running.copy(versionCode = 41)

    @Test
    fun theNextVersionOfThisAppIsAllowed() {
        assertNull(refusal(running, update, serverApi = 1))
        assertNull(refusal(running, update.copy(needsServerApi = 1), serverApi = 1))
    }

    @Test
    fun anythingElseIsRefused() {
        val cases = mapOf(
            null to Refusal.UNREADABLE,
            update.copy(packageName = "org.example.app.debug") to Refusal.WRONG_PACKAGE,
            update.copy(signers = setOf("bb")) to Refusal.WRONG_SIGNER,
            // One certificate more or none at all is not the same signer.
            update.copy(signers = setOf("aa", "bb")) to Refusal.WRONG_SIGNER,
            update.copy(signers = emptySet()) to Refusal.WRONG_SIGNER,
            update.copy(versionCode = 39) to Refusal.NOT_NEWER,
            update.copy(versionCode = 40) to Refusal.NOT_NEWER,
            update.copy(needsServerApi = 2) to Refusal.SERVER_TOO_OLD,
        )
        for ((file, why) in cases) assertEquals("$file", why, refusal(running, file, serverApi = 1))
    }

    @Test
    fun noCertificateOnEitherSideIsNotAMatch() {
        assertEquals(Refusal.WRONG_SIGNER, refusal(running.copy(signers = emptySet()), update.copy(signers = emptySet()), serverApi = 1))
    }
}
