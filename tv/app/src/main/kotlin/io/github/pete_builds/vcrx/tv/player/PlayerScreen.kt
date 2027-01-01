package io.github.pete_builds.vcrx.tv.player

import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.ui.components.Artwork
import io.github.pete_builds.vcrx.tv.ui.components.BrandButton
import io.github.pete_builds.vcrx.tv.ui.components.BrandDialog
import io.github.pete_builds.vcrx.tv.ui.components.AppIcons
import io.github.pete_builds.vcrx.tv.ui.components.BrandRow
import io.github.pete_builds.vcrx.tv.ui.components.Label
import io.github.pete_builds.vcrx.tv.ui.components.LoadingCursor
import io.github.pete_builds.vcrx.tv.ui.components.LoadingView
import io.github.pete_builds.vcrx.tv.ui.components.Mark
import io.github.pete_builds.vcrx.tv.ui.components.MessageView
import io.github.pete_builds.vcrx.tv.ui.components.episodeCode
import io.github.pete_builds.vcrx.tv.ui.details.formatTime
import io.github.pete_builds.vcrx.tv.ui.friends.Friends
import io.github.pete_builds.vcrx.tv.ui.theme.Black
import io.github.pete_builds.vcrx.tv.ui.theme.Gray
import io.github.pete_builds.vcrx.tv.ui.theme.White
import io.github.pete_builds.vcrx.tv.ui.theme.Graphite
import io.github.pete_builds.vcrx.tv.ui.theme.Accent

@Composable
fun PlayerScreen(controller: PlaybackController, onExit: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Black)) {
        Video(controller)
        when (val phase = controller.phase) {
            Phase.Starting -> LoadingView(message = "Starting playback")
            is Phase.Refused -> BlackField {
                // The quality chosen in the player's menu may be what was refused.
                val original = controller.settings.originalQuality?.let { "Play in original quality" to it }
                MessageView("Cannot play this here", phase.message, primary = original ?: ("Back" to onExit), secondary = ("Back" to onExit).takeIf { original != null })
            }
            is Phase.Failed -> BlackField {
                MessageView(
                    when {
                        phase.unreachable -> "Server unreachable"
                        phase.busy -> "Server busy"
                        else -> "Playback stopped"
                    },
                    phase.message,
                    primary = "Retry" to controller::retry,
                    secondary = "Back" to onExit,
                )
            }
            is Phase.UpNext -> BlackField { UpNext(phase, controller.friend, onPlay = controller::playNextEpisode, onExit = onExit) }
            is Phase.AskResume -> BlackField {
                MessageView(
                    "Resume?",
                    "You stopped at ${formatTime(phase.positionMs)}.",
                    primary = "Resume ${formatTime(phase.positionMs)}" to { controller.answerResume(true) },
                    secondary = "Start over" to { controller.answerResume(false) },
                )
            }
            Phase.Playing -> if (controller.controls.overlay != Overlay.Hidden) Chrome(controller)
        }
        if (controller.phase == Phase.Playing && (controller.buffering || controller.reloading)) {
            // Keyed on the wait, so a short one shows nothing and each wait starts its own delay.
            androidx.compose.runtime.key(controller.reloading) {
                LoadingCursor(Modifier.align(Alignment.TopStart), description = "Loading")
            }
        }
        if (controller.settings.choices.info && controller.phase == Phase.Playing) {
            InfoPanel({ PlaybackInfo.of(controller.player, controller.streamLabel) }, Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 72.dp))
        }
        if (controller.showsSkipButton) SkipButton(controller)
        // What a subtitle press did, or that subtitles are being prepared; above the controls.
        controller.notice.text?.let { Notice(it) }
        controller.controls.dialog?.let { TrackDialog(controller, it) }
        controller.controls.menu?.let { SettingsMenu(controller.settings, controller.controls, it) }
    }
}

/**
 * The next episode: its picture with the countdown filling a bar under it, its
 * code and title, a little of what happens, then Play now and Back. Everything
 * has its height before the picture and the description arrive, so neither
 * moves a button. Neither is waited for: the countdown runs on its own.
 */
