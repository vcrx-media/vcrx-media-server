package io.github.pete_builds.vcrx.net

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The requests that once differed between the apps' own copies of [ServerApi]. The
 * phone asks for none of what only the TV does (a friend's server, a small live
 * picture, a short collection), so its requests must be the plain ones.
 */
class ServerApiRequestsTest {
    private val sent = mutableListOf<Request>()

    private fun api(body: String, clientName: String = "android") = ServerApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            sent += chain.request()
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }.build(),
        { "http://192.168.1.20:3750" },
        ApiJson,
        { "token" },
        clientName,
    ) {}

    private fun lastPath() = sent.last().url.run { encodedPath + (encodedQuery?.let { "?$it" } ?: "") }

    @Test
    fun switchingProfileNamesTheApp() {
        val login = """{"token":"t","user":{"id":1,"username":"a"}}"""
        for (name in listOf("android", "tv")) {
            runBlocking { api(login, name).switchProfile(SwitchRequest(2, null, null, Device("d", "n", "m", "p", "c", "1"))) }
            assertEquals(name, sent.last().header("X-VCRX-Client"))
        }
    }

    @Test
    fun aCollectionIsAskedForWholeUnlessLimited() {
        val api = api("""{"collection":{"id":4,"name":"Rivers"},"items":[]}""")
        runBlocking { api.collection(4) }
        assertEquals("/api/v1/collections/4", lastPath())
        runBlocking { api.collection(4, limit = 12) }
        assertEquals("/api/v1/collections/4?limit=12", lastPath())
    }

    @Test
    fun aLiveChannelIsWatchedAtFullSizeUnlessSmallIsAskedFor() {
        val api = api("""{"run":"r1","playlist":"/live/9.m3u8"}""")
        runBlocking { api.liveWatch(9) }
        assertEquals("/api/v1/live/channels/9/watch", lastPath())
        runBlocking { api.liveWatch(9, small = true) }
        assertEquals("/api/v1/live/channels/9/watch?size=small", lastPath())
    }

    @Test
    fun eventsAndArtworkGoToThisServerUnlessTheTitleIsAFriends() {
        val api = api("{}")
        assertNull(api.peerOf("s1"))
        runBlocking { api.postEvent("s1", PlaybackEvent(type = "stop", positionMs = 0)) }
        assertEquals("/api/v1/playback/sessions/s1/events", lastPath())
        runBlocking { api.postEvent("s1", PlaybackEvent(type = "stop", positionMs = 0), peerId = 3) }
        assertEquals("/api/v1/peers/3/playback/sessions/s1/events", lastPath())
        assertEquals("http://192.168.1.20:3750/api/v1/items/7/artwork/poster?width=480", api.artworkUrl(7, "poster", 480))
        assertEquals("http://192.168.1.20:3750/api/v1/peers/3/items/7/artwork/poster?width=480", api.artworkUrl(7, "poster", 480, peerId = 3))
    }

    /** A page's author and series lists cover the whole library, so only the dashboard, which shows them, asks for them. */
    @Test
    fun onlyTheAudiobookDashboardAsksForTheAuthorAndSeriesLists() {
        val api = api("""{"books":[],"total":0}""")
        runBlocking { api.allAudiobooks(4, "added") }
        assertEquals("/api/v1/audiobooks/libraries/4/books?sort=added&limit=500&offset=0&facets=0", lastPath())
        runBlocking { api.audiobooks(4, "added", 20) }
        assertEquals("/api/v1/audiobooks/libraries/4/books?sort=added&limit=20&offset=0", lastPath())
    }

    /** The one body the TV encoded by hand; it now goes through the same helper, with the same bytes. */
    @Test
    fun aBooksPlaceIsSentAsJson() {
        runBlocking { api("{}").saveAudiobookProgress(5, 12.5) }
        val body = okio.Buffer().also { sent.last().body!!.writeTo(it) }.readUtf8()
        assertEquals("PUT /api/v1/audiobooks/books/5/progress", sent.last().method + " " + lastPath())
        assertEquals("application/json; charset=utf-8", sent.last().body!!.contentType().toString())
        assertEquals("""{"position_s":12.5}""", body)
    }
}
