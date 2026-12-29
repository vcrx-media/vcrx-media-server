package io.github.pete_builds.vcrx.net

import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The lists the server pages are read whole, by each app's own calls. */
class WholeListsTest {
    private val asked = mutableListOf<String>()

    /** A server that holds [TOTAL] of each and gives [page] of them from the offset asked for. */
    private fun api(page: Int, body: (rows: String) -> String, row: (Int) -> String): ServerApi {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url
                asked += "${url.queryParameter("offset")}/${url.queryParameter("limit")}"
                val from = url.queryParameter("offset")!!.toInt()
                val rows = (from until minOf(from + page, TOTAL)).joinToString(",") { row(it + 1) }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("x")
                    .body(body(rows).toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
    }

    @Test
    fun everyBookOfALibrary() {
        val api = api(500, { """{"books":[$it],"total":$TOTAL}""" }) { """{"id":$it,"library_id":4,"title":"Book $it"}""" }
        val got = runBlocking { api.allAudiobooks(4) }
        assertEquals((1L..TOTAL).toList(), got.map { it.id })
        assertEquals(listOf("0/500", "500/500", "1000/500"), asked)
    }

    @Test
    fun everyArtistAndAlbumOfALibrary() {
        val artists = api(500, { """{"artists":[$it],"total":$TOTAL}""" }) { """{"id":$it,"name":"Band $it"}""" }
        assertEquals((1L..TOTAL).toList(), runBlocking { artists.allMusicArtists(4) }.map { it.id })
        val albums = api(500, { """{"albums":[$it],"total":$TOTAL}""" }) { """{"id":$it,"title":"Record $it"}""" }
        assertEquals((1L..TOTAL).toList(), runBlocking { albums.allMusicAlbums(4) }.map { it.id })
        assertEquals(List(2) { listOf("0/500", "500/500", "1000/500") }.flatten(), asked)
    }

    @Test
    fun everyEpisodeOfAShow() {
        val show = """{"id":3,"title":"A Show"}"""
        val api = api(200, { """{"podcast":$show,"episodes":[$it],"total":$TOTAL}""" }) { """{"id":$it,"podcast_id":3,"title":"Episode $it"}""" }
        val got = runBlocking { api.wholePodcastShow(3) }
        assertEquals((1L..TOTAL).toList(), got.episodes.map { it.id })
        assertEquals("A Show", got.podcast.title)
        assertEquals(listOf("0/200", "200/200", "400/200", "600/200", "800/200", "1000/200", "1200/200"), asked)
    }

    // The screen that cancelled the load must not be handed an error to show.
    @Test
    fun aCancelledFirstRequestIsNotAnError() {
        var seen: ApiException? = null
        runBlocking {
            lateinit var load: Job
            val client = OkHttpClient.Builder()
                .addInterceptor { _ ->
                    load.cancel()
                    throw IOException("Canceled")
                }
                .build()
            val api = ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
            load = launch(start = CoroutineStart.LAZY) {
                try {
                    api.wholePodcastShow(3)
                } catch (e: ApiException) {
                    seen = e
                }
            }
            load.join()
        }
        assertNull(seen)
    }

    private companion object {
        const val TOTAL = 1201
    }
}
