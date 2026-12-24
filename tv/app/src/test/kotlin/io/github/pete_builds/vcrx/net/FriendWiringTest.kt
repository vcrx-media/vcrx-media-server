package io.github.pete_builds.vcrx.net

import io.github.pete_builds.vcrx.tv.player.Friend
import io.github.pete_builds.vcrx.tv.player.itemFrom
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test

/** Where the app sends what is about a friend's title: everything stays under /peers/{id}. */
class FriendWiringTest {
    private val paths = mutableListOf<String>()

    private val client = OkHttpClient.Builder()
        .addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            paths += path
            val body = when {
                path.endsWith("/playback/sessions") ->
                    """{"session_id":"abc","decision":"direct_play","item_id":7,"version":{"id":5},
                       "stream":{"url":"/x","protocol":"progressive"},"resume_position_ms":0,"heartbeat_interval_ms":10000}"""
                path.contains("/items/") -> """{"id":7,"kind":"movie","title":"The Paper Kite"}"""
                else -> ""
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody("application/json".toMediaType()))
                .build()
        }
        .build()

    private val api = ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) { }

    @Test
    fun eventsOfAFriendsSessionGoToThatFriend() = runBlocking {
        val sessions = friendSessions(api)
        api.startPlayback(PlaybackRequest(7, capabilities = Capabilities(emptyList(), emptyList(), emptyList())), 3)
        assertEquals(3L, sessions.peerOf("abc"))
        api.postEvent("abc", PlaybackEvent("start", 0))
        // What the sender does with a stop saved before the app was killed.
        sessions.post(4, "old", PlaybackEvent("stop", 0))
        api.postEvent("mine", PlaybackEvent("start", 0))
        assertEquals(
            listOf(
                "/api/v1/peers/3/playback/sessions",
                "/api/v1/peers/3/playback/sessions/abc/events",
                "/api/v1/peers/4/playback/sessions/old/events",
                "/api/v1/playback/sessions/mine/events",
            ),
            paths,
        )
    }

    @Test
    fun detailsAndPicturesComeFromTheServerTheTitleIsOn() = runBlocking {
        api.itemFrom(Friend(3, "Robin's server"), 7)
        api.itemFrom(null, 7)
        assertEquals(listOf("/api/v1/peers/3/items/7", "/api/v1/items/7"), paths)
        assertEquals("http://192.168.1.20:3750/api/v1/peers/3/items/7/artwork/poster?width=300", api.artworkUrl(7, "poster", 300, 3))
        assertEquals("http://192.168.1.20:3750/api/v1/items/7/artwork/poster?width=300", api.artworkUrl(7, "poster", 300))
    }

    @Test
    fun friendsPicturesHaveAShortQueueOfTheirOwn() {
        val images = friendImageClient(client)
        assertNotSame(client.dispatcher, images.dispatcher)
        assertEquals(2, images.dispatcher.maxRequests)
        assertEquals(2, images.dispatcher.maxRequestsPerHost)
        assertEquals(5_000, images.callTimeoutMillis)
        // The sign-in goes with them as with everything else.
        assertEquals(client.interceptors, images.interceptors)
    }
}
