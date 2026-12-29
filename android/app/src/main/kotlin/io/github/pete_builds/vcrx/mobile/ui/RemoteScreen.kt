package io.github.pete_builds.vcrx.mobile.ui

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.pete_builds.vcrx.mobile.R
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.mobile.player.VideoPlayerActivity
import io.github.pete_builds.vcrx.mobile.player.VolumeSteps
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.remotePair
import io.github.pete_builds.vcrx.net.remoteUnpair
import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteDevice
import io.github.pete_builds.vcrx.remote.RemotePlayback
import io.github.pete_builds.vcrx.remote.RemotePress
import io.github.pete_builds.vcrx.remote.RemoteTrack
import io.github.pete_builds.vcrx.remote.RemoteType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * This phone as the remote of the TVs it is paired with. The server decides what
 * a TV takes from this profile ([RemoteDevice.can]); the screen only draws it.
 */
@Composable
fun RemoteScreen() {
    val context = LocalContext.current
    val graph = context.graph
    val scope = rememberCoroutineScope()
    val controller = remember { RemoteController(graph.api) }
    val devices by controller.devices.collectAsState()
    val live by controller.live.collectAsState()
    val online by graph.online.collectAsState()
    var picked by rememberSaveable { mutableLongStateOf(0L) }
    var removing by remember { mutableStateOf<RemoteDevice?>(null) }

    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) { owner.repeatOnLifecycle(Lifecycle.State.STARTED) { controller.run() } }
    LaunchedEffect(online) { if (online) controller.retryNow() }

    val tv = tvToControl(devices, picked)
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!live) Text("Connecting to the server", color = Brand.Muted)
        if (devices.size > 1) Tvs(devices, tv) { picked = it }
        // A server that stops says every TV is off, and then nobody can know.
        if (tv != null && (live || tv.online)) Controls(controller, tv, devices, onMoved = { picked = it })
        if (devices.isNotEmpty()) {
            Text("Paired TVs", style = SectionTitle)
            devices.forEach { d ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(d.name)
                        Text(listOfNotNull(d.profile, if (d.online) "On" else "Off".takeIf { live }).joinToString(" · "), color = Brand.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    QuietButton("Remove", onClick = { removing = d })
                }
            }
        }
        PairForm {
            picked = it
            scope.launch { scroll.animateScrollTo(0) }
        }
    }
    removing?.let { d ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove ${d.name}?") },
            text = { Text("This phone stops controlling it. To control it again, pair again.") },
            confirmButton = {
                BrandButton("Remove", onClick = {
                    removing = null
                    scope.launch { orSay(context) { graph.api.remoteUnpair(d.id) } }
                })
            },
            dismissButton = { QuietButton("Cancel", onClick = { removing = null }) },
        )
    }
}

/**
 * The TV on the remote: the one [picked], else the first one shown, for as long as
 * its pairing lasts. Another TV that starts to play must not take over the remote.
 */
@Composable
internal fun tvToControl(devices: List<RemoteDevice>, picked: Long): RemoteDevice? {
    var shown by rememberSaveable { mutableLongStateOf(0L) }
    val tv = devices.firstOrNull { it.id == picked } ?: devices.firstOrNull { it.id == shown }
        ?: devices.firstOrNull { it.playback != null } ?: devices.firstOrNull { it.online } ?: devices.firstOrNull()
    LaunchedEffect(tv?.id) { if (tv != null) shown = tv.id }
    return tv
}

/** A scope that ends when the viewer leaves the page, by Home too. A composition's own scope lives on then. */
@Composable
internal fun whileInFront(): () -> CoroutineScope {
    val scope = remember { arrayOf(CoroutineScope(Job().apply { cancel() })) }
    LifecycleResumeEffect(Unit) {
        scope[0] = CoroutineScope(Dispatchers.Main + SupervisorJob())
        onPauseOrDispose { scope[0].cancel() }
    }
    return { scope[0] }
}

