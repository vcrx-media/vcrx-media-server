package io.github.pete_builds.vcrx.mobile.player

import androidx.media3.common.Player
import io.github.pete_builds.vcrx.net.Marker
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.PlaybackSettings
import io.github.pete_builds.vcrx.net.StreamInfo
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.net.Version
import io.github.pete_builds.vcrx.player.SkipMarkers
import java.lang.reflect.Proxy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePlaybackPolicyTest {
    @Test
    fun aDownloadAlwaysWins() {
        assertEquals(PlaySource.Local, PhonePlaybackPolicy.source(downloaded = true, online = true))
        assertEquals(PlaySource.Local, PhonePlaybackPolicy.source(downloaded = true, online = false))
        assertEquals(PlaySource.Stream, PhonePlaybackPolicy.source(downloaded = false, online = true))
        assertEquals(PlaySource.Unavailable, PhonePlaybackPolicy.source(downloaded = false, online = false))
    }

    @Test
    fun startPosition() {
        assertEquals(0L, PhonePlaybackPolicy.startMs(fromStart = true, savedMs = 60_000, durationMs = 600_000))
        assertEquals(60_000L, PhonePlaybackPolicy.startMs(fromStart = false, savedMs = 60_000, durationMs = 600_000))
        assertEquals(60_000L, PhonePlaybackPolicy.startMs(fromStart = false, savedMs = 60_000, durationMs = null))
        // Saved in the last half minute: start over rather than land on the credits' last frame.
        assertEquals(0L, PhonePlaybackPolicy.startMs(fromStart = false, savedMs = 590_000, durationMs = 600_000))
        assertEquals(0L, PhonePlaybackPolicy.startMs(fromStart = false, savedMs = null, durationMs = 600_000))
    }

    private fun player(setToPlay: Boolean, state: Int) = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        when (method.name) {
            "getPlayWhenReady" -> setToPlay
            "getPlaybackState" -> state
            "isPlaying" -> setToPlay && state == Player.STATE_READY
            else -> error("not asked for: ${method.name}")
        }
    } as Player

    @Test
    fun aSubtitlePickedWhileTheTitleOpensStays() = runTest {
        val spanish = SubtitleSource(trackId = 1, url = "/1.vtt", mimeType = "text/vtt")
        val forced = SubtitleSource(trackId = 2, url = "/2.vtt", mimeType = "text/vtt", isForced = true)
        val tracks = listOf(spanish, forced)
        var shown: SubtitleSource? = null
        val choose = { track: SubtitleSource -> shown = track }

        PhonePlaybackPolicy.openWithSubtitle(tracks, choose) {}
        assertEquals("nothing picked", forced, shown)
        PhonePlaybackPolicy.openWithSubtitle(tracks, choose) { shown = spanish }
        assertEquals("another track picked", spanish, shown)
        PhonePlaybackPolicy.openWithSubtitle(tracks, choose) { shown = null }
        assertNull("Off picked", shown)
    }

    @Test
    fun nothingIsSkippedBehindAnError() {
        val session = PlaybackSession(
            sessionId = "s", itemId = 1, version = Version(id = 1), stream = StreamInfo(url = "/stream"),
            markers = listOf(Marker(SkipMarkers.INTRO, startMs = 0, endMs = 60_000, autoSkip = true)), skipMarkers = PlaybackSettings.AUTO,
        )
        assertEquals(60_000L, PhonePlaybackPolicy.skipAt(session, 5_000, 600_000, failed = false)?.targetMs)
        assertNull(PhonePlaybackPolicy.skipAt(session, 5_000, 600_000, failed = true))
        assertNull(PhonePlaybackPolicy.skipAt(null, 5_000, 600_000, failed = false))
    }

    /** Leaving while a converted stream loads must not close the film: it is set to play, and not playing yet. */
    @Test
    fun pipForAFilmSetToPlayOnly() {
        for (state in listOf(Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_READY)) {
            assertTrue("state $state", PhonePlaybackPolicy.enterPip(player(setToPlay = true, state), failed = false))
            assertFalse("paused in $state", PhonePlaybackPolicy.enterPip(player(setToPlay = false, state), failed = false))
            assertFalse("failed in $state", PhonePlaybackPolicy.enterPip(player(setToPlay = true, state), failed = true))
        }
        assertFalse(PhonePlaybackPolicy.enterPip(player(setToPlay = true, Player.STATE_ENDED), failed = false))
    }

    @Test
    fun webVttCuesAndTags() {
        val vtt = """
            WEBVTT

            1
            00:00:01.000 --> 00:00:03.500
            <i>Hello</i> &amp; welcome

            00:01:02.250 --> 00:01:04.000 align:start
            Second
            line

            bad --> line
        """.trimIndent()
        val cues = WebVtt.parse(vtt)
        assertEquals(2, cues.size)
        assertEquals(Cue(1_000, 3_500, "Hello & welcome"), cues[0])
        assertEquals(62_250L, cues[1].startMs)
        assertEquals("Hello & welcome", WebVtt.at(cues, 2_000))
        assertEquals("Second\nline", WebVtt.at(cues, 63_000))
        assertNull(WebVtt.at(cues, 10_000))
    }
}
