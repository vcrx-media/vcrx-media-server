package io.github.pete_builds.vcrx.net

import java.io.IOException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** A server with one library of invented films, which a test can change or switch off between two pages. */
class FilmLibraryServer(count: Int) {
    /** The ids in the order the server lists them. */
    @Volatile var films: List<Long> = (1L..count).toList()

    @Volatile var down = false

    /** The library is gone, or no longer this viewer's: the server answers both with a 404. */
    @Volatile var taken = false

    /** Runs before each answer with how many were given: a scan that works while the app reads. */
    @Volatile var before: (answers: Int) -> Unit = {}

    @Volatile var watched: Set<Long> = emptySet()

    /** What was asked for: sort, order and offset. */
    val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        if (down) throw IOException("no route")
        before(asked.size)
        val offset = url.queryParameter("offset")!!.toInt()
        val limit = url.queryParameter("limit")!!.toInt().coerceAtMost(500) // as the server's own limit
        asked += "${url.queryParameter("sort")} ${url.queryParameter("order")} $offset"
        val rows = films.drop(offset).take(limit).joinToString(",") {
            """{"id":$it,"kind":"movie","title":"Tape $it","watch":{"played":${it in watched}}}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(if (taken) 404 else 200).message("")
            .body((if (taken) """{"error":"not_found","message":"Not found."}""" else """{"items":[$rows],"total":${films.size}}""").toResponseBody("application/json".toMediaType())).build()
    }.build()

    val api = ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
}