private suspend fun orSay(context: android.content.Context, run: suspend () -> Unit) {
    try {
        run()
    } catch (e: ApiException) {
        say(context, e.message)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Tvs(devices: List<RemoteDevice>, tv: RemoteDevice?, onPick: (Long) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        devices.forEach { d ->
            if (d.id == tv?.id) BrandButton(d.name, onClick = { onPick(d.id) }, maxLines = 1) else QuietButton(d.name, onClick = { onPick(d.id) }, maxLines = 1)
        }
    }
}

@Composable
private fun PairForm(onPaired: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Giving up the focus closes the keyboard, which would cover the controls.
    val focus = LocalFocusManager.current
    var code by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val pair = {
        if (code.isNotBlank() && !busy) {
            busy = true
            error = null
            scope.launch {
                try {
                    val tv = context.graph.api.remotePair(code.trim())
                    code = ""
                    focus.clearFocus()
                    onPaired(tv.id)
                    say(context, "Paired with ${tv.name}")
                } catch (e: ApiException) {
                    error = e.message
                } finally {
                    busy = false
                }
            }
        }
    }
    Text("Pair a TV", style = SectionTitle)
    Text("On the TV, open VCRX, then Settings, then Phone remote. Type the code it shows.", color = Brand.Muted)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            code,
            { code = it.take(12).uppercase() },
            placeholder = { Text("BCDF-GHJK") },
            singleLine = true,
            isError = error != null,
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { pair() },
            modifier = Modifier.weight(1f),
        )
        BrandButton("Pair", onClick = pair, enabled = !busy)
    }
    error?.let { Text(it, color = Brand.Error) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(controller: RemoteController, tv: RemoteDevice, devices: List<RemoteDevice>, onMoved: (Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val page = whileInFront()
    val send = { command: RemoteCommand ->
        scope.launch { orSay(context) { controller.send(tv.id, command) } }
        Unit
    }
    val playback = tv.playback
    NowOnTv(tv, playback)
    if (playback != null) {
        val act = { command: RemoteCommand -> send(command.copy(playbackId = playback.id)) }
        Scrubber(controller, playback, RemoteType.SEEK in tv.can) { act(RemoteCommand(RemoteType.SEEK, positionMs = it)) }
        Transport(tv, playback, act)
        // A list opened for one episode closes when another starts.
        key(playback.id) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playback.skip.isNotEmpty() && RemoteType.SKIP in tv.can) {
                    BrandButton(if (playback.skip == "intro") "Skip Intro" else "Skip Credits", onClick = { act(RemoteCommand(RemoteType.SKIP)) })
                }
                if (playback.audio.size > 1 && RemoteType.AUDIO in tv.can) {
                    TrackButton("Audio", playback.audio, null) { act(RemoteCommand(RemoteType.AUDIO, trackId = it)) }
                }
                if (playback.subtitles.isNotEmpty() && RemoteType.SUBTITLE in tv.can) {
                    TrackButton("Subtitles", playback.subtitles, "Off") { act(RemoteCommand(RemoteType.SUBTITLE, trackId = it)) }
                }
                if (tv.movable) MoveButton(tv, playback, devices, page, onMoved)
            }
        }
    }
    Volume(controller, tv, send)
    if (RemoteType.KEY in tv.can) Pad { send(RemoteCommand(RemoteType.KEY, key = it)) }
    if (RemoteType.TEXT in tv.can) SearchOnTv { send(RemoteCommand(RemoteType.TEXT, text = it)) }
}

@Composable
private fun NowOnTv(tv: RemoteDevice, playback: RemotePlayback?) {
    val api = LocalContext.current.graph.api
    val item = playback?.item
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (item != null) {
            val wide = item.kind == "episode" && item.hasThumb
            val art = when {
                wide -> api.artworkUrl(item.id, "thumb", 480)
                item.kind == "episode" -> item.showId?.let { api.artworkUrl(it, "poster", 320) }
                item.hasPoster -> api.artworkUrl(item.id, "poster", 320)
                else -> null
            }
            Art(art, Modifier.width(if (wide) 160.dp else 96.dp).aspectRatio(if (wide) 16f / 9f else 2f / 3f).clip(RoundedCornerShape(6.dp)))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                when {
                    !tv.online -> "${tv.name} is off"
                    playback == null -> "Nothing is playing"
                    else -> item?.title ?: "Something is playing"
                },
                style = MaterialTheme.typography.headlineSmall,
            )
            val note = when {
                !tv.online -> "Open VCRX on the TV to control it."
                item != null -> subtitleOf(item)
                else -> "On ${tv.name}, as ${tv.profile}"
            }
            note?.let { Text(it, color = Brand.Muted) }
        }
    }
}

