package io.github.pete_builds.vcrx.update

import java.text.DateFormat
import java.util.Date

/** One short line for the list of settings; null says nothing. */
fun updateSummary(answer: UpdateAnswer): String? = when {
    answer !is UpdateAnswer.Known -> null
    answer.state is UpdateState.Available && answer.state.notify -> "${answer.state.file.version} is ready"
    answer.serverTooNew -> "Your server is newer than this app"
    else -> null
}

/** What the update screen says first. */
fun updateHeadline(answer: UpdateAnswer): String = when (answer) {
    UpdateAnswer.Asking -> "Asking your server"
    is UpdateAnswer.Failed -> answer.message
    is UpdateAnswer.Known -> when (val state = answer.state) {
        UpdateState.ServerCannot -> "Your server is too old to offer app updates. Ask the person who runs it to update it."
        is UpdateState.Available -> "Version ${state.file.version} is ready on your server."
        is UpdateState.Current -> when {
            !state.checksOn -> "Your server has no newer version. It does not look for new versions by itself: the person who runs it can turn that on in Settings, Updates."
            state.lastChecked == 0L -> "Your server has no newer version. It has not looked for one yet."
            else -> "This app is up to date. Your server last looked on ${DateFormat.getDateInstance(DateFormat.LONG).format(Date(state.lastChecked))}."
        }
    }
}

/** What a settings page that has other things on it says: nothing about a version the person put off or skipped. */
fun updateAnnouncement(answer: UpdateAnswer): String? {
    val offer = (answer as? UpdateAnswer.Known)?.state as? UpdateState.Available
    return if (offer?.notify == false) null else updateHeadline(answer)
}

/** Shown when [UpdateAnswer.Known.serverTooNew]. */
const val SERVER_TOO_NEW = "Your server is newer than this app supports, so some things may not work until the app is updated."

/** Shown before Android's page for the permission opens. */
const val PERMISSION_NEEDED = "Android must first let VCRX install apps. Turn it on for VCRX on the next page, come back here and press Install again."

/** Shown when a device has no such page to open. */
const val PERMISSION_BY_HAND = "This device has no page to open for it. In its settings, look for \"Install unknown apps\" or \"Unknown sources\", allow VCRX, and press Install again."

/** What the install is doing, or null while it does nothing. [byHand]: this device has no page for the permission. */
fun stepText(step: InstallStep, byHand: Boolean): String? = when (step) {
    InstallStep.Idle -> null
    InstallStep.NeedsPermission -> if (byHand) PERMISSION_BY_HAND else PERMISSION_NEEDED
    is InstallStep.Downloading -> "Downloading, ${if (step.size > 0) step.received * 100 / step.size else 0}%"
    InstallStep.Preparing -> "Checking the update and passing it to Android"
    InstallStep.Handed -> "Android asks you to confirm. The app closes when the update is installed: open it again. If you see no question, press Cancel and try again."
    is InstallStep.Stopped -> step.message
}

/**
 * Release notes in pieces that each fit on a TV screen, in order. A remote moves
 * from piece to piece, so one taller than the screen could not be read to its end.
 */
fun noteBlocks(notes: String): List<String> {
    val blocks = mutableListOf<String>()
    var block = ""
    for (line in notes.trim().lines()) {
        var rest = line
        do {
            var cut = rest.length
            if (cut > BLOCK_CHARS) {
                cut = rest.lastIndexOf(' ', BLOCK_CHARS).takeIf { it > 0 } ?: BLOCK_CHARS
                if (rest[cut - 1].isHighSurrogate()) cut--
            }
            val piece = rest.substring(0, cut)
            rest = rest.substring(cut).trimStart()
            if (block.isNotEmpty() && (block.length + piece.length >= BLOCK_CHARS || block.count { it == '\n' } + 1 >= BLOCK_LINES)) {
                blocks += block.trim()
                block = ""
            }
            block = if (block.isEmpty()) piece else block + "\n" + piece
        } while (rest.isNotEmpty())
    }
    return (blocks + block.trim()).filter { it.isNotEmpty() }
}

private const val BLOCK_CHARS = 400
private const val BLOCK_LINES = 6