@Composable
private fun UpNext(phase: Phase.UpNext, friend: Friend?, onPlay: () -> Unit, onExit: () -> Unit) {
    val next = phase.next
    val api = LocalContext.current.graph.api
    // The next episode's summary carries no description; its details do.
    val overview by produceState<String?>(null, next.id) {
        value = runCatching { api.itemFrom(friend, next.id).overview }.getOrNull()
    }
    val focus = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().padding(horizontal = 48.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Up next", style = MaterialTheme.typography.headlineSmall, color = White)
        Spacer(Modifier.height(12.dp))
        // The server cuts a frame from the file for an episode with no picture of
        // its own; if even that fails, the tile shows the episode's code.
        Box(Modifier.size(width = PICTURE_WIDTH, height = PICTURE_WIDTH * 9 / 16)) {
            Artwork(next.id, "thumb", true, episodeCode(next).orEmpty(), 780, peerId = friend?.peerId)
        }
        Spacer(Modifier.height(6.dp))
        CountdownBar(phase.secondsLeft, phase.ofSeconds)
        Spacer(Modifier.height(14.dp))
        Column(Modifier.width(560.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                listOfNotNull(episodeCode(next), next.title).joinToString("  "),
                style = MaterialTheme.typography.titleLarge,
                color = White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            friend?.let { Label(Friends.source(it.name, null), style = MaterialTheme.typography.labelLarge, color = Accent) }
            Spacer(Modifier.height(6.dp))
            Text(
                UpNextText.description(overview),
                style = MaterialTheme.typography.bodyMedium,
                color = Gray,
                textAlign = TextAlign.Center,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BrandButton(if (phase.secondsLeft != null) "Play now" else "Play", onPlay, modifier = Modifier.focusRequester(focus), primary = true)
            BrandButton("Back", onExit)
        }
    }
    // Once, so a tick of the countdown never pulls focus off Back.
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

private val PICTURE_WIDTH = 384.dp

/** A thin green bar, as wide as the picture, that fills over the countdown; blank with auto-play off. */
@Composable
private fun CountdownBar(secondsLeft: Int?, ofSeconds: Int?) {
    val filled = remember { Animatable(0f) }
    val target = UpNextText.filled(secondsLeft, ofSeconds)
    // Each second's step is drawn across that second, so the bar is full as the episode starts.
    LaunchedEffect(target) { if (target != null) filled.animateTo(target, tween(1_000, easing = LinearEasing)) }
    Box(Modifier.width(PICTURE_WIDTH).height(4.dp)) {
        if (target != null) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Graphite, RoundedCornerShape(2.dp))
                    .semantics { contentDescription = "Starts in $secondsLeft seconds" },
            ) {
                Box(Modifier.fillMaxWidth(filled.value).fillMaxHeight().background(Accent, RoundedCornerShape(2.dp)))
            }
        }
    }
}

/** Text never sits on video without a solid black field behind it. */
@Composable
private fun BlackField(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Black)) { content() }
}

@OptIn(UnstableApi::class)
@Composable
private fun Video(controller: PlaybackController) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            PlayerView(context).apply {
                useController = false
                isFocusable = false
                // No spinner: the loading cursor shows instead (PlayerScreen).
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                setKeepContentOnPlayerReset(true)
                setShutterBackgroundColor(Black.toArgb())
                // Settings > Subtitles > Style, or the TV's own caption settings by default.
                subtitleView?.let { CaptionStyles.apply(it, controller.captionStyle) }
                player = controller.player
            }
        },
        update = {
            it.resizeMode = resizeMode(controller.settings.choices.picture)
            keepSubtitlesOnScreen(it, zoomed = controller.settings.choices.picture == PictureMode.Zoom)
        },
    )
    // A converted stream carries no subtitles; the controller times the cues to the file
    // and they are drawn here, in the same style.
    if (controller.streamLabel != null) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> SubtitleView(context).apply { CaptionStyles.apply(this, controller.captionStyle) } },
            update = { it.setCues(controller.subtitles.cues) },
        )
    }
}

@OptIn(UnstableApi::class)
private fun resizeMode(picture: PictureMode): Int = when (picture) {
    PictureMode.Fit -> AspectRatioFrameLayout.RESIZE_MODE_FIT
    PictureMode.Stretch -> AspectRatioFrameLayout.RESIZE_MODE_FILL
    PictureMode.Zoom -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
}

/**
 * The player's view draws the file's subtitles inside the picture's frame. Zoomed, that
 * frame is larger than the screen and its bottom lines are cut off, so they move out of it.
 */
@OptIn(UnstableApi::class)
internal fun keepSubtitlesOnScreen(view: PlayerView, zoomed: Boolean) {
    val subtitles = view.subtitleView ?: return
    val frame = if (zoomed) view else view.findViewById<ViewGroup>(androidx.media3.ui.R.id.exo_content_frame)
    if (subtitles.parent === frame) return
    (subtitles.parent as ViewGroup).removeView(subtitles)
    frame.addView(subtitles)
}

