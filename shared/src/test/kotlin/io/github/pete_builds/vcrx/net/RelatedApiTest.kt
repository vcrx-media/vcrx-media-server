package io.github.pete_builds.vcrx.net

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class RelatedApiTest {
    private val asked = mutableListOf<String>()

    /** A server that answers every request with [code] and [body], or not at all when [code] is null. */
    private fun api(code: Int?, body: String = "", type: String = "application/json"): ServerApi {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                asked += chain.request().url.encodedPath
                if (code == null) throw IOException("down")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("answer")
                    .body(body.toResponseBody(type.toMediaType()))
                    .build()
            }
            .build()
        return ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
    }

    private fun titles(api: ServerApi) = runBlocking { api.relatedItems(7) }.map { it.title }

    @Test
    fun theRowKeepsTheServersOrder() {
        val body = """{"items": [
            {"id": 2, "kind": "movie", "title": "Second Film", "library_id": 1},
            {"id": 3, "kind": "movie", "title": "Another Film", "library_id": 1}
        ]}"""
        assertEquals(listOf("Second Film", "Another Film"), titles(api(200, body)))
        assertEquals(listOf("/api/v1/items/7/related"), asked)
    }

    @Test
    fun anyFailureIsNoRow() {
        val none = emptyList<String>()
        // A server without the route, one that answers it with a web page, one in trouble and one that is gone.
        assertEquals(none, titles(api(404, """{"error": "not_found", "message": "Not found."}""")))
        assertEquals(none, titles(api(404, "404 page not found", "text/plain")))
        assertEquals(none, titles(api(200, "<!doctype html><title>VCRX</title>", "text/html")))
        assertEquals(none, titles(api(500, "")))
        assertEquals(none, titles(api(null)))
    }
}
