package io.github.pete_builds.vcrx.tv.ui.connect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.tv.discovery.NEARBY_DEVICES_NEEDED
import io.github.pete_builds.vcrx.tv.discovery.LocalNetworkAccess
import io.github.pete_builds.vcrx.tv.discovery.openAppSettings
import io.github.pete_builds.vcrx.tv.discovery.rememberLocalNetworkAccess
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.net.ServerAddress
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.theme.Accent

/**
 * At start, a saved server on the home network needs Android 17's Nearby
 * devices permission before anything can load from it (#191). Asks once;
 * refused, it says why nothing would load, with Try again, Settings and a way
 * on without it, in place of the "Could not reach" each screen would show.
 */
@Composable
fun NearbyDevicesGate(content: @Composable () -> Unit) {
    val graph = LocalContext.current.graph
    val lan = remember { graph.settings.serverUrl?.let(ServerAddress::onHomeNetwork) == true }
    var answered by rememberSaveable { mutableStateOf(false) }
    var goOn by rememberSaveable { mutableStateOf(false) }
    val access = rememberLocalNetworkAccess { answered = true }
    LaunchedEffect(Unit) { if (lan && !access.allowed && !answered) access.ask() }
    when {
        !lan || access.allowed || goOn -> content()
        answered -> Box(Modifier.fillMaxSize().padding(48.dp), contentAlignment = Alignment.Center) {
            val allow = remember { FocusRequester() }
            NearbyDevicesNeeded(access, allow, onContinue = { goOn = true })
            LaunchedEffect(Unit) { runCatching { allow.requestFocus() } }
        }
    }
}

/**
 * Why a home-network screen cannot load, and the ways out: Allow (asks again,
 * or does nothing once Android stops asking), Open settings, and [onContinue]
 * when the caller can go on without it. [allow] takes the Allow button's focus.
 */
@Composable
fun NearbyDevicesNeeded(access: LocalNetworkAccess, allow: FocusRequester, modifier: Modifier = Modifier, onContinue: (() -> Unit)? = null) {
    val context = LocalContext.current
    Column(modifier.width(640.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Allow Nearby devices".uppercase(), style = MaterialTheme.typography.headlineSmall, color = Accent)
        Text(NEARBY_DEVICES_NEEDED, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BrandButton("Allow", onClick = access.ask, primary = true, modifier = Modifier.focusRequester(allow))
            BrandButton("Open settings", onClick = { openAppSettings(context) })
            onContinue?.let { BrandButton("Continue without it", onClick = it) }
        }
    }
}