@Composable
private fun Notice(text: String) {
    Box(Modifier.fillMaxSize().padding(top = 72.dp, end = 48.dp), contentAlignment = Alignment.TopEnd) {
        Label(
            text,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.background(Black, RoundedCornerShape(6.dp)).padding(horizontal = 18.dp, vertical = 10.dp),
        )
    }
}

/**
 * The on-screen chrome: solid black bars only, never a gradient over the picture.
 * Info mode is the bottom bar alone; controls mode adds the title and buttons.
 */
@Composable
private fun Chrome(controller: PlaybackController) {
    Column(Modifier.fillMaxSize()) {
        if (controller.controls.overlay == Overlay.Controls) {
            Row(
                Modifier.fillMaxWidth().background(Black).padding(horizontal = 40.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // The title gives way to the clock, and only to it.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Mark(height = 22.dp)
                    Text(
                        controller.title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    controller.friend?.let { Label(Friends.source(it.name, null), style = MaterialTheme.typography.labelLarge, color = Accent) }
                    // Which kind of stream this is, as the web player's pill says it.
                    controller.streamLabel?.let { Label(it, style = MaterialTheme.typography.labelLarge, color = Accent) }
                }
                EndsAt(controller, controller.settings.choices.speed)
            }
        }
        Spacer(Modifier.weight(1f))
        BottomBar(controller, controller.controls, controller.skipBackMs, controller.skipForwardMs, status = { status(controller) })
    }
}

/** The progress line with its times and, in controls mode, the buttons. */
@Composable
internal fun BottomBar(film: PlaybackRemote, bars: ControlsOverlay, skipBackMs: Long, skipForwardMs: Long, status: () -> String) {
    val controls = bars.overlay == Overlay.Controls
    val playFocus = remember { FocusRequester() }
    val subtitlesFocus = remember { FocusRequester() }
    Column(
        Modifier.fillMaxWidth().background(Black).padding(vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Clock(film, bars, status)
        if (controls) {
            ControlButtons(
                playing = film.isPlaying,
                subtitlesOn = film.subtitlesOn,
                skipBackMs = skipBackMs,
                skipForwardMs = skipForwardMs,
                playFocus = playFocus,
                subtitlesFocus = subtitlesFocus,
                onPlayPause = film::togglePlayPause,
                onSubtitles = film::toggleSubtitles,
                onSkip = film::skip,
                onTracks = { bars.dialog = it },
                onSettings = { bars.openMenu(MenuPage.Main) },
            )
        }
    }
    if (controls) {
        LaunchedEffect(Unit) {
            runCatching { (if (bars.focus == ControlsFocus.Subtitles) subtitlesFocus else playFocus).requestFocus() }
        }
    }
}

/** From the side of the screen to the progress bar and the first button. */
private val CONTROLS_EDGE = 48.dp

/**
 * The buttons under the progress bar. The row scrolls sideways if they outgrow the
 * screen, and what scrolls is cut at the row's own edge, so the row is as wide as the
 * screen and the margin is inside it: a focused button grows and has a ring, and the
 * first and the last one need that room.
 */
@Composable
internal fun ControlButtons(
    playing: Boolean,
    subtitlesOn: Boolean,
    skipBackMs: Long,
    skipForwardMs: Long,
    playFocus: FocusRequester,
    subtitlesFocus: FocusRequester,
    onPlayPause: () -> Unit,
    onSubtitles: () -> Unit,
    onSkip: (Long) -> Unit,
    onTracks: (TrackKind) -> Unit,
    onSettings: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = CONTROLS_EDGE),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BrandButton(
            if (playing) "Pause" else "Play",
            onClick = onPlayPause,
            icon = if (playing) AppIcons.Pause else Icons.Filled.PlayArrow,
            primary = true,
            modifier = Modifier.focusRequester(playFocus),
        )
        // Beside Play, where Down lands: one press turns subtitles on or
        // off; the next button picks the track.
        BrandButton(
            if (subtitlesOn) "Subtitles on" else "Subtitles off",
            onClick = onSubtitles,
            icon = AppIcons.Subtitles,
            modifier = Modifier.focusRequester(subtitlesFocus),
        )
        BrandButton("Subtitle track", onClick = { onTracks(TrackKind.Subtitles) })
        BrandButton("Back ${seconds(skipBackMs)}", onClick = { onSkip(-skipBackMs) }, icon = AppIcons.Rewind)
        BrandButton("Forward ${seconds(skipForwardMs)}", onClick = { onSkip(skipForwardMs) }, icon = AppIcons.Forward)
        BrandButton("Audio", onClick = { onTracks(TrackKind.Audio) }, icon = AppIcons.Audio)
        BrandButton("Settings", onClick = onSettings, icon = Icons.Filled.Settings)
    }
}

