package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.mobile.cast.CastCheck.Verdict
import io.github.pete_builds.vcrx.mobile.cast.FakeCastDevice.Companion.text
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ServerApi
import java.net.ConnectException
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The whole hand check against the fake device and a server that answers as VCRX does. */
class CastCheckTest {
    private val device = FakeCastDevice()

    /** Long waits: on a busy machine nothing here may run out by itself. A test of a limit shortens that one. */
    private val times = CastConnection.Times(answerMs = 20_000, openMs = 20_000, pingMs = 50, silenceMs = 20_000)
    private val asked = CopyOnWriteArrayList<String>()
    private val lines = CopyOnWriteArrayList<String>()
    private var ticketStatus = 201

    private val api = ServerApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            asked += path
            val body = when {
                path.endsWith("/cast") && ticketStatus == 409 -> """{"error":"cast_needs_hls","message":"The server cannot prepare this title for a Cast device."}"""
                path.endsWith("/cast") -> """{"base_url":"/api/v1/cast/SECRET","expires_at":1}"""
                path.endsWith("/seek") -> """{"start_ms":0,"url":"/api/v1/playback/sessions/p1/hls/r1/index.m3u8"}"""
                path.endsWith("/events") -> "{}"
                else -> """{"session_id":"p1","item_id":4,"version":{"id":9,"duration_ms":60000},"stream":{"url":"/x","protocol":"hls","mime_type":"x"}}"""
            }
            val status = if (path.endsWith("/cast")) ticketStatus else 200
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x").body(body.toResponseBody()).build()
        }.build(),
        { "http://192.168.1.20:3750" }, ApiJson, { null },
    ) {}

    private fun check(
        times: CastConnection.Times = this.times,
        startMs: Long = 20_000,
        connect: suspend (CastTrace) -> CastDevice = { t -> CastConnection.over({ 1_000 }, null, times, t) { device.connect() } },
    ) = runBlocking {
        CastCheck(
            connect,
            media = { CastStart.of(api, "http://192.168.1.20:3750".toHttpUrl(), Item(id = 4, kind = "movie", title = "Glass Harbour"), "Chromecast").media },
            say = { lines += it }, startMs = startMs, playMs = 100,
        ).run()
    }

    @After
    fun tidy() = device.close()

    @Test
    fun aDeviceThatPlaysIsAcceptedAndStopped() {
        val r = check()
        assertEquals(r.text, Verdict.ACCEPTED, r.verdict)
        assertTrue(r.text, "Every step worked" in r.text)
        assertEquals("http://192.168.1.20:3750/api/v1/cast/SECRET/hls/r1/index.m3u8", (device.next("LOAD").second["media"] as kotlinx.serialization.json.JsonObject).text("contentId"))
        device.next("STOP")
        assertFalse("the ticket is on screen: $lines", lines.any { "SECRET" in it })
    }

    @Test
    fun aRefusalNamesItsStep() {
        fun closeOn(type: String) {
            device.instead = { (it.text("type") == type).also { hit -> if (hit) device.hangUp() } }
        }
        val unreached = check { t -> t.on(CastStep.Reach, "connecting"); CastConnection.over({ 1 }, null, times, t) { throw ConnectException("no") } }
        assertEquals(unreached.text, Verdict.UNCLEAR, unreached.verdict)
        val secure = check { t -> CastConnection.over({ 1 }, null, times, t, { CastConnection.secure(it, "127.0.0.1", device.port) }) { CastConnection.reach("127.0.0.1", device.port, t) } }
        assertTrue(secure.text, secure.verdict == Verdict.REFUSED && "step 2" in secure.text)
        // It hangs up at the first question, or never answers it.
        closeOn("GET_STATUS")
        assertTrue(check().text.startsWith("REFUSED at step 3"))
        device.instead = { true }
        assertTrue(check(times.copy(answerMs = 300)).text.startsWith("REFUSED at step 3"))
        device.instead = { b -> (b.text("type") == "LAUNCH").also { if (it) device.say("""{"type":"LAUNCH_ERROR","requestId":${b.text("requestId")},"reason":"NOT_ALLOWED"}""", "receiver") } }
        assertTrue(check().text.startsWith("REFUSED at step 4"))
        assertTrue("$lines", "Open: got LAUNCH_ERROR NOT_ALLOWED on receiver" in lines)
        assertEquals("nothing was opened on the server for a device that refused", emptyList<String>(), asked)
    }

    @Test
    fun aTitleThatDoesNotPlayIsNotARefusal() {
        device.instead = { b -> (b.text("type") == "LOAD").also { if (it) device.say("""{"type":"LOAD_FAILED","requestId":${b.text("requestId")}}""", "media", "t-s-1") } }
        assertTrue(check().text.let { it.startsWith("The device ACCEPTED") && "identity check is not the problem" in it })
        device.next("STOP")
        device.instead = { b -> (b.text("type") == "LOAD").also { if (it) device.playing("BUFFERING", b.text("requestId")!!) } }
        assertTrue(check(startMs = 300).text.let { it.startsWith("The device ACCEPTED") && "did not start" in it })
        device.next("STOP")
        device.instead = { false }
        ticketStatus = 404
        assertTrue(check().text.let { it.startsWith("The device ACCEPTED") && "too old" in it })
        device.next("STOP")
        assertEquals("the session that was opened is ended", "/api/v1/playback/sessions/p1/events", asked.last())
        // A server that makes no HLS gives no ticket: its own words are said, and nothing is loaded.
        ticketStatus = 409
        asked.clear()
        assertTrue(check().text.let { it.startsWith("The device ACCEPTED") && "cannot prepare this title" in it })
        assertEquals("STOP", device.next("STOP").second.text("type"))
        assertEquals("ended here too", "/api/v1/playback/sessions/p1/events", asked.last())
        assertFalse("no stream was asked for", asked.any { it.endsWith("/seek") })
    }
}
