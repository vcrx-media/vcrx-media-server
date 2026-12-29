package io.github.pete_builds.vcrx.mobile.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteDevice
import io.github.pete_builds.vcrx.remote.RemoteType
import kotlinx.coroutines.launch

internal fun say(context: Context, message: String?) = Toast.makeText(context, message.orEmpty(), Toast.LENGTH_LONG).show()

/**
 * Sends a title to a paired TV, asking which when several are on. [button] gets
 * what a press does, or null while one is on its way. [onPlaying] runs once the
 * title plays there: only then may this phone stop. Without [positionMs] the TV
 * resumes where its own profile left the title.
 */
@Composable
fun PlayOnTv(itemId: Long, positionMs: () -> Long? = { null }, onPlaying: () -> Unit = {}, button: @Composable (press: (() -> Unit)?) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { RemoteController(context.graph.api) }
    var busy by remember { mutableStateOf(false) }
    var choices by remember { mutableStateOf<List<RemoteDevice>>(emptyList()) }

    fun work(run: suspend () -> Unit) {
        busy = true
        scope.launch {
            try {
                run()
            } catch (e: ApiException) {
                say(context, e.message)
            } finally {
                busy = false
            }
        }
    }

    suspend fun play(tv: RemoteDevice) {
        say(context, "Starting on ${tv.name}")
        controller.open(tv.id, itemId, positionMs())
        say(context, "Playing on ${tv.name}")
        onPlaying()
    }

    button(
        if (busy) {
            null
        } else {
            {
                work {
                    val all = controller.refresh()
                    val ready = all.filter { RemoteType.OPEN in it.can }
                    when {
                        all.isEmpty() -> say(context, "No TV is paired with this phone. Open Phone remote to pair one.")
                        ready.isEmpty() -> say(context, "No paired TV is on. Open VCRX on the TV.")
                        ready.size == 1 -> play(ready.single())
                        else -> choices = ready
                    }
                }
            }
        },
    )
    if (choices.isNotEmpty()) {
        ChooseDialog("Play on", choices.map { "${it.name}, ${it.profile}" }, onDismiss = { choices = emptyList() }) { i ->
            val tv = choices[i]
            choices = emptyList()
            work { play(tv) }
        }
    }
}

/** A short list to pick one from, by its place. */
@Composable
internal fun ChooseDialog(title: String, options: List<String>, onDismiss: () -> Unit, onPick: (Int) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                options.forEachIndexed { i, option ->
                    Text(
                        option,
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { onPick(i) }.padding(vertical = 14.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        },
        confirmButton = { QuietButton("Cancel", onClick = onDismiss) },
    )
}
