package io.github.pete_builds.vcrx.update

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.LifecycleStartEffect

/** Tells [updater] when the update screen it is on is covered or closed. A phone that is turned round does neither. */
@Composable
fun LeaveUpdates(updater: AppUpdater) {
    val activity = LocalActivity.current
    fun turning() = activity?.isChangingConfigurations == true
    LifecycleStartEffect(updater) {
        onStopOrDispose { if (!turning()) updater.left(gone = false) }
    }
    DisposableEffect(updater) {
        onDispose { if (!turning()) updater.left(gone = true) }
    }
}
