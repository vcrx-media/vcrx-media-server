package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.pete_builds.vcrx.mobile.BuildConfig
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.update.AndroidInstaller
import io.github.pete_builds.vcrx.update.InstallStep
import io.github.pete_builds.vcrx.update.LeaveUpdates
import io.github.pete_builds.vcrx.update.PERMISSION_BY_HAND
import io.github.pete_builds.vcrx.update.RECOVERY
import io.github.pete_builds.vcrx.update.SERVER_TOO_NEW
import io.github.pete_builds.vcrx.update.UpdateAnswer
import io.github.pete_builds.vcrx.update.UpdateState
import io.github.pete_builds.vcrx.update.stepText
import io.github.pete_builds.vcrx.update.updateHeadline

/** App updates in Settings: what the server has, its notes as plain text, and Install, Remind me later and Skip. */
@Composable
fun UpdateSection() {
    val context = LocalContext.current
    val updater = context.graph.updater
    val answer by updater.answer.collectAsState()
    val step by updater.step.collectAsState()
    var byHand by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { updater.look() }
    LeaveUpdates(updater)

    val known = answer as? UpdateAnswer.Known
    val offer = known?.state as? UpdateState.Available
    val busy = step is InstallStep.Downloading || step == InstallStep.Handed
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("App updates", style = SectionTitle)
        Text("This app is ${BuildConfig.VERSION_NAME}. ${updateHeadline(answer)}")
        if (known?.serverTooNew == true) Text(SERVER_TOO_NEW)
        if (known?.failed == true) Text(RECOVERY, color = Brand.Muted)
        if (offer == null) {
            QuietButton("Look again", onClick = updater::look, enabled = answer != UpdateAnswer.Asking)
            return@Column
        }
        if (offer.file.notes.isNotBlank()) {
            Text("What is new", style = MaterialTheme.typography.titleSmall)
            Text(offer.file.notes, color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
        }
        BrandButton("Install ${offer.file.version}", onClick = { updater.install(offer.file) }, enabled = !busy)
        stepText(step)?.let { Text(if (byHand) PERMISSION_BY_HAND else it) }
        if (step == InstallStep.NeedsPermission && !byHand) {
            QuietButton("Open Android's page", onClick = { byHand = !AndroidInstaller.openPermission(context) })
        }
        if (offer.notify) {
            QuietButton("Remind me later", onClick = updater::later, enabled = !busy)
            QuietButton("Skip this version", onClick = { updater.skip(offer.file) }, enabled = !busy)
        }
    }
}
