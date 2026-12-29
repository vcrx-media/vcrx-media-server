package io.github.pete_builds.vcrx.update

import io.github.pete_builds.vcrx.net.AppFile
import io.github.pete_builds.vcrx.net.AppUpdate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateOfferTest {
    private val now = 1_800_000_000_000
    private val file = AppFile("0.6.0", 10, "00", url = "/api/v1/app-update/file")
    private val answer = AppUpdate("0.6.0", 1, checksOn = true, lastChecked = 5, app = file)

    private fun notifies(choices: UpdateChoices, at: Long = now) =
        (updateState(answer, "0.5.1", choices, at) as UpdateState.Available).notify

    @Test
    fun onlyANewerVersionIsOffered() {
        assertEquals(UpdateState.Available(file, notify = true), updateState(answer, "0.5.1", UpdateChoices(), now))
        for (running in listOf("0.6.0", "0.7.0", "not a version")) {
            assertEquals(running, UpdateState.Current(true, 5), updateState(answer, running, UpdateChoices(), now))
        }
        assertEquals(UpdateState.Current(true, 5), updateState(answer.copy(app = null), "0.5.1", UpdateChoices(), now))
        assertEquals(UpdateState.ServerCannot, updateState(null, "0.5.1", UpdateChoices(), now))
    }

    @Test
    fun skipIsForOneVersion() {
        assertFalse(notifies(UpdateChoices(skipped = "0.6.0")))
        assertTrue(notifies(UpdateChoices(skipped = "0.5.9")))
    }

    @Test
    fun laterIsQuietForAWeekAndNoLonger() {
        val choices = UpdateChoices(remindAt = now + REMIND_AFTER_MS)
        assertFalse(notifies(choices))
        assertFalse(notifies(choices, now + REMIND_AFTER_MS - 1))
        assertTrue(notifies(choices, now + REMIND_AFTER_MS))
        // The clock was a year ahead when it was asked for.
        assertTrue(notifies(choices, now - 365L * 24 * 60 * 60 * 1000))
    }

    @Test
    fun anInstallThatDidNotHappenIsNoticed() {
        assertTrue(updateFailed(UpdateChoices(tried = "0.6.0"), "0.5.1"))
        assertFalse(updateFailed(UpdateChoices(tried = "0.6.0"), "0.6.0"))
        assertFalse(updateFailed(UpdateChoices(), "0.5.1"))
    }

    @Test
    fun aServerWithALaterApiIsNoticed() {
        assertFalse(serverTooNew(API_VERSION))
        assertTrue(serverTooNew(API_VERSION + 1))
    }

    @Test
    fun versionsAreOrderedAsOnSemverOrg() {
        val order = listOf("1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta", "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0", "1.2.0", "1.10.0", "v2.0.0")
        for (i in order.indices) for (j in order.indices) assertEquals("${order[i]} ${order[j]}", i > j, newer(order[i], order[j]))
        assertFalse(newer("1.0", "0.1.0"))
        assertFalse(newer("99999999999.0.0", "0.1.0"))
    }
}
