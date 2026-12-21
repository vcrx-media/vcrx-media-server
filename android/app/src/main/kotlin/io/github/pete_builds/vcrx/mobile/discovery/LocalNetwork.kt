package io.github.pete_builds.vcrx.mobile.discovery

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect

/**
 * Android 17's local network permission, shown to people as "Nearby devices"
 * (#191). Without it every connection to the home network times out, so a
 * server there, a typed home address and the Home network (DLNA) page all ask
 * first, and say so when it is refused rather than "Could not reach". Copied,
 * unchanged but for the package, in the TV app and the phone app.
 */
class LocalNetworkAccess internal constructor(
    /** True on Android 16 and older, and once the permission is given. */
    val allowed: Boolean,
    /** Asks for the permission; calls back at once when it is already given. */
    val ask: () -> Unit,
)

/** Said in place of a connection error when the permission is missing. */
const val NEARBY_DEVICES_NEEDED =
    "VCRX needs the Nearby devices permission to reach a server on your home network. " +
        "Allow it, or turn it on in Settings, Apps, VCRX, Permissions."

/**
 * The permission's state, checked again whenever the app comes back to the
 * front, so turning it on in system settings counts at once. [onResult] hears
 * the answer to each [LocalNetworkAccess.ask].
 */
@Composable
fun rememberLocalNetworkAccess(onResult: (allowed: Boolean) -> Unit = {}): LocalNetworkAccess {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(!ServerDiscovery.needsPermission(context)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = !ServerDiscovery.needsPermission(context)
        onResult(allowed)
    }
    LifecycleResumeEffect(Unit) {
        allowed = !ServerDiscovery.needsPermission(context)
        onPauseOrDispose { }
    }
    return LocalNetworkAccess(allowed) {
        if (!ServerDiscovery.needsPermission(context)) {
            allowed = true
            onResult(true)
        } else {
            runCatching { launcher.launch(ServerDiscovery.LOCAL_NETWORK) }.onFailure { onResult(false) }
        }
    }
}

/** Opens this app's page in system settings, where Nearby devices can be turned on after a refusal. */
fun openAppSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}
