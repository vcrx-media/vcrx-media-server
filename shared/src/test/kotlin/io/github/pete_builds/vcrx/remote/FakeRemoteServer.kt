package io.github.pete_builds.vcrx.remote

import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.ServerApi
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer

/** A server for the remote's tests: event streams the test writes to, and calls it answers. */
internal class FakeRemoteServer {
    class Sent(val method: String, val path: String, val body: String)

    /** Every call that is not a stream, oldest first. */
    val calls = CopyOnWriteArrayList<Sent>()

    /** The streams opened, oldest first. */
    private val streams = LinkedBlockingQueue<Stream>()

    /** What a call gets: a status and a body, or null for a lost connection. */
    @Volatile
    var answer: (Sent) -> Pair<Int, String>? = { 204 to "" }

    /** The list of TVs, asked for once. Such a call is not one of [calls]. */
    @Volatile
    var devices: (() -> String)? = null

    val api = ServerApi(
        OkHttpClient.Builder().addInterceptor { chain -> respond(chain.request(), chain.call()::isCanceled) }.build(),
        { "http://192.168.1.20:3750" },
        ApiJson,
        { "token" },
    ) {}

    /** Reads as a socket does: it waits for bytes, and fails once the call is cancelled. */
    class Stream(private val canceled: () -> Boolean) : ResponseBody(), Source {
        private val lines = LinkedBlockingQueue<String>()

        @Volatile
        var closed = false
            private set

        fun event(name: String, data: String) = lines.put("event: $name\ndata: $data\n\n")

        /** The server ends the stream. */
        fun end() = lines.put("")

        override fun read(sink: Buffer, byteCount: Long): Long {
            while (true) {
                if (canceled()) throw IOException("Canceled")
                val text = lines.poll(20, TimeUnit.MILLISECONDS) ?: continue
                if (text.isEmpty()) return -1
                sink.writeUtf8(text)
                return text.length.toLong()
            }
        }

        override fun timeout() = Timeout.NONE
        override fun close() {
            closed = true
        }
        private val buffered = (this as Source).buffer()
        override fun source(): BufferedSource = buffered
        override fun contentType(): MediaType = "text/event-stream".toMediaType()
        override fun contentLength(): Long = -1
    }

    private fun respond(request: Request, canceled: () -> Boolean): Response {
        val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("answer")
        if (request.url.encodedPath.endsWith("/events")) {
            val stream = Stream(canceled)
            streams += stream
            return response.code(200).body(stream).build()
        }
        val sent = Sent(request.method, request.url.encodedPath, Buffer().also { request.body?.writeTo(it) }.readUtf8())
        val list = devices?.takeIf { sent.method == "GET" && sent.path.endsWith("/devices") }
        if (list == null) calls += sent
        val (code, body) = (if (list != null) 200 to list() else answer(sent)) ?: throw IOException("connection lost")
        return response.code(code).body(body.toResponseBody("application/json".toMediaType())).build()
    }

    fun stream(): Stream = streams.poll(10, TimeUnit.SECONDS) ?: error("no stream was opened")

    fun commands(): List<RemoteCommand> =
        calls.filter { it.path.endsWith("/commands") }.map { ApiJson.decodeFromString(RemoteCommand.serializer(), it.body) }
}
