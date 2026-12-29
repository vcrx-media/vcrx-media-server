package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.AudiobookDetail
import io.github.pete_builds.vcrx.net.Capabilities
import io.github.pete_builds.vcrx.net.PodcastEpisode
import io.github.pete_builds.vcrx.net.ServerApi
import java.io.IOException
import java.util.concurrent.CountDownLatch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** What a phone says it can play, where the answer does not depend on it. */
val NOTHING_SPECIAL: Capabilities = ApiJson.decodeFromString(
    Capabilities.serializer(),
    """{"containers":[],"video_codecs":[],"audio_codecs":[],"hdr_types":[],"subtitle_codecs":[],"max_width":0,"max_height":0}""",
)

/** A server that answers each path (or path?offset=N, for a later page) with the JSON set for it, 404 for the rest, and nothing at all while [down]. */
class FakeServer(vararg answers: Pair<String, String>) {
    val answers = mutableMapOf(*answers)
    val asked = mutableListOf<String>()
    var down = false

    /** Paths whose answer waits until the latch opens. */
    val held = mutableMapOf<String, CountDownLatch>()

    val api = ServerApi(
        OkHttpClient.Builder().addInterceptor { chain ->
            val path = chain.request().url.encodedPath
            val offset = chain.request().url.queryParameter("offset")
            synchronized(asked) { asked += path }
            held[path]?.await()
            if (down) throw IOException("no route")
            val body = this.answers["$path?offset=$offset"] ?: this.answers[path]
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(if (body == null) 404 else 200).message("")
                .body((body ?: "{}").toResponseBody("application/json".toMediaType())).build()
        }.build(),
        { "http://192.168.1.20:3750" },
        ApiJson,
        { "token" },
    ) {}
}

/** A phone with [keys] downloaded. */
class FakePhone(private val keys: Set<String> = emptySet()) : PhoneAudio {
    var tracks = emptyList<DownloadedTrack>()
    var book: AudiobookDetail? = null
    var episode: PodcastEpisode? = null

    /** The place kept on the phone, in seconds; null lets the server's stand. */
    var place: Double? = null

    override fun has(key: String) = key in keys
    override fun tracks() = tracks
    override fun books() = listOfNotNull(book?.let { DownloadedBook(it.id, it.title, it.author) })
    override fun episodes() = emptyList<DownloadedEpisode>()
    override fun recentEpisodes() = listOfNotNull(episode)
    override fun book(bookId: Long) = book?.takeIf { it.id == bookId }
    override fun episode(episodeId: Long) = episode?.takeIf { it.id == episodeId }
    override fun resumeFor(kind: String, id: Long, serverS: Double?, serverFinished: Boolean) =
        place ?: serverS?.takeUnless { serverFinished } ?: 0.0
}
