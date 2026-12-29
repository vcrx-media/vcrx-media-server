package io.github.pete_builds.vcrx.update

import android.content.pm.PackageInstaller
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** One session with Android's installer: its own copy of the app file, and its question to the person. */
interface InstallSession {
    /** Copies [file] into the session. It blocks. */
    fun copy(file: File)

    /** Asks Android to install the copy. [reply] hears what comes of it, on the main thread. */
    fun commit(reply: (InstallReply) -> Unit)

    /** Ends what is left of the session: its copy, its question and its replies. Never throws. */
    fun close()
}

sealed interface InstallReply {
    /** Android wants the person's yes. [show] opens its question, and is null when Android sent none. */
    class Question(val show: (() -> Unit)?) : InstallReply
    class Ended(val status: Int, val detail: String?) : InstallReply
}

/**
 * Hands [apk] to Android and returns null when it was installed (this app then
 * ends), or why not. It owns the session from its start: however this ends,
 * also when it is cancelled during the copy, the session is closed. [onQuestion]
 * is told when Android's question is open.
 */
internal suspend fun handOver(installer: Installer, apk: File, onQuestion: () -> Unit): String? {
    var session: InstallSession? = null
    return try {
        val own = withContext(Dispatchers.IO) {
            installer.open(apk.length()).also {
                session = it
                it.copy(apk)
                // Android has a copy of its own, and an update that works ends this app before it can tidy up.
                apk.delete()
            }
        }
        suspendCancellableCoroutine { end ->
            own.commit { reply ->
                // A reply may still be on its way when the person has left.
                if (end.isActive) {
                    when (reply) {
                        is InstallReply.Ended -> end.resume(installFailure(reply.status, reply.detail))
                        is InstallReply.Question -> if (shown(reply)) onQuestion() else end.resume(NO_QUESTION)
                    }
                }
            }
        }
    } catch (e: IOException) {
        Refusal.CANNOT_SAVE.message
    } catch (e: SecurityException) {
        // Android may refuse a session outright, for example where a rule on the device forbids installs.
        installFailure(PackageInstaller.STATUS_FAILURE_BLOCKED, null)
    } catch (e: CancellationException) {
        throw e
    } catch (e: IllegalStateException) {
        installFailure(PackageInstaller.STATUS_FAILURE, e.message)
    } finally {
        session?.close()
    }
}

/** Opens the question. A device without the screen for it, or that forbids it, throws one of several exceptions. */
private fun shown(question: InstallReply.Question): Boolean = try {
    question.show?.invoke() != null
} catch (_: RuntimeException) {
    false
}