@Composable
private fun Scrubber(controller: RemoteController, playback: RemotePlayback, enabled: Boolean, onSeek: (Long) -> Unit) {
    val duration = playback.durationMs?.takeIf { it > 0 } ?: return
    if (playback.positionMs == null) return
    val drag = remember { SliderDrag() }
    // Where the thumb was let go, shown until the TV says where it is.
    var asked by remember(playback.positionAt) { mutableStateOf<Long?>(null) }
    var at by remember { mutableLongStateOf(controller.positionOf(playback) ?: 0L) }
    LaunchedEffect(playback) {
        while (true) {
            at = controller.positionOf(playback) ?: 0L
            delay(TICK_MS)
        }
    }
    val shown = drag.at(playback.id)?.let { (it * duration).toLong() } ?: asked ?: at
    Column {
        BrandSlider(
            value = (shown.toFloat() / duration).coerceIn(0f, 1f),
            onChange = { drag.move(playback.id, it) },
            onDone = {
                drag.end(playback.id)?.let {
                    val to = (it * duration).toLong()
                    asked = to
                    onSeek(to)
                }
            },
            enabled = enabled,
            modifier = Modifier.takes(drag, playback.id),
        )
        Row {
            Text(formatTime(shown), color = Brand.Muted)
            Spacer(Modifier.weight(1f))
            Text(formatTime(duration), color = Brand.Muted)
        }
    }
}

@Composable
private fun BrandSlider(value: Float, onChange: (Float) -> Unit, onDone: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) = Slider(
    value = value,
    onValueChange = onChange,
    onValueChangeFinished = onDone,
    enabled = enabled,
    modifier = modifier,
    colors = SliderDefaults.colors(thumbColor = Brand.Green, activeTrackColor = Brand.Green),
)

@Composable
private fun Transport(tv: RemoteDevice, playback: RemotePlayback, act: (RemoteCommand) -> Unit) {
    val paused = playback.state == "paused"
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        PressButton(painterResource(R.drawable.ic_stop), "Stop", RemoteType.STOP in tv.can) { act(RemoteCommand(RemoteType.STOP)) }
        val jumps = RemoteType.SEEK_BY in tv.can
        PressButton(painterResource(R.drawable.ic_replay), "Back 10 seconds", jumps) { act(RemoteCommand(RemoteType.SEEK_BY, offsetMs = -10_000)) }
        val main = if (paused) RemoteType.PLAY else RemoteType.PAUSE
        PressButton(
            painterResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause),
            if (paused) "Play" else "Pause",
            main in tv.can,
            Modifier.size(72.dp).clip(CircleShape).background(Brand.Tint),
        ) { act(RemoteCommand(main)) }
        PressButton(painterResource(R.drawable.ic_forward), "Forward 30 seconds", jumps) { act(RemoteCommand(RemoteType.SEEK_BY, offsetMs = 30_000)) }
        PressButton(painterResource(R.drawable.ic_skip_next), "Next episode", RemoteType.NEXT in tv.can) { act(RemoteCommand(RemoteType.NEXT)) }
    }
}

@Composable
private fun PressButton(icon: Painter, label: String, enabled: Boolean, modifier: Modifier = Modifier.size(56.dp), onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier) { Icon(icon, label, Modifier.size(32.dp)) }
}

@Composable
private fun TrackButton(label: String, tracks: List<RemoteTrack>, off: String?, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    QuietButton(label, onClick = { open = true })
    if (!open) return
    val none = tracks.none { it.selected }
    val options = listOfNotNull(off?.let { RemoteTrack("", it, none) }) + tracks
    ChooseDialog(label, options.map { if (it.selected) "${it.label} (on now)" else it.label }, onDismiss = { open = false }) { i ->
        open = false
        onPick(options[i].id)
    }
}

