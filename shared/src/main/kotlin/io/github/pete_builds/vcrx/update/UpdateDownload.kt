package io.github.pete_builds.vcrx.update

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.AppFile
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.appFile
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Downloads an app file from the server into [dir], a private folder of this
 * app that holds nothing else, and keeps it only when it is whole and its
 * SHA-256 is the announced one. [freeBytes] and [open] are the disk, for tests.
 */
class UpdateDownload(
    private val api: ServerApi,
    /** "tv" or "phone". */
    private val platform: String,
    private val dir: File,
    private val freeBytes: () -> Long = { dir.usableSpace },
    private val open: (File) -> OutputStream = { it.outputStream() },
) {
    /**
     * The checked file. Throws [UpdateRefused], or [ApiException] when the server
     * did not start sending. However it fails, or is cancelled, no file stays.
     */
    suspend fun fetch(file: AppFile, onProgress: (Long) -> Unit = {}): File = withContext(Dispatchers.IO) {
        clear()
        dir.mkdirs()
        // Android's installer makes a copy of its own.
        if (freeBytes() < file.size * 2) throw UpdateRefused(Refusal.NO_SPACE)
        val target = File(dir, "update.apk")
        var done = false
        var received = 0L
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            saving { open(target) }.use { out ->
                api.appFile(platform, file) { source ->
                    val chunk = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = source.read(chunk)
                        // The read may have waited past a cancel: nothing more is reported then.
                        coroutineContext.ensureActive()
                        if (n < 0) break
                        received += n
                        if (received > file.size) throw UpdateRefused(Refusal.WRONG_FILE)
                        sha.update(chunk, 0, n)
                        saving { out.write(chunk, 0, n) }
                        onProgress(received)
                    }
                }
                saving { out.flush() }
            }
            if (received < file.size) throw UpdateRefused(Refusal.CUT_OFF)
            if (!sha.digest().toHex().equals(file.sha256, ignoreCase = true)) throw UpdateRefused(Refusal.WRONG_FILE)
            done = true
            target
        } catch (e: ApiException.Unreachable) {
            if (received > 0) throw UpdateRefused(Refusal.CUT_OFF, e)
            throw e
        } finally {
            if (!done) clear()
        }
    }

    /** Deletes what an earlier update left. */
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Runs a disk step. Its failure must not read as the network's, which is an IOException too. */
    private inline fun <T> saving(step: () -> T): T = try {
        step()
    } catch (e: IOException) {
        throw UpdateRefused(if (freeBytes() < 1024 * 1024) Refusal.NO_SPACE else Refusal.CANNOT_SAVE, e)
    }
}

/** Lower-case hex, as in SHA256SUMS.txt. */
fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
