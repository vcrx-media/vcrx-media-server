package io.github.pete_builds.vcrx.mobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.pete_builds.vcrx.mobile.discovery.LocalNetworkAccess
import io.github.pete_builds.vcrx.mobile.discovery.NEARBY_DEVICES_NEEDED
import io.github.pete_builds.vcrx.mobile.discovery.openAppSettings
import io.github.pete_builds.vcrx.mobile.discovery.rememberLocalNetworkAccess
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.mobile.net.ServerAddress

/**
 * Android 17's Nearby devices permission in front of [content] (#191). With
 * [needed] false (a server on the internet or over Tailscale, say) or the
 * permission given, [content] shows at once. Otherwise it asks once; refused,
 * it says why nothing would load, with Allow and Open settings, and
 * [onContinue] as a way on without it when the caller has one.
 */
@Composable
fun NearbyDevicesGate(needed: Boolean, onContinue: (() -> Unit)? = null, content: @Composable () -> Unit) {
    var answered by rememberSaveable { mutableStateOf(false) }
    val access = rememberLocalNetworkAccess { answered = true }
    LaunchedEffect(Unit) { if (needed && !access.allowed && !answered) access.ask() }
    when {
        !needed || access.allowed -> content()
        answered -> NearbyDevicesNeeded(access, onContinue)
    }
}

/** At start: a saved server on the home network, asked for before anything loads from it. Continue opens the app anyway (Downloads need no server). */
@Composable
fun NearbyDevicesAtStart(content: @Composable () -> Unit) {
    val graph = LocalContext.current.graph
    val lan = remember { graph.settings.serverUrl?.let(ServerAddress::onHomeNetwork) == true }
    var goOn by rememberSaveable { mutableStateOf(false) }
    NearbyDevicesGate(needed = lan && !goOn, onContinue = { goOn = true }, content = content)
}

@Composable
private fun NearbyDevicesNeeded(access: LocalNetworkAccess, onContinue: (() -> Unit)?) {
    val context = LocalContext.current
    Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Allow Nearby devices", style = MaterialTheme.typography.headlineSmall)
            Text(NEARBY_DEVICES_NEEDED, style = MaterialTheme.typography.bodyLarge)
            Button(onClick = access.ask, modifier = Modifier.fillMaxWidth()) { Text("Allow") }
            OutlinedButton(onClick = { openAppSettings(context) }, modifier = Modifier.fillMaxWidth()) { Text("Open settings") }
            onContinue?.let { TextButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Continue without it") } }
        }
    }
}
