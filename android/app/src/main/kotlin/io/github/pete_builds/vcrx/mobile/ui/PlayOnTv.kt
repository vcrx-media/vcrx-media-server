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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun say(context: Context, message: String?) = Toast.makeText(context, message.orEmpty(), Toast.LENGTH_LONG).show()

/** Runs one thing at a time, and says why it failed. */
class OneAtATime(private val say: (String?) -> Unit) {
    var busy by mutableStateOf(false)
        private set

    /** Does nothing while the one before is under way. */
    fun start(scope: CoroutineScope, run: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                run()
            } catch (e: ApiException) {
                say(e.message)
            }
        }.invokeOnCompletion { busy = false } // also when the scope had ended before it began
    }
}

/**
 * Sends titles to a paired TV, asking which when several are on. It works in
 * [scope], which must live as long as what plays here does, not as long as the
 * button: a TV that starts after its button has gone still stops the film here.
 */
class SendToTv(private val controller: RemoteController, private val scope: CoroutineScope, private val say: (String?) -> Unit) {
    private val sending = OneAtATime(say)

    /** One is on its way. */
    val busy: Boolean get() = sending.busy

    /** The TVs to choose from, while the viewer is asked. */
    var choices by mutableStateOf<List<RemoteDevice>>(emptyList())
        private set
    private var chosen: suspend (RemoteDevice) -> Unit = {}

    /**
     * [onPlaying] runs once the title plays on the TV: only then may this phone stop.
     * [alone]: a pick for kids or several people, after which nothing starts by itself.
     */
    fun send(itemId: Long, alone: Boolean, positionMs: () -> Long?, onPlaying: () -> Unit) {
        val play: suspend (RemoteDevice) -> Unit = { tv ->
            say("Starting on ${tv.name}")
            controller.open(tv.id, itemId, alone, positionMs)
            say("Playing on ${tv.name}")
            onPlaying()
        }
        sending.start(scope) {
            val all = controller.refresh()
            val ready = all.filter { RemoteType.OPEN in it.can }
            when {
                all.isEmpty() -> say("No TV is paired with this phone. Open Phone remote to pair one.")
                ready.isEmpty() -> say("No paired TV is on. Open VCRX on the TV.")
                ready.size == 1 -> play(ready.single())
                else -> {
                    chosen = play
                    choices = ready
                }
            }
        }
    }

    fun choose(tv: RemoteDevice) {
        choices = emptyList()
        sending.start(scope) { chosen(tv) }
    }

    fun dismiss() {
        choices = emptyList()
    }
}

/** For a page where nothing plays, so nothing is left to stop when the page has gone. */
@Composable
fun rememberSendToTv(): SendToTv {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return remember { SendToTv(RemoteController(context.graph.api), scope) { say(context, it) } }
}

/**
 * The button for [sender]. [button] gets what a press does, or null while one is
 * on its way. Without [positionMs] the TV resumes where its own profile left the
 * title.
 */
@Composable
fun PlayOnTv(sender: SendToTv, itemId: Long, alone: Boolean, positionMs: () -> Long? = { null }, onPlaying: () -> Unit = {}, button: @Composable (press: (() -> Unit)?) -> Unit) {
    button(if (sender.busy) null else ({ sender.send(itemId, alone, positionMs, onPlaying) }))
    val choices = sender.choices
    if (choices.isNotEmpty()) {
        ChooseDialog("Play on", choices.map { "${it.name}, ${it.profile}" }, onDismiss = sender::dismiss) { sender.choose(choices[it]) }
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
