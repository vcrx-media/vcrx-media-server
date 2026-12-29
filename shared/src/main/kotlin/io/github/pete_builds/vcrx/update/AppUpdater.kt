package io.github.pete_builds.vcrx.update

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.AppFile
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.appUpdate
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The parts of Android an update needs ([AndroidInstaller]). */
interface Installer {
    /** This app, as it is installed. */
    fun running(): PackageFacts

    /** The app in [file], or null when Android cannot read it. It blocks. */
    fun read(file: File): PackageFacts?

    /** Whether the person lets this app ask to install apps. */
    fun allowed(): Boolean

    /** Whether anything plays on this device now. Installing ends this app, and its sound with it. */
    fun playing(): Boolean

    /** Starts a session for a file of [size] bytes. Whoever asks for it closes it ([handOver]). */
    fun open(size: Long): InstallSession
}

/** Where [UpdateChoices] are kept on the device. */
interface UpdateMemory {
    var choices: UpdateChoices
}

/** What an install is doing, apart from what is on offer. */
sealed interface InstallStep {
    data object Idle : InstallStep

    /** Android wants the person to allow this app to install apps first. */
    data object NeedsPermission : InstallStep
    data class Downloading(val received: Long, val size: Long) : InstallStep

    /** The file is being checked and copied for Android. */
    data object Preparing : InstallStep

    /** Android's question is open, or it is installing. */
    data object Handed : InstallStep
    data class Stopped(val message: String) : InstallStep

    /** An install is under way, so nothing else may start. */
    val busy: Boolean get() = this is Downloading || this == Preparing || this == Handed

    /** The screens offer Cancel: Android may never answer, neither before its question nor after it. */
    val canCancel: Boolean get() = this == Preparing || this == Handed
}

/** What the server said, for the update screen. */
sealed interface UpdateAnswer {
    data object Asking : UpdateAnswer
    data class Failed(val message: String) : UpdateAnswer

    /** [failed]: the last install did not go through. [serverTooNew]: see [serverTooNew]. */
    data class Known(val state: UpdateState, val failed: Boolean, val serverTooNew: Boolean) : UpdateAnswer
}

/**
 * Asks this app's own server for a newer version and, only when the person
 * presses Install, downloads it, checks it and hands it to Android's
 * installer. It never starts by itself and never while something plays.
 * Main thread only.
 */
class AppUpdater(
    private val api: ServerApi,
    /** "tv" or "phone". */
    private val platform: String,
    private val version: String,
    private val installer: Installer,
    private val memory: UpdateMemory,
    private val download: UpdateDownload,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val answers = MutableStateFlow<UpdateAnswer>(UpdateAnswer.Asking)
    val answer: StateFlow<UpdateAnswer> = answers.asStateFlow()

    private val steps = MutableStateFlow<InstallStep>(InstallStep.Idle)
    val step: StateFlow<InstallStep> = steps.asStateFlow()

    private var asking: Job? = null

    /** The server that [answer] is from. */
    private var askedServer: String? = null
    private var installing: Job? = null
    private var serverApi = 0

    /** Asks the server, when a screen that shows updates opens. */
    fun look() {
        val server = api.server
        if (server != askedServer) {
            // Another server: what the last one offered, or is still being asked, is not this one's.
            asking?.cancel()
            asking = null
            askedServer = server
            answers.value = UpdateAnswer.Asking
        }
        if (asking?.isActive == true) return
        asking = scope.launch {
            answers.value = try {
                val update = api.appUpdate(platform)
                if (api.server != server) return@launch look()
                serverApi = update?.apiVersion ?: 0
                val choices = memory.choices
                UpdateAnswer.Known(updateState(update, version, choices, now()), updateFailed(choices, version), serverTooNew(serverApi))
            } catch (e: ApiException) {
                UpdateAnswer.Failed(e.message.orEmpty())
            }
        }
    }

    /** "Remind me later". */
    fun later() = choose { it.copy(remindAt = now() + REMIND_AFTER_MS) }

    /** "Skip this version". */
    fun skip(file: AppFile) = choose { it.copy(skipped = file.version) }

    private fun choose(change: (UpdateChoices) -> UpdateChoices) {
        memory.choices = change(memory.choices)
        look()
    }

    /** The person pressed Install. */
    fun install(file: AppFile) {
        // One that was cancelled still has its file to delete.
        if (installing?.isCompleted == false) return
        // The offer on the screen is another server's.
        if (api.server != askedServer) return look()
        if (!installer.allowed()) {
            steps.value = InstallStep.NeedsPermission
            return
        }
        installing = scope.launch {
            steps.value = try {
                run(file)?.let { InstallStep.Stopped(it) } ?: InstallStep.Idle
            } catch (e: UpdateRefused) {
                InstallStep.Stopped(e.why.message)
            } catch (e: ApiException) {
                InstallStep.Stopped(e.message.orEmpty())
            } catch (e: CancellationException) {
                // Progress from the download's own thread may have come after left() said Idle.
                steps.value = InstallStep.Idle
                throw e
            } finally {
                download.clear()
            }
        }
    }

    private suspend fun run(file: AppFile): String? {
        if (installer.playing()) return PLAYING
        steps.value = InstallStep.Downloading(0, file.size)
        val apk = download.fetch(file) { steps.value = InstallStep.Downloading(it, file.size) }
        steps.value = InstallStep.Preparing
        withContext(Dispatchers.IO) { refusal(installer.running(), installer.read(apk), serverApi) }?.let { throw UpdateRefused(it) }
        // Music may have started on another device's request while it downloaded.
        if (installer.playing()) return PLAYING
        memory.choices = memory.choices.copy(tried = file.version)
        return handOver(installer, apk) { steps.value = InstallStep.Handed }
    }

    /**
     * The person left the update screen, for good ([gone]) or for another
     * screen on top of it. A download or a copy ends, so Android's question never
     * opens over what they went to. Android's own question also covers the screen,
     * so one that is open ends only when the screen is gone.
     */
    fun left(gone: Boolean) {
        if (gone || (steps.value.busy && steps.value != InstallStep.Handed)) cancel()
    }

    /** Ends an install, for an Android that does not answer, or a question that was lost. */
    fun cancel() {
        installing?.cancel()
        steps.value = InstallStep.Idle
    }

    private companion object {
        const val PLAYING = "Something is playing on this device. Stop it, then install the update."
    }
}
