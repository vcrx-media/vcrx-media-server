package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.mobile.cast.CastState.Phase
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Capabilities
import io.github.pete_builds.vcrx.net.CastTicket
import io.github.pete_builds.vcrx.net.ConvertedStart
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.player.PlaybackReporter
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The parts with no network in them: which devices are listed, what they are asked to play, and what is reported. */
class CastRulesTest {
    private fun found(vararg txt: Pair<String, String>, hosts: List<String> = listOf("192.168.1.40"), port: Int = 8009) =
        FoundCastDevices.fromService("Chromecast-1", hosts, port, txt.toMap().mapValues { it.value.toByteArray() })

    @Test
    fun aDeviceIsListedOnlyWhenItMayBeConnectedTo() {
        val tv = found("id" to "abc", "fn" to "Living\u0007 Room", "md" to "Chromecast", hosts = listOf("fd00::4", "203.0.113.7", "192.168.1.40"))!!
        assertEquals(FoundCastDevice("abc", "Living Room", "Chromecast", "192.168.1.40", 8009, "Chromecast-1"), tv)
        assertEquals("Cast device", found("ID" to "abc")!!.name)
        assertNull("no id", found("fn" to "TV"))
        assertNull("an address outside", found("id" to "abc", hosts = listOf("203.0.113.7", "127.0.0.1", "cast.example")))
        // Without its interface such an address reaches nothing, so it is not tried.
        assertNull("an address of one link", found("id" to "abc", hosts = listOf("fe80::1%wlan0", "fe80::1", "FEBF::2")))
        assertEquals("192.168.1.40", found("id" to "abc", hosts = listOf("fe80::1%wlan0", "192.168.1.40"))!!.host)
        assertEquals("fd00::4", found("id" to "abc", hosts = listOf("fe80::1", "fd00::4"))!!.host)
        assertFalse(FoundCastDevices.mayConnect("fe80::1"))
        assertNull("no port", found("id" to "abc", port = 0))
        assertNull("a speaker", found("id" to "abc", "md" to "Google Home Mini"))
        assertEquals(64, found("id" to "abc", "fn" to "x".repeat(500))!!.name.length)
    }

    @Test
    fun aDeviceIsListedOnceAndUntilItGoes() {
        val a = FoundCastDevice("1", "Bedroom", "", "192.168.1.41", 8009, "s1")
        val b = FoundCastDevice("2", "attic", "", "192.168.1.42", 8009, "s2")
        val list = FoundCastDevices.add(FoundCastDevices.add(listOf(a), b), a.copy(host = "192.168.1.49"))
        assertEquals(listOf("attic" to "192.168.1.42", "Bedroom" to "192.168.1.49"), list.map { it.name to it.host })
        assertEquals(listOf("attic"), FoundCastDevices.lost(list, "s1").map { it.name })
    }

    @Test
    fun aCastDeviceGetsTheServersHomeAddress() = runBlocking {
        val names = mapOf("vcrx.example" to listOf("fd00::20", "192.168.1.20"), "away.example" to listOf("203.0.113.9"), "tail.example" to listOf("100.101.102.103"))
        suspend fun of(url: String?) = CastStart.serverFor(url) { names[it] ?: throw java.net.UnknownHostException(it) }.toString()
        assertEquals("http://192.168.1.20:3750/", of("http://192.168.1.20:3750"))
        assertEquals("http://192.168.1.20:3750/", of("http://vcrx.example:3750"))
        assertEquals("the certificate is for the name", "https://vcrx.example/", of("https://vcrx.example"))
        for (bad in listOf(null, "http://127.0.0.1:3750", "http://100.101.102.103:3750", "http://away.example", "http://tail.example", "http://unknown.example")) {
            try {
                fail("$bad gave ${of(bad)}")
            } catch (e: CastException) {
                assertTrue(e.message!!.contains("home address"))
            }
        }
    }

