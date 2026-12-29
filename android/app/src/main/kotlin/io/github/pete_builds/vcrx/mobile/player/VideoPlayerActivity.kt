package io.github.pete_builds.vcrx.mobile.player

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import io.github.pete_builds.vcrx.mobile.AppGraph
import io.github.pete_builds.vcrx.mobile.R
import io.github.pete_builds.vcrx.dlna.DlnaMediaSourceFactory
import io.github.pete_builds.vcrx.dlna.DlnaUri
import io.github.pete_builds.vcrx.mobile.graph
import io.github.pete_builds.vcrx.mobile.ui.PlayOnTv
import io.github.pete_builds.vcrx.mobile.ui.SendToTv
import io.github.pete_builds.vcrx.mobile.ui.say
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.PlaybackRequest
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.SubtitleAnswer
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.player.BurnSwitch
import io.github.pete_builds.vcrx.mobile.offline.DownloadKeys
import io.github.pete_builds.vcrx.mobile.offline.OfflineProgress
import io.github.pete_builds.vcrx.mobile.offline.OfflineProgressQueue
import io.github.pete_builds.vcrx.mobile.ui.HOME_NETWORK_UNCONFIRMED
import io.github.pete_builds.vcrx.mobile.ui.Brand
import io.github.pete_builds.vcrx.mobile.ui.BrandButton
import io.github.pete_builds.vcrx.mobile.ui.QuietButton
import io.github.pete_builds.vcrx.mobile.ui.VcrxTheme
import io.github.pete_builds.vcrx.mobile.ui.formatTime
import io.github.pete_builds.vcrx.player.PlaybackReporter
import io.github.pete_builds.vcrx.player.SeekSteps
import io.github.pete_builds.vcrx.player.SkipAction
import io.github.pete_builds.vcrx.player.SkipMarkers
import io.github.pete_builds.vcrx.player.StreamKinds
import io.github.pete_builds.vcrx.player.StreamTimeline
import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteController
import io.github.pete_builds.vcrx.remote.RemoteType
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full screen video: a title streamed through a playback session (the file
 * itself when this phone decodes it, else the server's converted stream), a
 * downloaded title from the phone, or an IPTV channel. Picture in picture when
 * the viewer leaves while it plays. Progress goes to the server as playback
 * events; a downloaded title's progress goes through the offline queue.
 */
@OptIn(UnstableApi::class)
class VideoPlayerActivity : ComponentActivity() {
    private lateinit var app: AppGraph
    private lateinit var player: ExoPlayer

    private var mode = MODE_ITEM
    private var session: PlaybackSession? = null
    private var timeline: StreamTimeline? = null

    /** Where a stream that is opening or seeking is headed: the place until it is there. */
    private var pendingMs: Long? = null

    /** Changes of the picture subtitle drawn in by the server, for the title on screen. */
    private var burn: BurnSwitch<PlaybackSession>? = null

    /** Not the controls': they are taken away while a TV is still starting, and the film here must then stop all the same. */
    private val sendToTv by lazy { SendToTv(RemoteController(app.api), lifecycleScope) { say(applicationContext, it) } }

    /** The text track to show (null: none) once a session without a drawn subtitle arrives. */
    private var textAfterSwitch: SubtitleSource? = null
    private var reporter: PlaybackReporter? = null
    private var liveRun: Pair<Long, String>? = null
    private var offlineKey: String? = null
    private var ticker: Job? = null
    private val autoSkipped = mutableSetOf<String>()

    private var title by mutableStateOf("")
    private var error by mutableStateOf<String?>(null)

    /** Try again in the error dialog, when asking once more can help. */
    private var retry by mutableStateOf<(() -> Unit)?>(null)
    private var loading by mutableStateOf(true)
    private var playing by mutableStateOf(false)
    private var positionMs by mutableStateOf(0L)
    private var durationMs by mutableStateOf(0L)
    private var controls by mutableStateOf(true)
    private var pip by mutableStateOf(false)
    private var skip by mutableStateOf<SkipAction?>(null)
    private var label by mutableStateOf<String?>(null)
    private var cue by mutableStateOf<String?>(null)
    private var cues: List<Cue> = emptyList()
    private var subtitleChoice by mutableStateOf<SubtitleSource?>(null)
    private var pickingSubtitles by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = graph
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        player = ExoPlayer.Builder(this)
            // A file from a media server on the home network plays as a single file through the DLNA client only.
            .setMediaSourceFactory(DlnaMediaSourceFactory(DefaultMediaSourceFactory(app.downloads.dataSourceFactory), app.dlnaHttp))
            .setHandleAudioBecomingNoisy(true)
            // Takes audio focus, so music playing in the background pauses for the film.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .build()
        // Subtitles are the server's WebVTT, drawn by this screen in file time, so the
        // file's own text tracks stay off and nothing shows twice.
        // A home network file has no server subtitles, so its own default or forced
        // track shows, drawn by the player's view.
        mode = intent.getStringExtra(EXTRA_MODE) ?: MODE_ITEM
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, mode != MODE_DLNA).build()
        player.addListener(listener)
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        setContent { VcrxTheme { Screen() } }
        start()
    }

    private fun start() {
        lifecycleScope.launch {
            try {
                when (mode) {
                    MODE_LIVE -> startLive(intent.getLongExtra(EXTRA_CHANNEL, 0))
                    MODE_DOWNLOAD -> startDownload(intent.getStringExtra(EXTRA_KEY).orEmpty())
                    MODE_DLNA -> startDlna(intent.getStringExtra(EXTRA_URL).orEmpty(), intent.getStringExtra(EXTRA_MIME))
                    else -> startItem(
                        intent.getLongExtra(EXTRA_ITEM, 0),
                        intent.getLongExtra(EXTRA_VERSION, 0).takeIf { it > 0 },
                        intent.getBooleanExtra(EXTRA_FROM_START, false),
                        intent.getLongExtra(EXTRA_POSITION, -1).takeIf { it >= 0 },
                    )
                }
            } catch (e: ApiException) {
                // A pick made while the title was opening must not play it behind the dialog.
                burn?.close()
                error = when {
                    e is ApiException.Http && (e.status == 403 || e.status == 422) -> e.message
                    else -> e.message
                }
            } finally {
                loading = false
            }
        }
        ticker = lifecycleScope.launch {
            var beat = 0L
            while (isActive) {
                delay(TICK_MS)
                tick()
                beat += TICK_MS
                val every = session?.heartbeatIntervalMs ?: 10_000
                if (beat >= every) {
                    beat = 0
                    reporter?.onHeartbeat(pos(), dur(), player.isPlaying)
                    if (mode == MODE_DOWNLOAD) recordOffline(ended = false)
                }
            }
        }
    }

    private suspend fun startItem(itemId: Long, versionId: Long?, fromStart: Boolean, atMs: Long?) {
        // A downloaded copy wins: it starts at once and costs no bandwidth.
        val key = versionId?.let { DownloadKeys.version(it) }
        if (key != null && PhonePlaybackPolicy.source(app.downloads.isDownloaded(key), app.online.value) == PlaySource.Local) {
            return startDownload(key, fromStart)
        }
        val s = app.api.startPlayback(
            PlaybackRequest(itemId = itemId, versionId = versionId, startPositionMs = if (fromStart) 0 else atMs, capabilities = app.capabilities),
        )
        if (!StreamKinds.isPlayable(s)) {
            error = "This server sent a stream this app cannot play."
            return
        }
        burn = burnSwitch(itemId)
        // Set before anything is asked: the title starts playing, and a pick made meanwhile reads this.
        player.playWhenReady = true
        val kept = present(s, atMs ?: PhonePlaybackPolicy.startMs(fromStart, s.resumePositionMs, s.version.durationMs))
        // A default or forced subtitle in the viewer's language starts on, as on the TV,
        // unless another session took this one's place.
        if (kept) s.webVttSubtitles.firstOrNull { it.isForced }?.let { chooseSubtitle(it) }
    }

    /**
     * Puts [s] on screen at [startAt]. Whether it plays is the player's own value
     * when the stream is set, so Play or Pause tapped meanwhile counts. False when
     * another session replaced it while its stream was asked for.
     */
    private suspend fun present(s: PlaybackSession, startAt: Long): Boolean {
        session = s
        label = StreamKinds.label(s)
        val converted = StreamKinds.isConverted(s)
        val t = StreamTimeline(converted, s.version.durationMs, { player.currentPosition }, { player.duration.takeIf { it != C.TIME_UNSET } })
        timeline = t
        reporter = PlaybackReporter { e -> app.events.send(s.sessionId, e) }
        if (converted) {
            pendingMs = startAt
            val seek = t.beginSeek()
            val answer = try {
                app.api.convertedStart(StreamKinds.seekPath(s), startAt)
            } catch (e: ApiException) {
                // The failure of a load that was replaced says nothing about what took over.
                if (timeline === t && t.isCurrent(seek)) throw e
                return timeline === t
            }
            // A seek or another session made while this was asked for has taken over.
            if (timeline !== t || !t.land(seek, answer.startMs)) return timeline === t
            pendingMs = null
            setStream(answer.url, 0, player.playWhenReady)
        } else {
            pendingMs = null
            setStream(s.stream.url, startAt, player.playWhenReady)
        }
        return true
    }

    private fun burnSwitch(itemId: Long) = BurnSwitch<PlaybackSession>(
        // Not the activity's scope: a session asked for is stopped even after Back.
        scope = app.appScope,
        alive = { checkNotStopped() },
        request = { trackId ->
            val current = checkNotNull(session)
            app.api.startPlayback(
                PlaybackRequest(
                    itemId = itemId,
                    versionId = current.version.id,
                    startPositionMs = pos(),
                    // This screen draws no picture subtitles, so the server is told so and draws them in.
                    capabilities = if (trackId == null) app.capabilities else app.capabilities.copy(subtitleCodecs = emptyList()),
                    subtitleTrackId = trackId,
                ),
            )
        },
        burnedIn = { it.burnedSubtitleId },
        playable = { StreamKinds.isPlayable(it) },
        discard = { stopUnplayed(it) },
        adopt = ::switchTo,
        refused = ::switchRefused,
    )

    /** Throws when the server has stopped the session on screen, so nothing replaces it. */
    private suspend fun checkNotStopped() {
        val current = session ?: return
        if (isDestroyed) return
        val type = if (player.playWhenReady) "progress" else "pause"
        try {
            app.api.postEvent(current.sessionId, PlaybackEvent(type = type, positionMs = pos(), durationMs = dur()))
        } catch (e: ApiException) {
            if (e is ApiException.Http && e.code == "session_terminated") throw e
        }
    }

    /** Stops a session that nothing will play, before the next one is asked for: it holds a conversion slot. */
    private suspend fun stopUnplayed(made: PlaybackSession) {
        val stop = PlaybackEvent(type = "stop", positionMs = made.resumePositionMs, durationMs = made.version.durationMs)
        try {
            app.api.postEvent(made.sessionId, stop)
        } catch (e: ApiException) {
            app.events.send(made.sessionId, stop)
        }
    }

    /** Puts [next] on screen at the place the viewer is now, and stops the old session. */
    private fun switchTo(next: PlaybackSession) {
        val at = pos()
        reporter?.stop(at, dur())
        reporter = null
        timeline?.cancelSeeks()
        player.stop()
        player.clearMediaItems()
        val text = textAfterSwitch?.let { picked -> next.webVttSubtitles.firstOrNull { it.trackId == picked.trackId } }
        chooseSubtitle(if (next.burnedSubtitleId == null) text else null)
        lifecycleScope.launch {
            try {
                present(next, at)
            } catch (e: ApiException) {
                streamFailed(e.message.orEmpty(), stopped = e is ApiException.Http && e.code == "session_terminated")
            }
        }
    }

    private fun switchRefused(why: ApiException?, dead: Boolean) {
        if (isDestroyed) return
        val message = why?.message ?: PICTURE_SUBTITLES_REFUSED
        if (!dead) {
            toast(message)
            return
        }
        // Or the old stream plays on from its buffer behind the dialog.
        player.stop()
        // A seek still being answered must not set a new stream behind it.
        timeline?.cancelSeeks()
        error = message
    }

    /**
     * The stream on screen failed. A drawn-in subtitle that never played gives way
     * to playing without it, and returns true; anything else is shown.
     */
    private fun streamFailed(message: String, stopped: Boolean = false): Boolean {
        if (stopped) burn?.close()
        if (burn?.failed() == true) {
            player.stop()
            toast(PICTURE_SUBTITLES_REFUSED)
            return true
        }
        // A pick still waiting must not bring a failed playback back.
        burn?.close()
        error = message
        return false
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun setStream(path: String, startMs: Long, play: Boolean = true) {
        val url = app.api.absoluteUrl(path) ?: throw ApiException.BadResponse("No server is configured.")
        player.setMediaItem(MediaItem.fromUri(url), startMs)
        player.prepare()
        player.playWhenReady = play
    }

    private suspend fun startDownload(key: String, fromStart: Boolean = false) {
        val entry = app.downloads.find(key)?.takeIf { it.done } ?: run {
            error = "This download is not on this device."
            return
        }
        offlineKey = key
        mode = MODE_DOWNLOAD
        title = entry.meta.title
        label = "Downloaded"
        val path = DownloadKeys.pathFor(key) ?: return
        val url = app.api.absoluteUrl(path) ?: "http://offline.invalid$path"
        val start = PhonePlaybackPolicy.startMs(fromStart, app.offline.resumeFor(entry.meta.itemId, entry.meta.resumeMs), entry.meta.durationMs)
        timeline = StreamTimeline(false, entry.meta.durationMs, { player.currentPosition }, { player.duration.takeIf { it != C.TIME_UNSET } })
        player.setMediaItem(MediaItem.Builder().setUri(Uri.parse(url)).setCustomCacheKey(key).build(), start)
        player.prepare()
        player.play()
    }

    /**
     * A video from another media server on the home network, straight from it:
     * no VCRX session, so nothing is reported and no place is saved, and it
     * seeks by byte ranges where that server allows them.
     */
    private suspend fun startDlna(url: String, mimeType: String?) {
        // Asked again here: a cap or another profile since the list showed, or a screen
        // restored after the app was closed, when nothing is known yet.
        val allowed = app.confirmHomeNetwork()
        if (allowed != true) {
            if (allowed == null) {
                retry = {
                    lifecycleScope.launch {
                        loading = true
                        try {
                            startDlna(url, mimeType)
                        } finally {
                            loading = false
                        }
                    }
                }
                error = HOME_NETWORK_UNCONFIRMED
            } else {
                error = "Home network is not available to this profile right now."
            }
            return
        }
        val marked = DlnaUri.wrap(url, mimeType) ?: run {
            error = "This file is not on the home network."
            return
        }
        label = "Home network"
        player.setMediaItem(MediaItem.Builder().setUri(marked).apply { mimeType?.let { setMimeType(it) } }.build())
        player.prepare()
        player.play()
    }

    private suspend fun startLive(channelId: Long) {
        val watch = app.api.liveWatch(channelId)
        liveRun = channelId to watch.run
        label = "IPTV"
        val url = app.api.absoluteUrl(watch.playlist) ?: return
        player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
        player.prepare()
        player.play()
    }

    private fun pos(): Long = pendingMs ?: timeline?.positionMs() ?: player.currentPosition.coerceAtLeast(0)

    private fun dur(): Long? = timeline?.durationMs() ?: player.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    private fun tick() {
        positionMs = pos()
        durationMs = dur() ?: 0
        playing = player.isPlaying
        cue = if (cues.isEmpty()) null else WebVtt.at(cues, positionMs)
        val s = session
        skip = if (s == null) null else SkipMarkers.actionAt(s.markers, positionMs, durationMs, hasNext = false, mode = s.skipMarkers)
        skip?.let { a -> if (a.auto && autoSkipped.add(a.kind)) seekTo(a.targetMs) }
    }

    private fun seekTo(targetMs: Long) {
        val from = pos()
        val t = timeline
        val s = session
        if (t != null && t.converted && s != null) {
            val seek = t.beginSeek()
            val target = t.seekTarget(targetMs)
            pendingMs = target
            lifecycleScope.launch {
                try {
                    val answer = app.api.convertedStart(StreamKinds.seekPath(s), target)
                    if (timeline === t && t.land(seek, answer.startMs)) {
                        pendingMs = null
                        setStream(answer.url, 0)
                    }
                } catch (e: ApiException) {
                    if (timeline === t && t.isCurrent(seek)) streamFailed(e.message.orEmpty(), stopped = e is ApiException.Http && e.code == "session_terminated")
                }
            }
        } else {
            player.seekTo(SeekSteps.clamp(targetMs, dur()))
        }
        reporter?.onSeek(from, targetMs, dur())
    }

    /** The version's picture subtitle tracks, when the server can draw them into the picture. */
    private fun pictureTracks(): List<Track> =
        session?.takeIf { it.subtitleBurn }?.version?.subtitleTracks?.filter { it.isImageBased }.orEmpty()

    /** The viewer picked from the list: a text track, or null for Off. */
    private fun pickText(source: SubtitleSource?) {
        val switch = burn
        if (switch != null && (switch.shown != null || switch.asking)) {
            textAfterSwitch = source
            val drawn = switch.shown != null
            switch.pick(null)
            // With a subtitle drawn in, the text track waits for the session without it.
            if (drawn) return
        }
        chooseSubtitle(source)
    }

    /** Asks for the picture track [trackId] to be drawn in. */
    private fun pickPicture(trackId: Long) {
        val switch = burn ?: return
        if (switch.selected == trackId) return
        textAfterSwitch = null
        toast("Loading picture subtitles")
        switch.pick(trackId)
    }

    private fun chooseSubtitle(source: SubtitleSource?) {
        subtitleChoice = source
        cues = emptyList()
        source ?: return
        lifecycleScope.launch {
            val started = System.currentTimeMillis()
            while (isActive && subtitleChoice == source) {
                val answer = try {
                    app.api.subtitle(source.url)
                } catch (e: ApiException) {
                    error = "Subtitles: ${e.message}"
                    return@launch
                }
                when (answer) {
                    is SubtitleAnswer.Ready -> {
                        cues = WebVtt.parse(String(answer.bytes, Charsets.UTF_8))
                        return@launch
                    }
                    is SubtitleAnswer.Preparing -> {
                        if (System.currentTimeMillis() - started > SUBTITLE_GIVE_UP_MS) return@launch
                        delay((answer.retryAfterSeconds ?: 5).coerceIn(2, 15) * 1000L)
                    }
                }
            }
        }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            playing = isPlaying
            if (isPlaying) stopTheTv()
            if (isPlaying) reporter?.onPlaying(pos(), dur()) else if (!player.playWhenReady) reporter?.onPaused(pos(), dur())
            if (!isPlaying && mode == MODE_DOWNLOAD) recordOffline(ended = false)
            updatePipParams()
        }

        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_BUFFERING -> reporter?.onBuffering(pos(), dur())
                Player.STATE_READY -> burn?.played()
                Player.STATE_ENDED -> {
                    if (mode == MODE_DOWNLOAD) recordOffline(ended = true)
                    val t = timeline
                    if (t == null || !t.endedEarly()) {
                        burn?.close()
                        reporter?.stop(dur() ?: pos(), dur())
                        finish()
                    } else if (burn?.loading == true) {
                        streamFailed("The converted stream stopped before the end.")
                    }
                }
                else -> Unit
            }
        }

        override fun onPlayerError(e: PlaybackException) {
            if (!streamFailed("Playback failed (${e.errorCodeName}).")) reporter?.onError(e.errorCodeName, pos(), dur())
        }
    }

    /** A title moved here from a TV plays now, so the TV stops. Leaving before that leaves the TV playing. */
    private fun stopTheTv() {
        val playbackId = intent.getStringExtra(EXTRA_TV_PLAYBACK) ?: return
        intent.removeExtra(EXTRA_TV_PLAYBACK)
        val tv = intent.getLongExtra(EXTRA_TV, 0)
        app.appScope.launch {
            try {
                // The time is asked for first: a slow answer to that must not make the stop too old to send.
                RemoteController(app.api).apply { refresh() }.send(tv, RemoteCommand(RemoteType.STOP, playbackId = playbackId))
            } catch (e: ApiException) {
                // It ended there by itself, or the TV has gone: nothing left to stop.
                val over = e is ApiException.Http && (e.code == "playback_ended" || e.code == "tv_offline")
                if (!over) say(applicationContext, "The TV could not be stopped. It may still be playing.")
            }
        }
    }

    private fun recordOffline(ended: Boolean) {
        val key = offlineKey ?: return
        val meta = app.downloads.find(key)?.meta ?: return
        val p = pos()
        val d = dur() ?: meta.durationMs
        app.offline.record(
            OfflineProgress(
                itemId = meta.itemId,
                versionId = meta.versionId,
                positionMs = p,
                durationMs = d,
                played = ended || OfflineProgressQueue.isPlayed(p, d),
                recordedAt = System.currentTimeMillis(),
            ),
        )
    }

    private fun pipParams(): PictureInPictureParams = PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .apply { if (Build.VERSION.SDK_INT >= 31) setAutoEnterEnabled(PhonePlaybackPolicy.enterPip(player.isPlaying, isVideo = true)) }
        .build()

    private fun updatePipParams() {
        runCatching { setPictureInPictureParams(pipParams()) }
    }

    private fun enterPip() {
        if (PhonePlaybackPolicy.enterPip(player.isPlaying, isVideo = true)) runCatching { enterPictureInPictureMode(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < 31) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        pip = isInPictureInPictureMode
    }

    override fun onStop() {
        super.onStop()
        // Closing the picture in picture window, or leaving without it, ends playback.
        if (!isInPictureInPictureMode) finish()
    }

    override fun onDestroy() {
        ticker?.cancel()
        if (mode == MODE_DOWNLOAD) {
            recordOffline(ended = false)
            if (app.online.value) app.appScope.launch { app.offline.sync(app.api, app.capabilities) }
        }
        burn?.close()
        reporter?.stop(pos(), dur())
        liveRun?.let { (channel, run) -> app.appScope.launch { runCatching { app.api.liveLeave(channel, run) } } }
        timeline?.cancelSeeks()
        player.removeListener(listener)
        player.release()
        super.onDestroy()
    }

    @Composable
    private fun Screen() {
        val interaction = remember { MutableInteractionSource() }
        Box(Modifier.fillMaxSize().background(Color.Black).clickable(interactionSource = interaction, indication = null) { controls = !controls }) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        player = this@VideoPlayerActivity.player
                        setShutterBackgroundColor(android.graphics.Color.BLACK)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            cue?.let {
                Text(
                    it,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                    style = if (pip) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleMedium,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = if (controls && !pip) 96.dp else 24.dp, start = 32.dp, end = 32.dp)
                        .background(Color(0xAA000000)).padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            if (loading) CircularProgressIndicator(color = Brand.Green, modifier = Modifier.align(Alignment.Center))
            if (!pip && controls) Controls()
            if (!pip) {
                skip?.let { a ->
                    BrandButton(a.label, onClick = { seekTo(a.targetMs) }, modifier = Modifier.align(Alignment.BottomEnd).safeDrawingPadding().padding(end = 24.dp, bottom = 96.dp))
                }
            }
            error?.let { message ->
                AlertDialog(
                    onDismissRequest = { finish() },
                    title = { Text("Cannot play") },
                    text = { Text(message) },
                    confirmButton = {
                        retry?.let { again ->
                            BrandButton("Try again", onClick = {
                                retry = null
                                error = null
                                again()
                            })
                        } ?: BrandButton("Close", onClick = { finish() })
                    },
                    dismissButton = { if (retry != null) QuietButton("Close", onClick = { finish() }) },
                )
            }
            if (pickingSubtitles) SubtitlePicker()
        }
    }

    @Composable
    private fun Controls() {
        val live = mode == MODE_LIVE
        Box(Modifier.fillMaxSize().background(Color(0x66000000)).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { finish() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
                Column(Modifier.weight(1f)) {
                    Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    label?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Brand.Muted) }
                }
                if (session?.webVttSubtitles?.isNotEmpty() == true || pictureTracks().isNotEmpty()) {
                    IconButton(onClick = { pickingSubtitles = true }) { Icon(painterResource(R.drawable.ic_subtitles), "Subtitles", tint = Color.White) }
                }
                val me by app.me.collectAsState()
                if (mode == MODE_ITEM && session != null && me?.remote == true) {
                    PlayOnTv(sendToTv, intent.getLongExtra(EXTRA_ITEM, 0), positionMs = ::pos, onPlaying = ::finish) { press ->
                        IconButton(onClick = { press?.invoke() }, enabled = press != null) { Icon(painterResource(R.drawable.ic_tv), "Play on TV", tint = Color.White) }
                    }
                }
                IconButton(onClick = { enterPip() }) { Icon(painterResource(R.drawable.ic_pip), "Picture in picture", tint = Color.White) }
            }
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(32.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!live) IconButton(onClick = { seekTo(pos() - 10_000) }) { Icon(painterResource(R.drawable.ic_replay), "Back 10 seconds", tint = Color.White, modifier = Modifier.size(36.dp)) }
                IconButton(
                    onClick = { if (player.isPlaying) player.pause() else player.play() },
                    modifier = Modifier.size(72.dp).clip(CircleShape).background(Brand.Tint),
                ) {
                    Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play), if (playing) "Pause" else "Play", tint = Color.White, modifier = Modifier.size(40.dp))
                }
                if (!live) IconButton(onClick = { seekTo(pos() + 30_000) }) { Icon(painterResource(R.drawable.ic_forward), "Forward 30 seconds", tint = Color.White, modifier = Modifier.size(36.dp)) }
            }
            if (!live) {
                var dragging by remember { mutableStateOf(false) }
                var dragValue by remember { mutableFloatStateOf(0f) }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
                    Slider(
                        value = if (dragging) dragValue else fraction,
                        onValueChange = {
                            dragging = true
                            dragValue = it
                        },
                        onValueChangeFinished = {
                            dragging = false
                            seekTo((dragValue * durationMs).toLong())
                        },
                        colors = SliderDefaults.colors(thumbColor = Brand.Green, activeTrackColor = Brand.Green),
                    )
                    Row {
                        Text(formatTime(if (dragging) (dragValue * durationMs).toLong() else positionMs), color = Color.White)
                        Spacer(Modifier.weight(1f))
                        Text(formatTime(durationMs), color = Color.White)
                    }
                }
            }
        }
    }

    @Composable
    private fun SubtitlePicker() {
        val options = session?.webVttSubtitles.orEmpty()
        val drawn = burn?.selected
        // While a drawn-in subtitle is leaving, the list marks what will replace it.
        val text = if (drawn == null && burn?.shown != null) textAfterSwitch else subtitleChoice
        AlertDialog(
            onDismissRequest = { pickingSubtitles = false },
            title = { Text("Subtitles") },
            text = {
                LazyColumn {
                    item { QuietButton(if (drawn == null && text == null) "Off (on now)" else "Off", onClick = { pickText(null); pickingSubtitles = false }) }
                    items(options) { s ->
                        val name = listOfNotNull(s.title, s.language, if (s.isForced) "forced" else null).joinToString(", ").ifEmpty { "Track ${s.trackId}" }
                        QuietButton(if (drawn == null && s.trackId == text?.trackId) "$name (on now)" else name, onClick = { pickText(s); pickingSubtitles = false })
                    }
                    items(pictureTracks()) { track ->
                        val name = listOfNotNull(track.title ?: track.language ?: "Track ${track.id}", "forced".takeIf { track.isForced }, "picture").joinToString(", ")
                        QuietButton(if (drawn == track.id) "$name (on now)" else name, onClick = { pickPicture(track.id); pickingSubtitles = false })
                    }
                }
            },
            confirmButton = { QuietButton("Close", onClick = { pickingSubtitles = false }) },
        )
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_ITEM = "item_id"
        private const val EXTRA_VERSION = "version_id"
        private const val EXTRA_FROM_START = "from_start"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_POSITION = "position_ms"
        private const val EXTRA_TV = "tv"
        private const val EXTRA_TV_PLAYBACK = "tv_playback"
        private const val EXTRA_CHANNEL = "channel_id"
        private const val EXTRA_KEY = "download_key"
        private const val EXTRA_URL = "dlna_url"
        private const val EXTRA_MIME = "dlna_mime"
        private const val MODE_ITEM = "item"
        private const val MODE_DOWNLOAD = "download"
        private const val MODE_LIVE = "live"
        private const val MODE_DLNA = "dlna"
        private const val TICK_MS = 500L
        private const val SUBTITLE_GIVE_UP_MS = 20 * 60 * 1000L
        private const val PICTURE_SUBTITLES_REFUSED = "Those subtitles could not be turned on."

        fun playItem(context: Context, itemId: Long, versionId: Long?, fromStart: Boolean, title: String) {
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java)
                    .putExtra(EXTRA_MODE, MODE_ITEM)
                    .putExtra(EXTRA_ITEM, itemId)
                    .putExtra(EXTRA_VERSION, versionId ?: 0L)
                    .putExtra(EXTRA_FROM_START, fromStart)
                    .putExtra(EXTRA_TITLE, title),
            )
        }

        /** Carries on here what a TV plays, from [positionMs]; the TV stops once it plays here. */
        fun playFromTv(context: Context, item: Item, positionMs: Long, tv: Long, playbackId: String) {
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java)
                    .putExtra(EXTRA_MODE, MODE_ITEM)
                    .putExtra(EXTRA_ITEM, item.id)
                    .putExtra(EXTRA_TITLE, item.title)
                    .putExtra(EXTRA_POSITION, positionMs)
                    .putExtra(EXTRA_TV, tv)
                    .putExtra(EXTRA_TV_PLAYBACK, playbackId),
            )
        }

        fun playDownload(context: Context, key: String) {
            context.startActivity(Intent(context, VideoPlayerActivity::class.java).putExtra(EXTRA_MODE, MODE_DOWNLOAD).putExtra(EXTRA_KEY, key))
        }

        /** A video file from a media server on the home network, by its address. */
        fun playDlna(context: Context, url: String, mimeType: String?, title: String) {
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java)
                    .putExtra(EXTRA_MODE, MODE_DLNA)
                    .putExtra(EXTRA_URL, url)
                    .putExtra(EXTRA_MIME, mimeType)
                    .putExtra(EXTRA_TITLE, title),
            )
        }

        fun playChannel(context: Context, channelId: Long, name: String) {
            context.startActivity(
                Intent(context, VideoPlayerActivity::class.java).putExtra(EXTRA_MODE, MODE_LIVE).putExtra(EXTRA_CHANNEL, channelId).putExtra(EXTRA_TITLE, name),
            )
        }
    }
}
