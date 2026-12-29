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
import kotlinx.coroutines.Job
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
    private val file = AppFile("0.6.0", apk.size.toLong(), MessageDigest.getInstance("SHA-256").digest(apk).toHex())

    private class FakeInstaller : Installer {
        val running = PackageFacts("org.example.app", 40, setOf("aa"))
        var inFile: PackageFacts? = running.copy(versionCode = 41)
        var allowed = true
        val playing = ArrayDeque<Boolean>()
        val installed = mutableListOf<ByteArray>()
        /** What Android replies once the update is committed. */
        var android: (reply: (InstallReply) -> Unit) -> Unit = { it(InstallReply.Ended(PackageInstaller.STATUS_SUCCESS, null)) }
        var copying: () -> Unit = {}
        var refuses: RuntimeException? = null
        var opened = 0
        var closed = 0
        var readOn: Thread? = null
        /** The files left beside the app when Android was asked. */
        var staged: Int? = null
        var dir: File? = null

        override fun running() = running
        override fun read(file: File) = inFile.also { readOn = Thread.currentThread() }
        override fun allowed() = allowed
        override fun playing() = playing.removeFirstOrNull() ?: false
        override fun open(size: Long): InstallSession {
            refuses?.let { throw it }
            opened++
            return object : InstallSession {
                override fun copy(file: File) {
                    copying()
                    installed += file.readBytes()
                }

                override fun commit(reply: (InstallReply) -> Unit) {
                    staged = dir?.listFiles()?.size
                    android(reply)
                }

                override fun close() {
                    closed++
                }
            }
        }
    }

    private class Memory(override var choices: UpdateChoices = UpdateChoices()) : UpdateMemory

    private val installer = FakeInstaller()
    private val memory = Memory()
    private val dir by lazy { File(folder.root, "update") }

    /** Set, the server sends nothing until it completes, or fails when it completes with an error. */
    private var hold: CompletableDeferred<Unit>? = null
    private val asked = CompletableDeferred<Unit>()

    /** Called with the host of each request, on its thread, before it is answered. */
    private var holdAnswer: ((String) -> Unit)? = null
    private var server = "http://192.168.1.20:3750"
    private var disk: (File) -> OutputStream = { it.outputStream() }
    private var body = """{"server_version": "0.6.0", "api_version": 1, "checks_on": true, "last_checked": 5,
        "app": {"version": "0.6.0", "size": 1, "sha256": "00", "notes": ""}}"""

    private fun updater(scope: CoroutineScope): AppUpdater {
        installer.dir = dir
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            holdAnswer?.invoke(chain.request().url.host)
            val isFile = chain.request().url.encodedPath.endsWith("/file")
            if (isFile) {
                asked.complete(Unit)
                hold?.let { runBlocking { it.await() } }
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("x")
                .body(if (isFile) apk.toResponseBody() else body.toResponseBody()).build()
        }.build()
        val api = ServerApi(client, { server }, ApiJson, { null }) {}
        return AppUpdater(api, "tv", "0.5.1", installer, memory, UpdateDownload(api, "tv", dir, open = { disk(it) }), scope, now = { 1_000 })
    }

    private suspend fun AppUpdater.end(): InstallStep = withTimeout(20_000) { step.first { it is InstallStep.Stopped || it == InstallStep.Idle } }

    /** An updater whose screen is open, with an offer on it. */
    private suspend fun offering(scope: CoroutineScope): AppUpdater = updater(scope).also { updater ->
        updater.look()
        withTimeout(20_000) { updater.answer.first { it is UpdateAnswer.Known } }
    }

    /** Waits until nothing runs in [scope], also not what the last thing to run has started. */
    private suspend fun settled(scope: CoroutineScope) {
        val job = scope.coroutineContext[Job]!!
        while (true) (job.children.firstOrNull() ?: return).join()
    }

    /** Presses Install and returns how it ended. */
    private fun pressed(): InstallStep = runBlocking {
        val updater = offering(this)
        updater.install(file)
        // Not by its steps: a good one ends where it began, and a fast one is over before they are seen.
        settled(this)
        updater.step.value
    }.also {
        assertEquals("a file was left behind", 0, dir.listFiles().orEmpty().size)
        assertEquals("a session was left open", installer.opened, installer.closed)
    }

    @Test
    fun aGoodUpdateReachesAndroidAndIsRemembered() {
        installer.android = { it(InstallReply.Ended(PackageInstaller.STATUS_FAILURE_ABORTED, null)) }
        assertEquals(InstallStep.Stopped(installFailure(PackageInstaller.STATUS_FAILURE_ABORTED, null)!!), pressed())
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
        val updater = offering(this)
        updater.install(file)
        assertEquals(InstallStep.NeedsPermission, updater.step.value)
        assertFalse(asked.isCompleted)
    }

    @Test
    fun leavingDuringTheDownloadEndsIt() = runBlocking {
        hold = CompletableDeferred()
        val updater = offering(this)
        updater.install(file)
        asked.await()
        updater.left(gone = false)
        hold!!.complete(Unit)
        assertEquals(InstallStep.Idle, updater.end())
        // This scope ends only when the install has, so nothing can reach Android later.
        settled(this)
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
        val updater = offering(this)
        updater.install(file)
        writing.await()
        updater.left(gone = false)
        left.complete(Unit)
        settled(this)
        assertEquals(InstallStep.Idle, updater.step.value)
        assertEquals(0, installer.installed.size)
        // Install works again. The steps go by faster than a watcher may see them, so the
        // disk notes the one it is opened in, and the end is the end of the coroutine.
        var during: InstallStep? = null
        disk = { file -> file.outputStream().also { during = updater.step.value } }
        updater.install(file)
        settled(this)
        assertTrue("$during", during is InstallStep.Downloading)
        assertEquals(InstallStep.Idle, updater.step.value)
        assertEquals(1, installer.installed.size)
    }

    @Test
    fun androidsQuestionCoversTheScreenAndStaysUntilTheScreenIsGone() = runBlocking {
        installer.android = { it(InstallReply.Question {}) }
        val updater = offering(this)
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it == InstallStep.Handed } }
        updater.left(gone = false)
        assertEquals(InstallStep.Handed, updater.step.value)
        updater.left(gone = true)
        settled(this)
        assertEquals(1, installer.closed)
        assertEquals(InstallStep.Idle, updater.step.value)
    }

    /** A copy cannot be stopped half way, so its session must be closed once it returns. */
    @Test
    fun leavingDuringTheCopyClosesTheSessionAndAsksNothing() = runBlocking {
        val copying = CompletableDeferred<Unit>()
        val left = CompletableDeferred<Unit>()
        installer.copying = {
            copying.complete(Unit)
            runBlocking { left.await() }
        }
        var committed = false
        installer.android = {
            committed = true
            it(InstallReply.Ended(PackageInstaller.STATUS_FAILURE_ABORTED, null))
        }
        val updater = offering(this)
        updater.install(file)
        copying.await()
        assertEquals(InstallStep.Preparing, updater.step.value)
        updater.left(gone = false)
        left.complete(Unit)
        settled(this)
        assertFalse(committed)
        assertEquals(1, installer.closed)
        assertEquals(InstallStep.Idle, updater.step.value)
        assertEquals(0, dir.listFiles().orEmpty().size)
    }

    /** An update that works ends this app at once, so nothing after the commit can be relied on. */
    @Test
    fun theFileIsGoneBeforeAndroidIsAsked() {
        assertEquals(InstallStep.Idle, pressed())
        assertEquals(0, installer.staged)
    }

    @Test
    fun aQuestionThatCannotBeShownEndsTheInstall() {
        for (show in listOf(null, { throw SecurityException("blocked") }, { throw IllegalArgumentException("no such screen") })) {
            installer.android = { it(InstallReply.Question(show)) }
            assertEquals(InstallStep.Stopped(NO_QUESTION), pressed())
        }
    }

    @Test
    fun aQuestionThatWasLostCanBeCancelledAndInstallWorksAgain() = runBlocking {
        lateinit var late: (InstallReply) -> Unit
        installer.android = {
            late = it
            it(InstallReply.Question {})
        }
        val updater = offering(this)
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it == InstallStep.Handed } }
        updater.cancel()
        // Android's reply was on its way.
        late(InstallReply.Question { error("a question opened after Cancel") })
        late(InstallReply.Ended(PackageInstaller.STATUS_FAILURE_ABORTED, null))
        settled(this)
        assertEquals(1, installer.closed)
        assertEquals(InstallStep.Idle, updater.step.value)
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it == InstallStep.Handed } }
        updater.cancel()
    }

    @Test
    fun anAndroidThatNeverAnswersCanBeCancelledAndInstallWorksAgain() = runBlocking {
        val committed = CompletableDeferred<(InstallReply) -> Unit>()
        installer.android = { committed.complete(it) }
        val updater = offering(this)
        updater.install(file)
        val late = committed.await()
        assertTrue("no way out of ${updater.step.value}", updater.step.value.canCancel)
        updater.cancel()
        settled(this)
        assertEquals(1, installer.closed)
        assertEquals(InstallStep.Idle, updater.step.value)
        // The answer comes after all, too late to open anything.
        late(InstallReply.Question { error("a question opened after Cancel") })
        installer.android = { it(InstallReply.Question {}) }
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it == InstallStep.Handed } }
        updater.cancel()
    }

    @Test
    fun aSessionAndroidRefusesIsSaid() {
        installer.refuses = SecurityException("a rule on this device")
        assertEquals(InstallStep.Stopped(installFailure(PackageInstaller.STATUS_FAILURE_BLOCKED, null)!!), pressed())
    }

    @Test
    fun theFileIsReadOffTheMainThread() {
        pressed()
        assertTrue(installer.readOn != null && installer.readOn != Thread.currentThread())
    }

    @Test
    fun aMessageGoesWhenItsScreenDoes() = runBlocking {
        installer.android = { it(InstallReply.Ended(PackageInstaller.STATUS_FAILURE_ABORTED, null)) }
        val updater = offering(this)
        updater.install(file)
        withTimeout(20_000) { updater.step.first { it is InstallStep.Stopped } }
        updater.left(gone = false)
        assertTrue(updater.step.value is InstallStep.Stopped)
        updater.left(gone = true)
        assertEquals(InstallStep.Idle, updater.step.value)
    }

    @Test
    fun anotherServerStartsWithNoOffer() = runBlocking {
        val updater = offering(this)
        server = "http://192.168.1.30:3750"
        // The old offer is still on the screen: pressing it asks the new server instead.
        updater.install(file)
        assertEquals(UpdateAnswer.Asking, updater.answer.value)
        assertEquals(InstallStep.Idle, updater.step.value)
        withTimeout(20_000) { updater.answer.first { it is UpdateAnswer.Known } }
        settled(this)
        assertFalse(asked.isCompleted)
        assertEquals(0, installer.opened)
    }

    @Test
    fun anAnswerFromTheLastServerIsDropped() = runBlocking {
        val old = body
        body = old.replace("0.6.0", "0.5.1")
        val asking = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        // The first server is slow, and offers something; the second has nothing newer.
        holdAnswer = { host ->
            if (host == "192.168.1.20") {
                asking.complete(Unit)
                runBlocking { go.await() }
            }
        }
        val updater = updater(this)
        updater.look()
        asking.await()
        server = "http://192.168.1.30:3750"
        updater.look()
        val answer = withTimeout(20_000) { updater.answer.first { it is UpdateAnswer.Known } }
        body = old
        go.complete(Unit)
        settled(this)
        assertEquals(answer, updater.answer.value)
        assertTrue("$answer", (answer as UpdateAnswer.Known).state is UpdateState.Current)
    }

    /** Nothing told the updater of the change: the answer itself comes too late. */
    @Test
    fun aServerThatChangesDuringTheQuestionIsAskedAgain() = runBlocking {
        val hosts = mutableListOf<String>()
        holdAnswer = {
            synchronized(hosts) { hosts += it }
            server = "http://192.168.1.30:3750"
        }
        updater(this).look()
        settled(this)
        assertEquals(listOf("192.168.1.20", "192.168.1.30"), hosts)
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
        val updater = AppUpdater(api, "tv", "0.5.1", installer, memory, UpdateDownload(api, "tv", dir), this)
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
