package io.github.pete_builds.vcrx.net

import java.net.InetAddress
import java.net.ServerSocket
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A real server on this machine that breaks the connection in the middle of a body.
 * The read of a body goes on after its request was cancelled, so the break still
 * arrives: it must not reach a screen that has asked for something else since.
 */
class BrokenConnectionTest {
    /** One request of each kind: JSON, raw bytes, the speed test and an event stream. */
    private val requests = mapOf<String, suspend (ServerApi) -> Unit>(
        "json" to { it.home() },
        "bytes" to { it.bytes(Request.Builder().url(it.url("/file")).build()) },
        "speed test" to { it.speedTest(1_000) },
        "event stream" to { it.events("/events").collect { } },
    )

    /** What [request] ends with when its body breaks off, after a cancel or without one. */
    private fun ending(cancelled: Boolean, request: suspend (ServerApi) -> Unit): Throwable? = runBlocking {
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
            val client = OkHttpClient.Builder().eventListener(
                object : EventListener() {
                    override fun responseBodyStart(call: Call) {
                        reading.complete(Unit)
                    }
                },
            ).build()
            val api = ServerApi(client, { "http://127.0.0.1:${server.localPort}" }, ApiJson, { null }) { }
            var end: Throwable? = null
            withTimeout(10_000) {
                val job = launch { end = runCatching { request(api) }.exceptionOrNull() }
                reading.await()
                if (cancelled) job.cancel()
                breakOff.complete(Unit)
                job.join()
            }
            end
        }
    }

    @Test
    fun aBreakAfterTheCancelIsOnlyTheCancel() {
        val ends = requests.mapValues { ending(cancelled = true, it.value) }
        assertTrue("$ends", ends.values.all { it is CancellationException })
    }

    @Test
    fun aBreakWithoutACancelIsUnreachable() {
        val ends = requests.mapValues { ending(cancelled = false, it.value) }
        assertTrue("$ends", ends.values.all { it is ApiException.Unreachable })
    }
}
