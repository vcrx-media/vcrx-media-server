package io.github.pete_builds.vcrx.tv.live

import android.view.KeyEvent
import androidx.media3.common.PlaybackException
import io.github.pete_builds.vcrx.tv.net.ApiException
import io.github.pete_builds.vcrx.tv.net.ApiJson
import io.github.pete_builds.vcrx.tv.net.LiveChannel
import io.github.pete_builds.vcrx.tv.net.LiveChannelsResponse
import io.github.pete_builds.vcrx.tv.net.LiveProgram
import io.github.pete_builds.vcrx.tv.net.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvTest {
    private val a = LiveChannel(id = 1, number = "2", name = "News")
    private val b = LiveChannel(id = 2, number = "4.1", name = "Weather")
    private val c = LiveChannel(id = 3, name = "Cooking")

    @Test
    fun upAndDownChangeChannelAndWrapRound() {
        val list = listOf(a, b, c)
        assertEquals(b, LiveTv.step(list, 1, 1))
        assertEquals(a, LiveTv.step(list, 3, 1)) // past the last: the first
        assertEquals(c, LiveTv.step(list, 1, -1)) // before the first: the last
        assertEquals(b, LiveTv.step(list, 99, 1)) // gone from the list: from the top
        assertNull(LiveTv.step(emptyList(), 1, 1))
    }

    @Test
    fun theRemoteKeys() {
        assertEquals(LiveTv.Key.ChannelUp, LiveTv.key(KeyEvent.KEYCODE_DPAD_UP))
        assertEquals(LiveTv.Key.ChannelUp, LiveTv.key(KeyEvent.KEYCODE_CHANNEL_UP))
        assertEquals(LiveTv.Key.ChannelDown, LiveTv.key(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(LiveTv.Key.ChannelDown, LiveTv.key(KeyEvent.KEYCODE_CHANNEL_DOWN))
        assertEquals(LiveTv.Key.Ok, LiveTv.key(KeyEvent.KEYCODE_DPAD_CENTER))
        assertEquals(LiveTv.Key.Ok, LiveTv.key(KeyEvent.KEYCODE_ENTER))
        assertEquals(LiveTv.Key.Info, LiveTv.key(KeyEvent.KEYCODE_INFO))
        assertEquals(LiveTv.Key.Left, LiveTv.key(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(LiveTv.Key.Right, LiveTv.key(KeyEvent.KEYCODE_DPAD_RIGHT))
        assertEquals(LiveTv.Key.Other, LiveTv.key(KeyEvent.KEYCODE_BACK)) // Back leaves, as everywhere
    }

    @Test
    fun aStoppedPlayerSaysWhetherTheDecoderOrTheStreamFailed() {
        val decoder = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
        val decoding = PlaybackException.ERROR_CODE_DECODING_FAILED
        val network = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        // Two channels on screen: the TV's one decoder went to the other half.
        assertTrue(LiveTv.stopped(decoder, split = true).contains("decoder"))
        assertTrue(LiveTv.stopped(decoding, split = true).contains("Press Back"))
        // One channel: this channel's video is beyond the TV.
        assertTrue(LiveTv.stopped(decoder, split = false).contains("cannot decode"))
        // A format beyond the TV is this channel's fault, even with two on screen.
        val unsupported = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
        assertTrue(LiveTv.stopped(unsupported, split = true).contains("cannot decode"))
        assertTrue(LiveTv.stopped(4006, split = true).contains("other channel")) // DECODING_RESOURCES_RECLAIMED
        // Not the decoder: the stream itself, either way.
        assertEquals(LiveTv.stopped(network, split = true), LiveTv.stopped(network, split = false))
        assertFalse(LiveTv.stopped(network, split = true).contains("decod"))
    }

    @Test
    fun rightOpensSplitScreenAndLeftRightMoveFocus() {
        assertEquals(LiveTv.Split.Open, LiveTv.split(LiveTv.Key.Right, panes = 1, focus = 0))
        assertEquals(LiveTv.Split.Pass, LiveTv.split(LiveTv.Key.Left, panes = 1, focus = 0))
        assertEquals(LiveTv.Split.Focus(1), LiveTv.split(LiveTv.Key.Right, panes = 2, focus = 0))
        assertEquals(LiveTv.Split.Focus(0), LiveTv.split(LiveTv.Key.Left, panes = 2, focus = 1))
        // Already on that side: nothing, and never a third channel.
        assertEquals(LiveTv.Split.Pass, LiveTv.split(LiveTv.Key.Right, panes = 2, focus = 1))
        assertEquals(LiveTv.Split.Pass, LiveTv.split(LiveTv.Key.Left, panes = 2, focus = 0))
        // OK makes the focused half full screen; with one channel it shows what is on.
        assertEquals(LiveTv.Split.Full, LiveTv.split(LiveTv.Key.Ok, panes = 2, focus = 1))
        assertEquals(LiveTv.Split.Pass, LiveTv.split(LiveTv.Key.Ok, panes = 1, focus = 0))
        // The remote's Info button never closes split screen.
        assertEquals(LiveTv.Split.Pass, LiveTv.split(LiveTv.Key.Info, panes = 2, focus = 0))
    }

    @Test
    fun theTwoHalvesNeverLandOnOneChannel() {
        val list = listOf(a, b, c)
        // The other half is on Weather: Up from News passes over it, both ways round.
        assertEquals(c, LiveTv.step(list, 1, 1, skip = setOf(2)))
        // Down from News wraps to Cooking, which is taken, so it goes on down to Weather.
        assertEquals(b, LiveTv.step(list, 1, -1, skip = setOf(3)))
        // Up from Cooking wraps to News, which is taken, so it goes on up to Weather.
        assertEquals(b, LiveTv.step(list, 3, 1, skip = setOf(1)))
        // Weather plays; Down shows News, and Right comes before News is tuned. The
        // second half must pass over News (shown) and Weather (still held): Cooking.
        assertEquals(c, LiveTv.step(list, 1, 1, skip = setOf(1, 2)))
        // Two channels, one taken: the only way to go is back to where this half is.
        assertEquals(a, LiveTv.step(listOf(a, b), 1, 1, skip = setOf(2)))
        // Everything taken: nowhere to go.
        assertNull(LiveTv.step(list, 1, 1, skip = setOf(1, 2, 3)))
    }

    @Test
    fun linesAndProgress() {
        val p = LiveProgram(start = 1_000, stop = 3_000, title = "Evening News", episode = "S02E05")
        assertEquals(0.5f, LiveTv.progress(p, 2_000), 0.001f)
        assertEquals(0f, LiveTv.progress(p, 0), 0.001f)
        assertEquals(1f, LiveTv.progress(p, 9_000), 0.001f)
        assertEquals("4.1  Weather", LiveTv.label(b))
        assertEquals("Cooking", LiveTv.label(c))
        assertEquals("Evening News  S02E05", LiveTv.nowLine(a.copy(now = p)))
        assertEquals("No guide", LiveTv.nowLine(a))
        assertEquals("Next  8 PM  Late News", LiveTv.nextLine(a.copy(next = p.copy(title = "Late News"))) { "8 PM" })
        assertEquals("", LiveTv.nextLine(a) { "never" })
    }

    @Test
    fun failuresSayWhatHappened() {
        assertTrue(LiveTv.failure(ApiException.Http(409, "streams_busy", "x")).startsWith("Every live stream is in use"))
        assertEquals("This channel is no longer available.", LiveTv.failure(ApiException.Http(404, "not_found", "x")))
        assertEquals("The server said no.", LiveTv.failure(ApiException.Http(502, "stream_refused", "The server said no.")))
    }

    @Test
    fun theServersLiveAnswersDecode() {
        val body = """{"channels": [
            {"id": 7, "number": "3", "name": "Walk News", "group": null, "has_logo": true,
             "now": {"start": 1, "stop": 2, "title": "Bulletin", "sub_title": null, "description": null, "categories": [], "episode": null, "has_art": true},
             "next": {"start": 2, "stop": 3, "title": "Later", "categories": ["News"]}},
            {"id": 8, "name": "Walk Weather", "has_logo": false, "a_field_from_the_future": 1}]}"""
        val list = ApiJson.decodeFromString(LiveChannelsResponse.serializer(), body).channels
        assertEquals(2, list.size)
        assertEquals("Bulletin", list[0].now?.title)
        assertEquals(listOf("News"), list[0].next?.categories)
        // Programme art is said by has_art; a server from before it leaves it out.
        assertTrue(list[0].now!!.hasArt)
        assertFalse(list[0].next!!.hasArt)
        assertTrue(list[0].hasLogo)
        assertNull(list[1].number)
        assertTrue(ApiJson.decodeFromString(User.serializer(), """{"id": 1, "username": "pete", "live_tv": true}""").liveTv)
        assertFalse(ApiJson.decodeFromString(User.serializer(), """{"id": 1, "username": "pete"}""").liveTv)
    }
}
