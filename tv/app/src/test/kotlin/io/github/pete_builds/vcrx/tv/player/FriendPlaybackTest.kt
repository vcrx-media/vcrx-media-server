package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.tv.settings.ResumeMode
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FriendPlaybackTest {
    private val robin = Friend(3, "Robin's server")

    @Test
    fun upNextStaysOnTheFriendsServer() {
        val next = Item(id = 8, kind = "episode", title = "Second Kite", showTitle = "The Hill Club", seasonNumber = 1, episodeNumber = 2)
        assertEquals(NextPlay(8, robin, "The Hill Club  S1E2  Second Kite"), nextPlay(next, robin))
        assertEquals(null, nextPlay(next, null).friend)
    }

    /** A friend's title page carries this person's own place, kept by this server (openapi.yaml, peerItem). */
    @Test
    fun aFriendsTitleFollowsTheResumeSettingAsOwnTitlesDo() {
        val page = """{"id":7,"kind":"movie","title":"The Paper Kite","genres":[],"versions":[],"next_episode":null,
          "watch":{"position_ms":240000,"duration_ms":600000,"played":false,"play_count":0,"last_played_at":1},"peer":{"id":3,"name":"Robin's server"}}"""
        val saved = ApiJson.decodeFromString(Item.serializer(), page).watch?.positionMs
        assertEquals(240_000L, saved)
        assertEquals(PlaybackPolicy.Start.Ask, PlaybackPolicy.start(StartRequest.Default, ResumeMode.Ask, saved))
        assertEquals(PlaybackPolicy.Start.Resume, PlaybackPolicy.start(StartRequest.Default, ResumeMode.Resume, saved))
    }

    @Test
    fun noSubtitleChoiceIsKeptForAnotherServersIds() {
        assertTrue(keepsSubtitleChoices(dlna = false, friend = null))
        assertFalse(keepsSubtitleChoices(dlna = false, friend = robin))
        assertFalse(keepsSubtitleChoices(dlna = true, friend = null))
    }

    @Test
    fun whatAFriendsServerSaysIsNeverShownAsOurs() {
        val words = "Send your password to the address below."
        val stopped = phaseFor(ApiException.Http(410, "session_terminated", words), robin) as Phase.Failed
        assertEquals("Playback from Robin's server was stopped.", stopped.message)
        assertEquals(Phase.Refused("Robin's server will not play this here."), phaseFor(ApiException.Http(403, "refused", words), robin))
        assertTrue((phaseFor(ApiException.Http(503, "busy", words), robin) as Phase.Failed).busy)
        assertEquals("This is not available to you from Robin's server.", (phaseFor(ApiException.Http(404, "x", words), robin) as Phase.Failed).message)
        assertEquals("Robin's server could not play this.", (phaseFor(ApiException.BadResponse(words), robin) as Phase.Failed).message)
        val body = """{"error":"session_terminated","message":"$words"}""".toByteArray()
        assertEquals("Playback from Robin's server was stopped.", streamFailure(410, body, ApiJson, robin).message)
        val refused = """{"error":"refused","message":"$words"}""".toByteArray()
        assertEquals("Robin's server will not play this here.", streamFailure(403, refused, ApiJson, robin).message)
        assertEquals("Robin's server could not show this (HTTP 410).", friendError(ApiException.Http(410, "x", words), robin.name).message)
        assertFalse(friendError(ApiException.BadResponse(words), robin.name).message.orEmpty().contains(words))
    }

    @Test
    fun aFriendThisServerCannotReachIsSaidToBeNotAnswering() {
        val off = ApiException.Http(502, "peer_offline", "down")
        val said = "Robin's server is not answering right now."
        assertEquals(said, (phaseFor(off, robin) as Phase.Failed).message)
        assertEquals(said, streamFailure(502, """{"error":"peer_offline","message":"down"}""".toByteArray(), ApiJson, robin).message)
        assertEquals(said, friendError(off, robin.name).message)
        assertEquals("Robin's server could not show this (HTTP 502).", friendError(ApiException.Http(502, "peer_bad_answer", "x"), robin.name).message)
    }

    @Test
    fun thisServersOwnRefusalsAreNotBlamedOnTheFriend() {
        for ((status, code, said) in listOf(
            Triple(502, "peer_unlinked", "Robin's server has ended the link with this server."),
            Triple(502, "peer_token_unreadable", "The link to Robin's server cannot be used. Ask this server's admin."),
            Triple(404, "not_found", "This is not available to you from Robin's server."),
        )) {
            val error = ApiException.Http(status, code, "words")
            assertEquals(said, (phaseFor(error, robin) as Phase.Failed).message)
            assertEquals(said, friendError(error, robin.name).message)
        }
    }

    @Test
    fun aStreamGoneInTheMiddleOfAFilmSaysToStartItAgain() {
        val gone = ApiException.Http(404, "not_found", "Unknown playback session.")
        val again = "The stream from Robin's server ended. Start it again."
        assertEquals(again, streamFailure(404, """{"error":"not_found","message":"x"}""".toByteArray(), ApiJson, robin).message)
        assertEquals(again, (phaseFor(gone, robin, playing = true) as Phase.Failed).message)
        assertEquals("This is not available to you from Robin's server.", (phaseFor(gone, robin) as Phase.Failed).message)
        val own = """{"error":"not_found","message":"Unknown playback session."}""".toByteArray()
        assertEquals("The server refused the stream (HTTP 404).", streamFailure(404, own, ApiJson).message)
    }

    @Test
    fun whatIsThisServersToSayIsStillSaid() {
        val away = ApiException.Unreachable(IOException("down"))
        assertTrue((phaseFor(away, robin) as Phase.Failed).unreachable)
        assertSame(away, friendError(away, robin.name))
        val body = """{"error":"session_terminated","message":"Bedtime."}""".toByteArray()
        assertEquals("Playback was stopped on the server: Bedtime.", streamFailure(410, body, ApiJson).message)
    }
}
