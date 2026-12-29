package io.github.pete_builds.vcrx.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import io.github.pete_builds.vcrx.tv.BuildConfig
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.update.AndroidInstaller
import io.github.pete_builds.vcrx.update.InstallStep
import io.github.pete_builds.vcrx.update.LeaveUpdates
import io.github.pete_builds.vcrx.update.RECOVERY
import io.github.pete_builds.vcrx.update.SERVER_TOO_NEW
import io.github.pete_builds.vcrx.update.UpdateAnswer
import io.github.pete_builds.vcrx.update.UpdateState
import io.github.pete_builds.vcrx.update.noteBlocks
import io.github.pete_builds.vcrx.update.stepText
import io.github.pete_builds.vcrx.update.updateHeadline

/** App updates: what the server has, its notes as plain text, and Install, Remind me later and Skip. */
@Composable
internal fun UpdateSettings() {
    val context = LocalContext.current
    val updater = context.graph.updater
    val answer by updater.answer.collectAsState()
    val step by updater.step.collectAsState()
    var byHand by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { updater.look() }
    LeaveUpdates(updater)

    val known = answer as? UpdateAnswer.Known
    val file = (known?.state as? UpdateState.Available)?.file
    SettingsPageFrame("App updates") { first ->
        item(key = "state") { FactRow("This app is ${BuildConfig.VERSION_NAME}", updateHeadline(answer), first) }
        if (known?.serverTooNew == true) item(key = "server") { FactRow("Your server", SERVER_TOO_NEW) }
        if (known?.failed == true) item(key = "failed") { FactRow("The last update", RECOVERY) }
        if (file != null) {
            item(key = "install") {
                SettingRow("Install ${file.version}", null, "Downloads it from your server. Android asks before it installs.", onClick = { updater.install(file) }, enabled = !step.busy)
            }
            stepText(step, byHand)?.let { text -> item(key = "step") { FactRow("Update", text) } }
            if (step == InstallStep.Handed) item(key = "cancel") { SettingRow("Cancel", null, "Ends this update. Nothing is installed.", onClick = updater::cancel) }
            if (step == InstallStep.NeedsPermission && !byHand) {
                item(key = "permission") {
                    SettingRow("Open Android's page", null, "Allow VCRX to install apps.", onClick = { byHand = !AndroidInstaller.openPermission(context) })
                }
            }
            if ((known.state as UpdateState.Available).notify) {
                item(key = "later") { SettingRow("Remind me later", null, "Says nothing about it for a week.", onClick = updater::later, enabled = !step.busy) }
                item(key = "skip") { SettingRow("Skip this version", null, "Says nothing until there is a newer one.", onClick = { updater.skip(file) }, enabled = !step.busy) }
            }
            noteBlocks(file.notes).forEachIndexed { i, block ->
                item(key = "notes$i") { FactRow(if (i == 0) "What is new" else "What is new, continued", block) }
            }
        } else {
            item(key = "again") { SettingRow("Look again", null, "Asks your server.", onClick = updater::look) }
        }
    }
}
