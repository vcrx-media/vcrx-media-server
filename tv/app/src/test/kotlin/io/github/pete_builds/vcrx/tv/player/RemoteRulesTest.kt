package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Marker
import io.github.pete_builds.vcrx.net.PlaybackSettings
import io.github.pete_builds.vcrx.player.SkipMarkers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a command to the player counts: a phone can send one at any moment, whatever the TV shows. */
class RemoteRulesTest {
    private fun episode(id: Int) = ApiJson.decodeFromString(Item.serializer(), """{"id":$id,"kind":"episode","title":"Part $id"}""")

    private val next = episode(8)
    private val upNext = Phase.UpNext(next, 5, 10)
    private val otherScreens = listOf(upNext, Phase.AskResume(60_000), Phase.Refused("no"), Phase.Failed("gone", unreachable = false))

    /** After Skip Credits the film is paused inside the credits behind Up next; the button is not there to press again. */
    @Test
    fun theSkipButtonShowsOnlyOverTheFilmWithNoMenuOpen() {
        assertTrue(RemoteRules.skipButton(Phase.Playing, closed = false, listOpen = false))
        assertFalse(RemoteRules.skipButton(Phase.Playing, closed = false, listOpen = true))
        for (phase in otherScreens + Phase.Starting) assertFalse("$phase", RemoteRules.skipButton(phase, closed = false, listOpen = false))
    }

    /** Resumed inside the credits: until the film's length is known they are only skipped, then they lead to the next episode. */
    @Test
    fun aPressOnWhatTheButtonNoLongerDoesIsDropped() {
        val credits = listOf(Marker(kind = SkipMarkers.CREDITS, startMs = 1_000_000, endMs = 1_200_000))
        fun shown(durationMs: Long) = SkipMarkers.actionAt(credits, 1_050_000, durationMs, hasNext = true, PlaybackSettings.BUTTON)
        val skipCredits = shown(durationMs = 0)!!
        assertTrue(RemoteRules.stillOffered(skipCredits, shown(durationMs = 0)))
        assertFalse(RemoteRules.stillOffered(skipCredits, shown(durationMs = 1_200_000)))
        assertFalse(RemoteRules.stillOffered(skipCredits, null))
    }

    @Test
    fun aFilmBehindAnotherScreenIsNotPlayedPausedOrMoved() {
        for (phase in otherScreens) {
            assertFalse("$phase", RemoteRules.runs(phase, closed = false))
            assertFalse("$phase", RemoteRules.onScreen(phase, closed = false))
        }
        assertTrue(RemoteRules.runs(Phase.Playing, closed = false))
        assertTrue(RemoteRules.onScreen(Phase.Playing, closed = false))
        // A pause while a converted film opens is kept, but there is nothing to move yet.
        assertTrue(RemoteRules.runs(Phase.Starting, closed = false))
        assertFalse(RemoteRules.onScreen(Phase.Starting, closed = false))
    }

    @Test
    fun aClosedPlayerDoesNothingWhateverItLastShowed() {
        for (phase in otherScreens + Phase.Playing + Phase.Starting) {
            assertFalse(RemoteRules.runs(phase, closed = true))
            assertFalse(RemoteRules.onScreen(phase, closed = true))
            assertFalse(RemoteRules.skipButton(phase, closed = true, listOpen = false))
            assertNull("$phase", RemoteRules.nextToPlay(phase, closed = true, next))
        }
    }

    @Test
    fun theNextEpisodeIsTheOneUpNextShowsElseTheOneAfterThis() {
        assertEquals(8L, RemoteRules.nextToPlay(upNext, closed = false, null)?.id)
        assertEquals(9L, RemoteRules.nextToPlay(Phase.Playing, closed = false, episode(9))?.id)
        assertNull(RemoteRules.nextToPlay(Phase.Playing, closed = false, null))
    }
}
