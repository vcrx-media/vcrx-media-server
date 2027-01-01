package io.github.pete_builds.vcrx.tv.player

import android.content.Intent
import io.github.pete_builds.vcrx.tv.settings.QualityCap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What is picked on a title's page has to reach the player, which is another activity. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerChoicesTest {
    @Test
    fun theChoicesOfTheTitlesPageReachThePlayer() {
        val picked = PlayerChoices(quality = QualityCap.entries.last(), audioIndex = 0)
        assertEquals(picked, PlayerChoices.from(picked.putIn(Intent())))
        assertNull(PlayerChoices.from(PlayerChoices().putIn(Intent())).audioIndex)
    }
}