    @Test
    fun anUnknownDeviceIsAskedForWhatEveryOnePlays() {
        val safe = CastProfiles.of("Some new TV")
        assertEquals(CastProfiles.of("Chromecast"), safe)
        assertEquals(listOf("h264"), safe.videoCodecs.map { it.codec })
        assertEquals(listOf(1920, 1080, 8), safe.videoCodecs[0].run { listOf(maxWidth, maxHeight, maxBitDepth) })
        for (model in listOf("Some new TV", "Chromecast Ultra", "Google TV Streamer", "Google Nest Hub")) {
            val p = CastProfiles.of(model)
            assertEquals("stereo AAC only", listOf("aac" to 2), p.audioCodecs.map { it.codec to it.maxChannels })
            assertEquals(listOf("mp4"), p.containers)
            assertEquals(listOf(true, true, false), listOf(p.hlsStream, p.defaultAudioOnly, p.fmp4Stream))
        }
        assertTrue(CastProfiles.of("Chromecast Ultra").videoCodecs.any { it.codec == "hevc" })
    }

    /** The phone cannot see whether the TV shows HDR, so no model is asked to: the server converts it. */
    @Test
    fun noModelIsSentHdr() {
        for (model in listOf("Some new TV", "Chromecast Ultra", "Google TV Streamer", "Google Nest Hub", "Google Nest Hub Max")) {
            val p = CastProfiles.of(model)
            assertEquals(model, emptyList<String>(), p.hdrTypes)
            for (v in p.videoCodecs) assertEquals("$model ${v.codec}", 8 to false, v.maxBitDepth to v.profiles.any { "10" in it })
        }
    }

    /** The phone's and the TV's own requests must not carry the Cast fields: an older server refuses them. */
    @Test
    fun onlyACastDeviceSendsTheCastFields() {
        val own = ApiJson.encodeToString(Capabilities.serializer(), Capabilities(emptyList(), emptyList(), emptyList()))
        assertFalse(own, "hls_stream" in own || "default_audio_only" in own)
        val cast = ApiJson.encodeToString(Capabilities.serializer(), CastProfiles.safest)
        assertTrue(cast, "\"hls_stream\":true" in cast && "\"default_audio_only\":true" in cast)
    }

    private fun session(protocol: String) = ApiJson.decodeFromString(
        PlaybackSession.serializer(),
        """{"session_id":"p1","item_id":4,"version":{"id":9,"duration_ms":60000},"stream":{"url":"/x","protocol":"$protocol","mime_type":"video/mp4"}}""",
    )

    private val ticket = CastTicket("/api/v1/cast/SECRET", 1)
    private val server = "http://192.168.1.20:3750/".toHttpUrl()
    private val subs = listOf(SubtitleSource(31, "/s", mimeType = "text/vtt", language = "en", title = "English"), SubtitleSource(32, "/s", mimeType = "text/vtt"))

    @Test
    fun aFileIsPlayedAsItIs() {
        val m = CastMedia.of(session("progressive"), ticket, server, null, 20_000, "Glass Harbour", "2031", subs)
        assertEquals("http://192.168.1.20:3750/api/v1/cast/SECRET/file", m.url)
        assertEquals(listOf(0L, 20_000L, 60_000L), listOf(m.startMs, m.positionMs, m.durationMs))
        assertEquals(
            """{"contentId":"http://192.168.1.20:3750/api/v1/cast/SECRET/file","contentType":"video/mp4","streamType":"BUFFERED","duration":60.0,""" +
                """"metadata":{"metadataType":0,"title":"Glass Harbour","subtitle":"2031","images":[{"url":"http://192.168.1.20:3750/api/v1/cast/SECRET/artwork/poster?width=480"}]},""" +
                """"tracks":[{"trackId":1,"type":"TEXT","subtype":"SUBTITLES","trackContentId":"http://192.168.1.20:3750/api/v1/cast/SECRET/subtitles/31?start_ms=0","trackContentType":"text/vtt","name":"English","language":"en"},""" +
                """{"trackId":2,"type":"TEXT","subtype":"SUBTITLES","trackContentId":"http://192.168.1.20:3750/api/v1/cast/SECRET/subtitles/32?start_ms=0","trackContentType":"text/vtt","name":"Subtitles 2","language":"und"}]}""",
            m.information().toString(),
        )
    }

