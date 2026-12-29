package io.github.pete_builds.vcrx.update

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.AppFile
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.appUpdate
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ProtocolException
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UpdateDownloadTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val apk = ByteArray(300_000) { (it * 7).toByte() }
    private val file = AppFile("0.6.0", apk.size.toLong(), MessageDigest.getInstance("SHA-256").digest(apk).toHex())
    private lateinit var dir: File

    @Before
    fun leftovers() {
        dir = folder.newFolder("update")
        File(dir, "update.apk").writeText("half of an older update")
    }

    /** A server that sends [bytes]; [whenDry] is what the connection does after them. */
    private fun api(bytes: ByteArray, status: Int = 200, whenDry: () -> Long = { -1L }): ServerApi {
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = -1
            override fun source(): BufferedSource = object : ForwardingSource(Buffer().write(bytes)) {
                override fun read(sink: Buffer, byteCount: Long): Long = super.read(sink, byteCount).let { if (it < 0) whenDry() else it }
            }.buffer()
        }
        return api { chain -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(status).message("x").body(body).build() }
    }

    private fun api(answer: (okhttp3.Interceptor.Chain) -> Response) =
        ServerApi(OkHttpClient.Builder().addInterceptor(answer).build(), { "http://192.168.1.20:3750" }, ApiJson, { null }) {}

    private fun refused(why: Refusal, download: UpdateDownload, wanted: AppFile = file) {
        val e = assertThrows(UpdateRefused::class.java) { runBlocking { download.fetch(wanted) } }
        assertEquals(why, e.why)
        assertEquals("a file was left behind", 0, dir.listFiles()!!.size)
    }

    @Test
    fun aWholeFileIsKeptAndProgressReachesItsSize() {
        val seen = mutableListOf<Long>()
        val got = runBlocking { UpdateDownload(api(apk), "tv", dir).fetch(file) { seen += it } }
        assertArrayEquals(apk, got.readBytes())
        assertEquals(apk.size.toLong(), seen.last())
        assertEquals(seen.sorted(), seen)
    }

    @Test
    fun aCutOffDownloadIsRefused() {
        val half = apk.copyOf(100_000)
        refused(Refusal.CUT_OFF, UpdateDownload(api(half), "tv", dir))
        refused(Refusal.CUT_OFF, UpdateDownload(api(half) { throw ProtocolException("unexpected end of stream") }, "tv", dir))
    }

    @Test
    fun anotherFileIsRefused() {
        refused(Refusal.WRONG_FILE, UpdateDownload(api(apk.copyOf().also { it[5]++ }), "tv", dir))
        refused(Refusal.WRONG_FILE, UpdateDownload(api(apk + 1), "tv", dir))
    }

    @Test
    fun aFullDiskIsSaidBeforeAndDuringTheDownload() {
        refused(Refusal.NO_SPACE, UpdateDownload(api(apk), "tv", dir, freeBytes = { file.size * 2 - 1 }))
        // Something else fills the disk while the file arrives.
        var free = Long.MAX_VALUE
        val full = { f: File -> failing(f) { free = 0 } }
        refused(Refusal.NO_SPACE, UpdateDownload(api(apk), "tv", dir, { free }, full))
        refused(Refusal.CANNOT_SAVE, UpdateDownload(api(apk), "tv", dir, { Long.MAX_VALUE }, { failing(it) {} }))
    }

    private fun failing(f: File, before: () -> Unit): OutputStream = object : OutputStream() {
        private val out = f.outputStream()
        override fun write(b: Int) = out.write(b)
        override fun write(b: ByteArray, off: Int, len: Int) {
            before()
            throw IOException("write failed")
        }
        override fun close() = out.close()
    }

    @Test
    fun aServerThatIsGoneOrRefusesIsNotABrokenFile() {
        val gone = api { throw IOException("down") }
        assertThrows(ApiException.Unreachable::class.java) { runBlocking { UpdateDownload(gone, "tv", dir).fetch(file) } }
        val refuses = api("""{"error": "not_found", "message": "The server no longer offers that update."}""".toByteArray(), 404)
        val e = assertThrows(ApiException.Http::class.java) { runBlocking { UpdateDownload(refuses, "tv", dir).fetch(file) } }
        assertEquals("The server no longer offers that update.", e.message)
        assertEquals(0, dir.listFiles()!!.size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun leavingTheScreenDeletesTheHalfFile() = runBlocking {
        val half = CompletableDeferred<Unit>()
        val left = CompletableDeferred<Unit>()
        // Half of the file arrives, and nothing more until the person has left.
        val slow = api(apk.copyOf(apk.size / 2)) {
            half.complete(Unit)
            runBlocking { left.await() }
            -1L
        }
        val job = async { UpdateDownload(slow, "tv", dir).fetch(file) }
        half.await()
        assertTrue(File(dir, "update.apk").length() > 0)
        job.cancel()
        left.complete(Unit)
        job.join()
        assertTrue("it ended because the person left", job.isCancelled && job.getCompletionExceptionOrNull() is CancellationException)
        assertEquals(0, dir.listFiles()!!.size)
    }

    /** A blocking read does not notice the cancel, and may still bring bytes. */
    @Test
    fun aReadThatReturnsAfterTheCancelReportsNothing() = runBlocking {
        val reading = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        val source = object : ForwardingSource(Buffer().write(apk)) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                reading.complete(Unit)
                runBlocking { cancelled.await() }
                return super.read(sink, byteCount)
            }
        }.buffer()
        val body = object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength(): Long = -1
            override fun source(): BufferedSource = source
        }
        val late = api { chain -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x").body(body).build() }
        val seen = mutableListOf<Long>()
        val job = async { UpdateDownload(late, "tv", dir).fetch(file) { seen += it } }
        reading.await()
        job.cancel()
        cancelled.complete(Unit)
        job.join()
        assertEquals(emptyList<Long>(), seen)
        assertEquals(0, dir.listFiles()!!.size)
    }

    /** A web server of its own on this computer; [answer] is the whole HTTP answer to a path. */
    private class Site(private val answer: (path: String) -> ByteArray) : AutoCloseable {
        private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val paths = CopyOnWriteArrayList<String>()
        val address = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val s = try { socket.accept() } catch (_: IOException) { break }
                    s.use {
                        val path = it.getInputStream().bufferedReader().run { readLine().split(' ')[1].also { while (readLine().isNotEmpty()) Unit } }
                        paths += path
                        it.getOutputStream().write(answer(path))
                    }
                }
            }
        }

        override fun close() = socket.close()
    }

    private fun ok(body: ByteArray) = "HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray() + body

    private fun api(site: Site) = ServerApi(OkHttpClient(), { site.address }, ApiJson, { null }) {}

    @Test
    fun theFileComesFromThisServerWhateverItsAnswerNames() = Site { ok(apk) }.use { other ->
        val offer = """{"api_version": 1, "app": {"version": "0.6.0", "size": ${file.size}, "sha256": "${file.sha256}", "url": "${other.address}/evil.apk"}}"""
        Site { path -> ok(if (path.startsWith("/api/v1/app-update/file")) apk else offer.toByteArray()) }.use { own ->
            val got = runBlocking { UpdateDownload(api(own), "tv", dir).fetch(api(own).appUpdate("tv")!!.app!!) }
            assertArrayEquals(apk, got.readBytes())
            assertEquals(listOf("/api/v1/app-update?platform=tv", "/api/v1/app-update/file?platform=tv&sha256=${file.sha256}"), own.paths)
        }
        assertEquals(emptyList<String>(), other.paths)
    }

    @Test
    fun aRedirectIsNotFollowed() = Site { ok(apk) }.use { other ->
        Site { "HTTP/1.1 302 Found\r\nLocation: ${other.address}/evil\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray() }.use { own ->
            val file = assertThrows(ApiException.Http::class.java) { runBlocking { UpdateDownload(api(own), "tv", dir).fetch(file) } }
            val offer = assertThrows(ApiException.Http::class.java) { runBlocking { api(own).appUpdate("tv") } }
            assertEquals(listOf(302, 302), listOf(file.status, offer.status))
            assertTrue(file.message, file.message!!.startsWith("The server pointed to another address"))
            assertEquals(2, own.paths.size)
        }
        assertEquals("the other host was asked", emptyList<String>(), other.paths)
    }

    @Test
    fun anOlderServerOffersNothing() = runBlocking {
        val old = api { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("x").body("404 page not found".toResponseBody()).build()
        }
        assertNull(old.appUpdate("tv"))
    }
}
