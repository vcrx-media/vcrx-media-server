package io.github.pete_builds.vcrx.update

import android.content.pm.PackageInstaller
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.AppFile
import io.github.pete_builds.vcrx.net.ServerApi
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppUpdaterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val apk = ByteArray(5_000) { it.toByte() }
    private val file = AppFile("0.6.0", apk.size.toLong(), MessageDigest.getInstance("SHA-256").digest(apk).toHex(), url = "/api/v1/app-update/file")

    private class FakeInstaller : Installer {
        val running = PackageFacts("org.example.app", 40, setOf("aa"))
        var inFile: PackageFacts? = running.copy(versionCode = 41)
        var allowed = true
        val playing = ArrayDeque<Boolean>()
        val installed = mutableListOf<ByteArray>()
        var answer: suspend () -> String? = { null }

        override fun running() = running
        override fun read(file: File) = inFile
        override fun allowed() = allowed
        override fun playing() = playing.removeFirstOrNull() ?: false
        override suspend fun install(file: File): String? {
            installed += file.readBytes()
            return answer()
        }
    }

    private class Memory(override var choices: UpdateChoices = UpdateChoices()) : UpdateMemory

    private val installer = FakeInstaller()
    private val memory = Memory()
    private val dir by lazy { File(folder.root, "update") }

    /** Set, the server sends nothing until it completes, or fails when it completes with an error. */
    private var hold: CompletableDeferred<Unit>? = null
    private val asked = CompletableDeferred<Unit>()
    private var disk: (File) -> OutputStream = { it.outputStream() }
    private var body = """{"server_version": "0.6.0", "api_version": 1, "checks_on": true, "last_checked": 5,
        "app": {"version": "0.6.0", "size": 1, "sha256": "00", "notes": "", "url": "/x"}}"""

    private fun updater(scope: CoroutineScope): AppUpdater {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val isFile = chain.request().url.encodedPath.endsWith("/file")
            if (isFile) {
                asked.complete(Unit)
                hold?.let { runBlocking { it.await() } }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body(if (isFile) apk.toResponseBody() else body.toResponseBody()).build()
        }.build()
        val api = ServerApi(client, { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
        return AppUpdater(api, "tv", "0.5.1", installer, memory, UpdateDownload(api, dir, open = { disk(it) }), scope, now = { 1_000 })
    }

    private suspend fun AppUpdater.end(): InstallStep = withTimeout(20_000) { step.first { it is InstallStep.Stopped || it == InstallStep.Idle } }

    /** Presses Install and returns how it ended. */
    private fun pressed(): InstallStep = runBlocking {
        val updater = updater(this)
        updater.look()
        updater.answer.first { it != UpdateAnswer.Asking }
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it != InstallStep.Idle } }
        updater.end()
    }.also { assertEquals("a file was left behind", 0, dir.listFiles().orEmpty().size) }

    @Test
    fun aGoodUpdateReachesAndroidAndIsRemembered() {
        installer.answer = { "said no" }
        assertEquals(InstallStep.Stopped("said no"), pressed())
        assertTrue(installer.installed.single().contentEquals(apk))
        assertEquals("0.6.0", memory.choices.tried)
    }

    @Test
    fun aFileThatIsNotThisAppsUpdateNeverReachesAndroid() {
        val good = installer.inFile!!
        for ((facts, why) in mapOf(
            null to Refusal.UNREADABLE,
            good.copy(signers = setOf("bb")) to Refusal.WRONG_SIGNER,
            good.copy(packageName = "org.example.other") to Refusal.WRONG_PACKAGE,
            good.copy(versionCode = 40) to Refusal.NOT_NEWER,
            good.copy(needsServerApi = 2) to Refusal.SERVER_TOO_OLD,
        )) {
            installer.inFile = facts
            assertEquals(InstallStep.Stopped(why.message), pressed())
        }
        assertEquals(0, installer.installed.size)
        assertNull(memory.choices.tried)
    }

    @Test
    fun neverWhileSomethingPlays() {
        // Before the download, and music that starts during it.
        for (playing in listOf(listOf(true), listOf(false, true))) {
            installer.playing += playing
            val step = pressed()
            assertTrue("$step", (step as InstallStep.Stopped).message.startsWith("Something is playing"))
        }
        assertEquals(0, installer.installed.size)
    }

    @Test
    fun withoutPermissionNothingIsDownloaded() = runBlocking {
        installer.allowed = false
        val updater = updater(this)
        updater.install(file)
        assertEquals(InstallStep.NeedsPermission, updater.step.value)
        assertFalse(asked.isCompleted)
    }

    @Test
    fun leavingDuringTheDownloadEndsIt() = runBlocking {
        hold = CompletableDeferred()
        val updater = updater(this)
        updater.install(file)
        asked.await()
        updater.left(gone = false)
        hold!!.complete(Unit)
        assertEquals(InstallStep.Idle, updater.end())
        // This scope ends only when the install has, so nothing can reach Android later.
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.join() }
        assertEquals(0, installer.installed.size)
        assertEquals(0, dir.listFiles().orEmpty().size)
    }

    /** Progress comes from another thread: here the disk was still writing when the person left. */
    @Test
    fun progressThatComesAfterLeavingDoesNotStay() = runBlocking {
        val writing = CompletableDeferred<Unit>()
        val left = CompletableDeferred<Unit>()
        disk = { file ->
            object : FilterOutputStream(file.outputStream()) {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    writing.complete(Unit)
                    runBlocking { left.await() }
                    out.write(b, off, len)
                }
            }
        }
        val updater = updater(this)
        updater.install(file)
        writing.await()
        updater.left(gone = false)
        left.complete(Unit)
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.join() }
        assertEquals(InstallStep.Idle, updater.step.value)
        assertEquals(0, installer.installed.size)
        // Install works again. The steps go by faster than a watcher may see them, so the
        // disk notes the one it is opened in, and the end is the end of the coroutine.
        var during: InstallStep? = null
        disk = { file -> file.outputStream().also { during = updater.step.value } }
        updater.install(file)
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.join() }
        assertTrue("$during", during is InstallStep.Downloading)
        assertEquals(InstallStep.Idle, updater.step.value)
        assertEquals(1, installer.installed.size)
    }

    @Test
    fun androidsQuestionCoversTheScreenAndStaysUntilTheScreenIsGone() = runBlocking {
        var taken = false
        installer.answer = { try { awaitCancellation() } finally { taken = true } }
        val updater = updater(this)
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it == InstallStep.Handed } }
        updater.left(gone = false)
        assertEquals(InstallStep.Handed, updater.step.value)
        updater.left(gone = true)
        coroutineContext[kotlinx.coroutines.Job]!!.children.forEach { it.join() }
        assertTrue(taken)
        assertEquals(InstallStep.Idle, updater.step.value)
    }

    @Test
    fun laterAndSkipAreQuietAndStillOffer() = runBlocking {
        val updater = updater(this)
        suspend fun known(notify: Boolean) = withTimeout(20_000) {
            updater.answer.first { ((it as? UpdateAnswer.Known)?.state as? UpdateState.Available)?.notify == notify }
        }
        updater.look()
        known(true)
        updater.later()
        known(false)
        memory.choices = UpdateChoices()
        updater.look()
        known(true)
        updater.skip(file)
        known(false)
        assertEquals("0.6.0", memory.choices.skipped)
    }

    @Test
    fun aServerWithALaterApiAndAFailedInstallAreSaid() = runBlocking {
        memory.choices = UpdateChoices(tried = "0.6.0")
        body = body.replace("\"api_version\": 1", "\"api_version\": 2")
        val updater = updater(this)
        updater.look()
        val known = withTimeout(20_000) { updater.answer.first { it is UpdateAnswer.Known } } as UpdateAnswer.Known
        assertTrue(known.failed && known.serverTooNew)
    }

    @Test
    fun aServerThatIsGoneIsSaid() = runBlocking {
        val api = ServerApi(OkHttpClient.Builder().addInterceptor { throw IOException("down") }.build(), { "http://192.168.1.20:3750" }, ApiJson, { null }) {}
        val updater = AppUpdater(api, "tv", "0.5.1", installer, memory, UpdateDownload(api, dir), this)
        updater.look()
        val answer = withTimeout(20_000) { updater.answer.first { it != UpdateAnswer.Asking } }
        assertTrue("$answer", (answer as UpdateAnswer.Failed).message.startsWith("Cannot reach the server"))
    }

    @Test
    fun onlySuccessIsNotAFailure() {
        assertNull(installFailure(PackageInstaller.STATUS_SUCCESS, null))
        for (status in listOf(PackageInstaller.STATUS_FAILURE, PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED,
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, PackageInstaller.STATUS_FAILURE_INVALID,
            PackageInstaller.STATUS_FAILURE_STORAGE, 99)) assertFalse(installFailure(status, "detail").isNullOrBlank())
    }
}