    @Test
    fun aConvertedFilmStartsWhereItsStreamDoes() {
        val start = ConvertedStart(18_000, "/api/v1/playback/sessions/p1/hls/r7/index.m3u8")
        val m = CastMedia.of(session("hls"), ticket, server, start, 20_000, "Glass Harbour", null, subs)
        assertEquals("http://192.168.1.20:3750/api/v1/cast/SECRET/hls/r7/index.m3u8", m.url)
        assertEquals(listOf(18_000L, 2_000L, 42_000L), listOf(m.startMs, m.positionMs, m.durationMs))
        assertTrue(m.subtitles[0].url.endsWith("/subtitles/31?start_ms=18000"))
        assertTrue(""""hlsSegmentFormat":"fmp4","hlsVideoSegmentFormat":"fmp4"""" in m.information().toString())
    }

    @Test
    fun anAddressThatIsNotTheServersIsRefused() {
        fun of(protocol: String, start: ConvertedStart?, t: CastTicket = ticket) = CastMedia.of(session(protocol), t, server, start, 0, "x", null, emptyList())
        for (bad in listOf<() -> CastMedia>(
            { of("hls", null) },
            { of("hls", ConvertedStart(0, "http://203.0.113.7/index.m3u8")) },
            { of("hls", ConvertedStart(0, "/api/v1/playback/sessions/other/hls/r/index.m3u8")) },
            { of("fmp4", null) },
            { of("progressive", null, CastTicket("http://203.0.113.7:3750/x", 1)) },
            { of("progressive", null, CastTicket("//203.0.113.7:3750/x", 1)) },
        )) assertThrows(CastException::class.java) { bad() }
    }

    private val events = mutableListOf<PlaybackEvent>()
    private val reports = CastReports(PlaybackReporter { events += it }, startMs = 100_000, fileMs = 600_000)

    private fun sent() = events.map { it.type to it.positionMs }.also { events.clear() }

    @Test
    fun aCastFilmIsReportedByItsPlaceInTheFilm() {
        reports.on(CastState(Phase.Connecting), 0)
        reports.on(CastState(Phase.Ready), 0)
        reports.on(CastState(Phase.Buffering, 5_000, 0), 0)
        assertEquals(emptyList<Any>(), sent())
        reports.on(CastState(Phase.Playing, 5_000, 1_000), 1_000)
        reports.beat(11_000)
        reports.on(CastState(Phase.Paused, 20_000, 16_000), 16_000)
        reports.beat(26_000)
        reports.onSeek(20_000, 40_000)
        reports.on(CastState(Phase.Playing, 40_000, 30_000), 30_000)
        assertEquals(listOf("start" to 105_000L, "progress" to 115_000L, "pause" to 120_000L, "seek" to 140_000L, "resume" to 140_000L), sent())
    }

    /** The server closes a session it hears nothing of for ten minutes, and its ticket with it. */
    @Test
    fun aLongPauseKeepsTheSessionOpen() {
        reports.on(CastState(Phase.Playing, 5_000, 0), 0)
        reports.on(CastState(Phase.Paused, 20_000, 15_000), 15_000)
        sent()
        for (at in 25_000L..615_000L step 10_000) {
            // The device says it is paused at every other change too, such as the volume.
            reports.on(CastState(Phase.Paused, 20_000, 15_000), at)
            reports.beat(at)
        }
        assertEquals(List(5) { "pause" to 120_000L }, sent())
        reports.on(CastState(Phase.Lost), 620_000)
        for (at in 630_000L..900_000L step 10_000) reports.beat(at)
        assertEquals("a lost device is not known to be paused", emptyList<Any>(), sent())
        reports.on(CastState(Phase.Paused, 20_000, 905_000), 905_000)
        reports.beat(910_000)
        reports.beat(920_000)
        assertEquals("still paused when it is back", listOf("pause" to 120_000L), sent())
    }

    /** Paused before the phone saw it play: the server must hear of it, and count nothing as watched. */
    @Test
    fun aFilmThatBeginsPausedKeepsTheSessionOpenToo() {
        reports.on(CastState(Phase.Buffering, 20_000, 0), 0)
        reports.on(CastState(Phase.Paused, 20_000, 0), 0)
        for (at in 10_000L..600_000L step 10_000) reports.beat(at)
        assertEquals(List(5) { "pause" to 120_000L }, sent())
        reports.on(CastState(Phase.Playing, 20_000, 610_000), 610_000)
        assertEquals(listOf("start" to 120_000L), sent())
    }

    /** The server keeps a converted stream two minutes after its last reader. */
    @Test
    fun aLongPauseMeansTheStreamMustBeAskedForAgain() {
        reports.on(CastState(Phase.Playing, 5_000, 0), 0)
        assertFalse(reports.streamMayBeGone(500_000))
        reports.on(CastState(Phase.Paused, 20_000, 1_000), 1_000)
        reports.on(CastState(Phase.Paused, 20_000, 1_000, volume = 0.3), 60_000)
        assertFalse("a short pause", reports.streamMayBeGone(90_000))
        assertTrue(reports.streamMayBeGone(92_000))
        // Out of reach it is still paused, as far as anyone knows.
        reports.on(CastState(Phase.Lost), 93_000)
        reports.on(CastState(Phase.Paused, 20_000, 94_000), 94_000)
        assertTrue(reports.streamMayBeGone(95_000))
        reports.on(CastState(Phase.Playing, 20_000, 96_000), 96_000)
        assertFalse(reports.streamMayBeGone(97_000))
    }

    /** The phone may hear of the end late: what counts is where it ended. */
    @Test
    fun theEndIsWhereItEndedNotWhereThePhoneHeardOfIt() {
        for (phase in listOf(Phase.Stopped, Phase.Ready, Phase.Finished, Phase.Failed)) {
            events.clear()
            val r = CastReports(PlaybackReporter { events += it }, 100_000, 600_000)
            r.on(CastState(Phase.Playing, 200_000, 0), 0)
            r.on(CastState(phase, 201_000, 1_000), 290_000)
            assertEquals("$phase", 301_000L, sent().last().second)
        }
    }

    /** They come from two threads. While a pause is being reported, a beat must wait: it still knows the film as playing. */
    @Test
    fun aBeatNeverComesInTheMiddleOfAChange() = runBlocking {
        val said = Collections.synchronizedList(mutableListOf<String>())
        val r = CastReports(PlaybackReporter { e ->
            said += e.type
            // Room for many beats.
            if (e.type == "pause") Thread.sleep(500)
        }, 0, 600_000)
        val state = MutableStateFlow(CastState(Phase.Playing, 5_000, 0))
        suspend fun until(type: String) = withTimeout(20_000) { while (type !in said.toList()) delay(5) }
        val following = launch(Dispatchers.Default) { r.follow(state, 20) { 6_000 } }
        until("progress")
        state.value = CastState(Phase.Paused, 6_000, 6_000)
        until("pause")
        delay(700)
        state.value = CastState(Phase.Stopped, 6_000, 6_000)
        following.join()
        assertEquals("$said", listOf("pause", "stop"), said.dropWhile { it != "pause" })
    }

    @Test
    fun newsBeforeAnythingPlaysIsNotAStop() {
        reports.on(CastState(Phase.Ready, volume = 0.5), 0)
        reports.on(CastState(Phase.Ready, volume = 0.7), 0)
        assertEquals(emptyList<Any>(), sent())
        // The stop that is one still counts.
        reports.on(CastState(Phase.Playing, 5_000, 0), 0)
        reports.on(CastState(Phase.Ready), 2_000)
        assertEquals(listOf("start" to 105_000L, "stop" to 107_000L), sent())
    }

    @Test
    fun aLostDeviceIsNotAStop() {
        reports.on(CastState(Phase.Playing, 0, 0), 0)
        reports.on(CastState(Phase.Lost, 8_000, 8_000), 8_000)
        reports.beat(20_000)
        assertEquals(listOf("start" to 100_000L), sent())
        // Back again: it played on meanwhile.
        reports.on(CastState(Phase.Playing, 50_000, 50_000), 50_000)
        reports.beat(60_000)
        assertEquals(listOf("progress" to 160_000L), sent())
    }

    @Test
    fun onlyAFilmPlayedToItsEndIsWatched() {
        fun end(phase: Phase, at: Long): List<Pair<String, Long>> {
            events.clear()
            val r = CastReports(PlaybackReporter { events += it }, 100_000, 600_000)
            r.on(CastState(Phase.Playing, at, 0), 0)
            // The device's last word may name no position.
            r.on(CastState(phase, 0, 1_000), 1_000)
            return sent().drop(1)
        }
        assertEquals(listOf("stop" to 600_000L), end(Phase.Finished, 490_000))
        assertEquals("cut off", listOf("stop" to 301_000L), end(Phase.Finished, 200_000))
        assertEquals(listOf("stop" to 591_000L), end(Phase.Stopped, 490_000))
        assertEquals("stopped on the device", listOf("stop" to 201_000L), end(Phase.Ready, 100_000))
        assertEquals(listOf("error" to 201_000L, "stop" to 201_000L), end(Phase.Failed, 100_000))
    }
}