@Composable
private fun MoveButton(tv: RemoteDevice, playback: RemotePlayback, devices: List<RemoteDevice>, page: () -> CoroutineScope, onMoved: (Long) -> Unit) {
    val context = LocalContext.current
    val move = context.graph.moveFromTv
    var open by remember { mutableStateOf(false) }
    QuietButton("Move to…", onClick = { open = true }, enabled = !move.busy)
    if (!open) return
    val others = devices.filter { it.id != tv.id && RemoteType.OPEN in it.can }
    ChooseDialog("Move to", listOf("This phone") + others.map { "${it.name}, ${it.profile}" }, onDismiss = { open = false }) { i ->
        open = false
        val to = others.getOrNull(i - 1)
        if (to != null) {
            move.toTv(tv, playback.id, to) { onMoved(to.id) }
        } else {
            move.toPhone(page(), tv, playback.id) { now, at -> now.item?.let { VideoPlayerActivity.playFromTv(context, it, at, tv.id, now.id, now.justThis) } }
        }
    }
}

/** The TV's volume, and the phone's volume keys for it while this is on screen. */
@Composable
private fun Volume(controller: RemoteController, tv: RemoteDevice, send: (RemoteCommand) -> Unit) {
    val volume = tv.volume?.takeIf { RemoteType.VOLUME in tv.can } ?: return
    val context = LocalContext.current
    val steps = remember(tv.id) { VolumeSteps() }
    // Only the newest level matters: a held key does not queue up presses.
    val levels = remember(tv.id) { Channel<RemotePress>(Channel.CONFLATED) }
    LaunchedEffect(tv.id) { for (press in levels) orSay(context) { controller.send(tv.id, press) } }
    val set = { command: RemoteCommand -> levels.trySend(controller.pressed(command)); Unit }
    val reported by rememberUpdatedState(volume)
    val activity = LocalActivity.current as? MainActivity
    DisposableEffect(activity, tv.id) {
        val keys = { up: Boolean -> steps.press(up, reported, SystemClock.elapsedRealtime())?.let(set); Unit }
        activity?.volumeKeys = keys
        onDispose { if (activity?.volumeKeys === keys) activity.volumeKeys = null }
    }
    var drag by remember(tv.id) { mutableFloatStateOf(-1f) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        PressButton(painterResource(R.drawable.ic_volume), if (volume.muted) "Unmute" else "Mute", true) {
            send(RemoteCommand(RemoteType.VOLUME, muted = !volume.muted))
        }
        BrandSlider(
            value = if (drag >= 0) drag else volume.level / 100f,
            onChange = { drag = it },
            onDone = {
                if (drag >= 0) set(steps.slide((drag * 100).toInt(), volume, SystemClock.elapsedRealtime()))
                drag = -1f
            },
            enabled = true,
            modifier = Modifier.weight(1f),
        )
        Text(if (volume.muted) "Muted" else "${volume.level}", Modifier.padding(start = 12.dp).widthIn(min = 48.dp), color = Brand.Muted, maxLines = 1)
    }
}

@Composable
private fun Pad(key: (String) -> Unit) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        PressButton(rememberVectorPainter(Icons.Filled.KeyboardArrowUp), "Up", true, PAD) { key("up") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            PressButton(rememberVectorPainter(Icons.AutoMirrored.Filled.KeyboardArrowLeft), "Left", true, PAD) { key("left") }
            BrandButton("OK", onClick = { key("select") }, modifier = PAD)
            PressButton(rememberVectorPainter(Icons.AutoMirrored.Filled.KeyboardArrowRight), "Right", true, PAD) { key("right") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            PressButton(rememberVectorPainter(Icons.AutoMirrored.Filled.ArrowBack), "Back", true, PAD) { key("back") }
            PressButton(rememberVectorPainter(Icons.Filled.KeyboardArrowDown), "Down", true, PAD) { key("down") }
            PressButton(rememberVectorPainter(Icons.Filled.Home), "Home", true, PAD) { key("home") }
        }
    }
}

@Composable
private fun SearchOnTv(onSend: (String) -> Unit) {
    var words by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    val go = {
        if (words.isNotBlank()) {
            onSend(words.trim())
            focus.clearFocus()
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            words,
            { words = it.take(200) },
            placeholder = { Text("Search on the TV") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions { go() },
            modifier = Modifier.weight(1f),
        )
        BrandButton("Send", onClick = go)
    }
}

private val PAD = Modifier.size(80.dp)
private const val TICK_MS = 500L
