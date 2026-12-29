package io.github.pete_builds.vcrx.mobile.cast

import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import io.github.pete_builds.vcrx.discovery.rememberFound
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.mobile.ui.BrandButton
import io.github.pete_builds.vcrx.mobile.ui.QuietButton
import io.github.pete_builds.vcrx.mobile.ui.VcrxTheme
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** [CastCheck] on a screen: pick a device and a title, start, read the answer. */
class CastCheckActivity : ComponentActivity() {
    private val lines = mutableStateListOf<String>()
    private var running by mutableStateOf(false)
    private var answer by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { VcrxTheme { Surface(Modifier.fillMaxSize()) { Screen() } } }
    }

    @Composable
    private fun Screen() {
        val devices = rememberFound(FoundCastDevices)
        var titles by remember { mutableStateOf(emptyList<Item>()) }
        var problem by remember { mutableStateOf<String?>(null) }
        var device by remember { mutableStateOf<FoundCastDevice?>(null) }
        var title by remember { mutableStateOf<Item?>(null) }
        LaunchedEffect(Unit) {
            try {
                titles = graph.api.home().flatMap { it.items }.filter { it.kind == "movie" || it.kind == "episode" }.distinctBy { it.id }.take(12)
            } catch (e: ApiException) {
                problem = "Open VCRX and sign in first. ${e.message}"
            }
        }
        Column(Modifier.safeDrawingPadding().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Cast check", style = MaterialTheme.typography.titleLarge)
            Text("This puts a title on the TV for about ten seconds and stops it. Ask the people in the room first.")
            problem?.let { Text(it) }
            Text("1. The device: ${device?.let { "${it.name}, model \"${it.model}\"" } ?: "none picked"}", style = MaterialTheme.typography.titleSmall)
            if (devices.isEmpty()) Text("Looking for Cast devices on this Wi-Fi.")
            for (d in devices) QuietButton("${d.name}, model \"${d.model}\"", onClick = { device = d }, enabled = !running)
            Text("2. The title: ${title?.title ?: "none picked"}", style = MaterialTheme.typography.titleSmall)
            for (t in titles) QuietButton(listOfNotNull(t.showTitle, t.title).joinToString(": "), onClick = { title = t }, enabled = !running)
            val d = device
            val t = title
            BrandButton("Start the check", onClick = { if (d != null && t != null) check(d, t) }, enabled = !running && d != null && t != null)
            SelectionContainer {
                Column {
                    answer?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
                    for (l in lines) Text(l, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    private fun check(device: FoundCastDevice, title: Item) {
        running = true
        answer = null
        lines.clear()
        val app = graph
        lifecycleScope.launch {
            var start: CastStart? = null
            try {
                answer = CastCheck(
                    connect = { trace -> CastConnection.open(device, trace, SystemClock::elapsedRealtime) },
                    media = { CastStart.of(app.api, CastStart.serverFor(app.settings.serverUrl), title, device.model).also { start = it }.media },
                    say = { line -> runOnUiThread { lines += line } },
                ).run().text
            } finally {
                withContext(NonCancellable) { start?.let { CastStart.end(app.api, it.session) } }
                running = false
            }
        }
    }
}