/** All of the bar that reads the clock, which moves twice a second: only this is drawn again then. */
@Composable
private fun Clock(film: PlaybackRemote, bars: ControlsOverlay, status: () -> String) {
    val target = bars.scrubTargetMs
    val shown = target ?: film.positionMs
    Progress(film.positionMs, target, film.durationMs, Modifier.padding(horizontal = CONTROLS_EDGE))
    Row(Modifier.fillMaxWidth().padding(horizontal = CONTROLS_EDGE), horizontalArrangement = Arrangement.SpaceBetween) {
        Label(formatTime(shown), style = MaterialTheme.typography.labelLarge)
        Label(if (target != null) seekStatus(target - film.positionMs) else status(), style = MaterialTheme.typography.labelLarge)
        Label(if (film.durationMs > 0) formatTime(film.durationMs) else "", style = MaterialTheme.typography.labelLarge)
    }
}

private fun seconds(ms: Long): String = if (ms % 60_000 == 0L) "${ms / 60_000}m" else "${ms / 1000}s"

private fun seekStatus(byMs: Long): String = (if (byMs >= 0) "Forward " else "Back ") + formatTime(kotlin.math.abs(byMs))

private fun status(controller: PlaybackController): String = when {
    controller.reloading -> "Loading"
    // Not the player's own value: a pause while the film waits for data changes nothing else here.
    controller.paused -> "Paused"
    // A converted stream says so whenever the bar is up; direct play shows nothing here.
    else -> controller.streamLabel.orEmpty()
}

/** Accent fill on a graphite track, and a green scrubber at the playhead or seek target. */
@Composable
private fun Progress(positionMs: Long, targetMs: Long?, durationMs: Long, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().height(22.dp)) {
        val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val head = if (durationMs > 0) ((targetMs ?: positionMs).toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth()
                .height(6.dp)
                .background(Graphite, RoundedCornerShape(3.dp)),
        ) {
            Box(Modifier.fillMaxWidth(fraction).height(6.dp).background(Accent, RoundedCornerShape(3.dp)))
        }
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = (maxWidth - 18.dp) * head)
                .size(18.dp)
                .background(Accent, CircleShape),
        )
    }
}

@Composable
private fun TrackDialog(controller: PlaybackController, kind: TrackKind) {
    val focus = remember { FocusRequester() }
    BrandDialog(
        if (kind == TrackKind.Audio) "Audio" else "Subtitles",
        onDismiss = {
            controller.controls.dialog = null
            controller.controls.touch()
        },
    ) {
        TrackRows(controller, controller.controls, kind, focus, pictureUnavailable = { controller.subtitles.pictureUnavailable })
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/** What the track dialog lists; [focus] goes to the chosen track. */
@Composable
internal fun TrackRows(film: PlaybackRemote, bars: ControlsOverlay, kind: TrackKind, focus: FocusRequester, pictureUnavailable: () -> Boolean) {
    val options = remember(kind) { film.trackOptions(kind) }
    val focusIndex = options.indexOfFirst { it.selected }.coerceAtLeast(0)
    if (options.isEmpty() || (kind == TrackKind.Subtitles && options.size == 1)) {
        Label("No tracks in this file", style = MaterialTheme.typography.labelMedium)
    }
    if (kind == TrackKind.Subtitles && pictureUnavailable()) {
        // A converted stream has picture subtitles only drawn in by a server that can.
        Label("Picture subtitles (PGS, VobSub) need direct play", style = MaterialTheme.typography.labelMedium)
    }
    options.forEachIndexed { index, option ->
        BrandRow(
            onClick = {
                if (option.supported) {
                    option.apply()
                    bars.dialog = null
                    bars.touch()
                }
            },
            selected = option.selected,
            modifier = if (index == focusIndex) Modifier.focusRequester(focus) else Modifier,
        ) {
            Column {
                Label(option.label)
                if (!option.supported) Label("Not supported on this device", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
