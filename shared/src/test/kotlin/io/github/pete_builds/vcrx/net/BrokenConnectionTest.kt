package io.github.pete_builds.vcrx.net

import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A real server on this machine that stops in the middle of a body: it breaks the
 * connection, or holds it open. A screen that has asked for something else since
 * must not hear of it, and must not wait for it.
 */
class BrokenConnectionTest {
    /** One request of each kind: JSON, raw bytes, the speed test and an event stream. */
    private val requests = mapOf<String, suspend (ServerApi) -> Unit>(
        "json" to { it.home() },
        "bytes" to { it.bytes(Request.Builder().url(it.url("/file")).build()) },
        "speed test" to { it.speedTest(1_000) },
        "event stream" to { it.events("/events").collect { } },
    )

    /** What [request] ends with when its body breaks off, after a cancel or without one, or never ends and is cancelled. */
    private fun ending(cancelled: Boolean, breaks: Boolean = true, request: suspend (ServerApi) -> Unit): Throwable? = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val reading = CompletableDeferred<Unit>()
            val breakOff = CompletableDeferred<Unit>()
            thread(isDaemon = true) {
                server.accept().use { socket ->
                    val lines = socket.getInputStream().bufferedReader()
                    while (!lines.readLine().isNullOrEmpty()) Unit
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 1000\r\n\r\n[".toByteArray())
                    runBlocking { breakOff.await() }
                }
            }
            val client = OkHttpClient.Builder().readTimeout(Duration.ZERO).eventListener(
                object : EventListener() {
                    override fun responseBodyStart(call: Call) {
                        reading.complete(Unit)
                    }
                },
            ).build()
            val api = ServerApi(client, { "http://127.0.0.1:${server.localPort}" }, ApiJson, { null }) { }
            var end: Throwable? = null
            try {
                // Outside the limit, which would wait for it: a request that hangs must fail the test, not hold it.
                val job = launch { end = runCatching { request(api) }.exceptionOrNull() }
                withTimeout(10_000) {
                    reading.await()
                    if (cancelled) job.cancel()
                    if (breaks) breakOff.complete(Unit)
                    job.join()
                }
            } finally {
                breakOff.complete(Unit)
            }
            end
        }
    }

    @Test
    fun aBreakAfterTheCancelIsOnlyTheCancel() {
        val ends = requests.mapValues { ending(cancelled = true, request = it.value) }
        assertTrue("$ends", ends.values.all { it is CancellationException })
    }

    @Test
    fun aBreakWithoutACancelIsUnreachable() {
        val ends = requests.mapValues { ending(cancelled = false, request = it.value) }
        assertTrue("$ends", ends.values.all { it is ApiException.Unreachable })
    }

    /** The server holds the connection open: only closing the call ends the read. */
    @Test
    fun aCancelDoesNotWaitForTheRestOfTheBody() {
        val ends = requests.mapValues { ending(cancelled = true, breaks = false, it.value) }
        assertTrue("$ends", ends.values.all { it is CancellationException })
    }

    /** The control: an answer that comes in pieces, longer than one buffer, arrives whole. */
    @Test
    fun anAnswerInPiecesArrivesWhole() = runBlocking {
        val sent = ByteArray(300_000) { (it % 251).toByte() }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                server.accept().use { socket ->
                    val lines = socket.getInputStream().bufferedReader()
                    while (!lines.readLine().isNullOrEmpty()) Unit
                    val out = socket.getOutputStream()
                    out.write("HTTP/1.1 200 OK\r\nContent-Length: ${sent.size}\r\n\r\n".toByteArray())
                    sent.toList().chunked(100_000).forEach { out.write(it.toByteArray()); out.flush(); Thread.sleep(20) }
                }
            }
            val api = ServerApi(OkHttpClient(), { "http://127.0.0.1:${server.localPort}" }, ApiJson, { null }) { }
            assertArrayEquals(sent, api.bytes(Request.Builder().url(api.url("/file")).build()))
        }
    }
}
