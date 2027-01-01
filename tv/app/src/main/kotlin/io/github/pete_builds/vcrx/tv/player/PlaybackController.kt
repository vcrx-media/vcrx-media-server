package io.github.pete_builds.vcrx.tv.player

import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import io.github.pete_builds.vcrx.caps.CapabilityPolicy
import io.github.pete_builds.vcrx.caps.tvCapabilities
import io.github.pete_builds.vcrx.dlna.DlnaUri
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Capabilities
import io.github.pete_builds.vcrx.net.ConvertedStart
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Marker
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.PlaybackRequest
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.PlaybackSettings
import io.github.pete_builds.vcrx.player.BurnSwitch
import io.github.pete_builds.vcrx.player.PlaybackReporter
import io.github.pete_builds.vcrx.player.SeekSteps
import io.github.pete_builds.vcrx.player.SkipAction
import io.github.pete_builds.vcrx.player.SkipMarkers
import io.github.pete_builds.vcrx.player.StreamKinds
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.settings.Preferences
import io.github.pete_builds.vcrx.tv.settings.SubtitleStyle
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One playback: asks the server for a session with this device's capabilities,
 * plays the stream through the shared OkHttp client (so it carries the token) and
 * reports events. The rest is in its parts: the Media3 player ([FilmPlayer]), the
 * place in the file and seeking ([StreamSeeker]), subtitles ([PlayerSubtitles]), the
 * bars over the picture ([ControlsOverlay]), the remote's keys ([RemoteKeys]) and Up
 * next ([UpNextCountdown]). Anything but a key acts on it as a [PlaybackRemote].
 */
class PlaybackController(
    private val activity: ComponentActivity,
    override val itemId: Long,
    private val versionId: Long?,
    private val request: StartRequest,
    override val title: String,
    /** Set when playing one of the item's extras (a trailer) rather than the item. */
    private val extraId: Long? = null,
    /** Set when playing a file from another media server on the home network rather than a VCRX item. */
    private val dlna: DlnaVideo? = null,
    /** Set when the item is on a friend's server; [itemId] is its id there. */
    override val friend: Friend? = null,
    /** Nothing follows it: see [io.github.pete_builds.vcrx.tv.ui.AppActions.alone]. */
    private val alone: Boolean = false,
    /** From the episode before this one. */
    choices: PlayerChoices = PlayerChoices(),
) : PlaybackRemote {
    override val playbackId: String = UUID.randomUUID().toString()
    private val graph = activity.graph
    private val scope: CoroutineScope = activity.lifecycleScope

    /** Settings as they were when this playback opened; a change applies from the next title. */
    private val prefs: Preferences = graph.preferences.current
    private val deviceLanguage: String = Locale.getDefault().language

    /** Settings > Subtitles > Style, for the views that draw the subtitles. */
    val captionStyle: SubtitleStyle = prefs.subtitles.style

    val skipBackMs: Long = PlaybackPolicy.skipBackMs(prefs.playback)
    val skipForwardMs: Long = PlaybackPolicy.skipForwardMs(prefs.playback)

    private var shownPhase by mutableStateOf<Phase>(Phase.Starting)
    override var phase: Phase
        get() = shownPhase
        private set(value) {
            shownPhase = value
            if (value != Phase.Playing) controls.filmLeft()
        }
    override var positionMs by mutableStateOf(0L)
        private set
    override var durationMs by mutableStateOf(0L)
        private set
    override var isPlaying by mutableStateOf(false)
        private set

    /** The player is waiting for data: the loading cursor shows (never a spinner). */
    override var buffering by mutableStateOf(false)
        private set

    override var ready by mutableStateOf(false)
        private set

    override var paused by mutableStateOf(false)
        private set

    /** This item's intro and credits, and the viewer's choice for them ([SkipMarkers]): button, auto or off. */
    private var markers by mutableStateOf<List<Marker>>(emptyList())
    private var skipMode by mutableStateOf(PlaybackSettings.BUTTON)

    /** From the item's details. */
    override var nextEpisode by mutableStateOf<Item?>(null)
        private set

    /** What comes after this title by itself: [nextEpisode], unless the viewer chose that nothing does. */
    private val following: Item? get() = nextEpisode.takeUnless { settings.choices.endsHere }

    /** Whether the Skip button may show at all; [skipAction] says what it does. */
    val showsSkipButton: Boolean get() = RemoteRules.skipButton(phase, released, controls.listOpen)

    override val skipAction: SkipAction?
        get() = if (showsSkipButton) SkipMarkers.actionAt(markers, positionMs, durationMs, following != null, skipMode) else null

    /** For a converted stream, what kind ("Audio converted"); null for direct play. */
    var streamLabel by mutableStateOf<String?>(null)
        private set

    private val films = FilmPlayer(activity, graph.httpClient, graph.dlnaHttp, prefs.audio, deviceLanguage)
    val player: ExoPlayer = films.player

    private var session: PlaybackSession? = null
    override val sessionId: String? get() = session?.sessionId?.takeIf { extraId == null && friend == null }
    private var reporter: PlaybackReporter? = null

    /** Changes of the picture subtitle drawn in by the server, for the playback on screen. */
    private var burn: BurnSwitch<PlaybackSession>? = null

    /** What this playback was asked for with, to ask again when the drawn subtitle changes. */
    private var asked: Capabilities? = null
    private var released = false

    /** Where the last [start] was told to begin; null left it to the saved place. */
    private var startedAt: Long? = null
    private var heartbeat: Job? = null
    private var ticker: Job? = null

    /** The item's details, for its show (subtitle choices carry across a show) and Up Next. */
    private var details: Item? = null

    /** Capabilities waiting while the viewer answers the resume question. */
    private var pendingCapabilities: Capabilities? = null

    /** Converted: the audio track asked for by stream index, from the audio language setting; null lets the server choose. */
    private var convertedAudioIndex: Int? = null

    /** The sound track picked on the title's page has been chosen; what the viewer picks after that stays. */
    private var audioChosen = false

    private val seeker: StreamSeeker = StreamSeeker(scope, { player.currentPosition }, films::durationMs, streams())

    /** A converted stream is reopening at a new position. */
    val reloading: Boolean get() = seeker.reloading

    val notice = NoticeLine(scope)

    val controls = ControlsOverlay(
        scope,
        skipBackMs,
        skipForwardMs,
        playWhenReady = { player.playWhenReady },
        position = { seeker.shownPosition().also { positionMs = it } },
        duration = seeker::duration,
        seekTo = seeker::seekTo,
    )

    private val tracks = DirectTracks(player)
    val subtitles = PlayerSubtitles(
        scope, tracks, prefs.subtitles, deviceLanguage, subtitleMemory(), notice, friend?.name,
        speed = { player.playbackParameters.speed },
        cuePosition = { if (reloading || phase != Phase.Playing) null else seeker.position() },
    )
    override val subtitlesOn: Boolean get() = subtitles.on

    val settings = FilmSettings(
        scope,
        choices,
        savedQuality = prefs.playback.quality.takeIf { dlna == null && extraId == null },
        now = SystemClock::elapsedRealtime,
        setSpeed = ::setSpeed,
        reopen = { reopen() },
        stop = ::stop,
    )

    private val keys = RemoteKeys(this, controls)
    private val upNext = UpNextCountdown(
        scope,
        PlaybackPolicy.countdownSeconds(prefs.playback),
        show = { phase = it },
        showing = { phase is Phase.UpNext },
        play = ::playNextEpisode,
    )

    init {
        // From the start, and never again by what opens: a pause on the way holds.
        player.playWhenReady = true
        player.addListener(listener())
    }

    /** Opens a session, and plays unless paused. [startAtMs] overrides the saved position, for retries. */
    fun start(startAtMs: Long? = null) {
        if (released) return
        // Not before: a time that is up closes the player, and all of it must be there.
        settings.startTimer()
        if (released) return
        startedAt = startAtMs
        dlna?.let {
            playHomeNetwork(it, startAtMs ?: 0L)
            return
        }
        phase = Phase.Starting
        scope.launch {
            try {
                // Details give the show (for subtitle choices), Up Next and the saved position.
                // A failure or a slow answer never blocks playback; the server still resumes.
                val item = async {
                    withTimeoutOrNull(DETAILS_TIMEOUT_MS) {
                        runCatching { graph.api.itemFrom(friend, itemId) }.getOrNull()
                    }
                }
                val queue = settings.choices.queue
                val queued = async {
                    withTimeoutOrNull(DETAILS_TIMEOUT_MS) {
                        runCatching { queue?.firstOrNull()?.let { graph.api.item(it) } }.getOrNull()
                    }
                }
                val probed = async(Dispatchers.Default) { tvCapabilities(activity) }
                details = item.await()
                nextEpisode = if (queue == null) PlaybackPolicy.following(details, alone) else queued.await()
                val capabilities = CapabilityPolicy.apply(probed.await(), prefs.withQuality(settings.choices.quality))
                if (released) return@launch
                val saved = details?.watch?.takeIf { !it.played }?.positionMs?.takeIf { it > 0 }
                val start = startAtMs ?: when (PlaybackPolicy.start(request, prefs.playback.resume, saved)) {
                    PlaybackPolicy.Start.Resume -> null
                    PlaybackPolicy.Start.Beginning -> 0L
                    PlaybackPolicy.Start.Ask -> {
                        pendingCapabilities = capabilities
                        phase = Phase.AskResume(saved ?: 0L)
                        return@launch
                    }
                }
                open(capabilities, start)
            } catch (e: ApiException) {
                phase = phaseFor(e, friend)
            }
        }
    }

    /** The viewer answered the resume question. */
    fun answerResume(resume: Boolean) {
        val ask = phase as? Phase.AskResume ?: return
        val capabilities = pendingCapabilities ?: return
        pendingCapabilities = null
        phase = Phase.Starting
        player.playWhenReady = true
        scope.launch {
            try {
                open(capabilities, if (resume) ask.positionMs else 0L)
            } catch (e: ApiException) {
                phase = phaseFor(e, friend)
            }
        }
    }

    private suspend fun open(capabilities: Capabilities, startMs: Long?) {
        val created = graph.api.startPlayback(PlaybackRequest(itemId, versionId, startMs, capabilities, extraId), friend?.peerId)
        if (released) return
        asked = capabilities
        burn?.close()
        burn = burnSwitch()
        subtitles.burn = burn
        play(created)
    }

    private fun burnSwitch() = BurnSwitch<PlaybackSession>(
        // Not the activity's scope: a session asked for is stopped even after Back.
        scope = CoroutineScope(graph.appScope.coroutineContext + Dispatchers.Main.immediate),
        alive = { checkNotStopped() },
        request = { trackId -> askFor(trackId) },
        burnedIn = { it.burnedSubtitleId },
        playable = { StreamKinds.isPlayable(it) },
        discard = { stopUnplayed(it) },
        adopt = ::switchTo,
        refused = ::switchRefused,
    )

    /** Throws when the server has stopped the session on screen, so nothing replaces it. */
    private suspend fun checkNotStopped() {
        val current = session ?: return
        if (released) return
        val type = if (player.playWhenReady) "progress" else "pause"
        try {
            graph.api.postEvent(current.sessionId, PlaybackEvent(type = type, positionMs = seeker.shownPosition(), durationMs = seeker.duration()))
        } catch (e: ApiException) {
            if (isTerminated(e)) throw e
        }
    }

    /** A session like the one on screen, at the same place, with [trackId] drawn in (null: none). */
    private suspend fun askFor(trackId: Long?): PlaybackSession {
        val current = checkNotNull(session)
        val capabilities = checkNotNull(asked)
        return graph.api.startPlayback(
            PlaybackRequest(
                itemId, current.version.id, seeker.shownPosition(),
                // With no picture codecs the server draws the track in rather than leaving it to the player.
                if (trackId == null) capabilities else capabilities.copy(subtitleCodecs = emptyList()),
                extraId, trackId,
            ),
        )
    }

    /** Stops a session that nothing will play, before the next one is asked for: it holds a conversion slot. */
    private suspend fun stopUnplayed(made: PlaybackSession) {
        val stop = PlaybackEvent(type = "stop", positionMs = made.resumePositionMs, durationMs = made.version.durationMs)
        try {
            graph.api.postEvent(made.sessionId, stop)
        } catch (e: ApiException) {
            graph.playbackEvents.send(made.sessionId, stop)
        }
    }

    /** Puts [next] on screen at the place the viewer is now, and stops the old session. */
    private fun switchTo(next: PlaybackSession) {
        val at = seeker.shownPosition()
        reporter?.stop(at, seeker.duration())
        reporter = null
        heartbeat?.cancel()
        seeker.reset()
        player.stop()
        player.clearMediaItems()
        if (phase != Phase.Playing) phase = Phase.Starting
        play(next.copy(resumePositionMs = at), replaces = true)
    }

    private fun switchRefused(why: ApiException?, dead: Boolean) {
        if (released) return
        val message = why?.message ?: PICTURE_SUBTITLES_REFUSED
        if (!dead) {
            notice.say(message)
            return
        }
        // A seek still being answered must not set a new stream behind the failure.
        // The place it was headed stays, for Retry.
        seeker.cancel()
        showFailure(if (why != null) phaseFor(why, friend, playing = true) else Phase.Failed(message, false))
    }

    /** A stream of the drawn-in kind failed before it played: true when something else is on the way. */
    private fun burnCovers(): Boolean {
        if (burn?.failed() != true) {
            // A pick still waiting must not bring a failed playback back.
            burn?.close()
            return false
        }
        seeker.failed()
        player.stop()
        notice.say(PICTURE_SUBTITLES_REFUSED)
        return true
    }

    fun retry() {
        player.playWhenReady = true
        reopen()
    }

    /** Asks for this title again, with what is chosen now, and goes on from [atMs]. A pause holds. */
    private fun reopen(atMs: Long? = if (session != null || dlna != null) seeker.shownPosition() else startedAt) {
        if (released) return
        controls.filmLeft()
        burn?.close()
        reporter?.stop(seeker.shownPosition(), seeker.duration())
        reporter = null
        session = null
        seeker.reset()
        player.stop()
        start(atMs)
    }

    /** [replaces]: [created] takes the place of the session on screen. */
    private fun play(created: PlaybackSession, replaces: Boolean = false) {
        markers = created.markers
        skipMode = created.skipMarkers
        subtitles.reset()
        // Once a stream takes the place of another, what shows was asked for here.
        subtitles.offer(created.version.subtitleTracks, settings.choices.subtitleId.takeUnless { replaces }, created.subtitleBurn)
        if (!StreamKinds.isPlayable(created)) {
            phase = Phase.Failed("The server sent a kind of stream this app cannot play. Update the app.", false)
            return
        }
        if (StreamKinds.isConverted(created)) {
            playConverted(created, replaces)
            return
        }
        seeker.direct()
        streamLabel = null
        val uri = graph.api.absoluteUrl(created.stream.url)
        if (uri == null) {
            phase = Phase.Failed(UNUSABLE_ADDRESS, false)
            return
        }
        report(created)
        films.openDirect(created, uri, graph.api::absoluteUrl)
        phase = Phase.Playing
        startReporting(created)
    }

    /**
     * A video from another media server on the home network, straight from it:
     * direct play with the file's own audio and subtitle tracks, seeking by
     * byte ranges where that server allows them. There is no VCRX session, so
     * nothing is reported, no place is saved and no subtitle choice is
     * remembered.
     */
    private fun playHomeNetwork(video: DlnaVideo, startMs: Long) {
        subtitles.reset()
        seeker.direct()
        streamLabel = null
        val marked = DlnaUri.wrap(video.url, video.mimeType)
        if (marked == null) {
            phase = Phase.Failed("This file is not on the home network.", false)
            return
        }
        films.openHomeNetwork(marked, video.mimeType, startMs)
        phase = Phase.Playing
        startTicker()
    }

    /**
     * A converted session: the first stream opens at the resume position the server
     * keyframe-aligned. The phase stays Starting until the first stream is set on the
     * player. Subtitles are not side-loaded (their times are the file's, while each
     * stream restarts at zero after a seek); the app draws them itself in file time
     * ([ConvertedSubtitles]). Picture subtitles cannot be drawn that way and need
     * direct play.
     */
    private fun playConverted(created: PlaybackSession, replaces: Boolean) {
        // A track picked while the file itself played goes before Settings.
        convertedAudioIndex = tracks.audioPicked?.let { PlaybackPolicy.sameAudioIndex(created.version.audioTracks, it.language, it.label, it.channelCount) }
            ?: settings.choices.audioIndex?.takeIf { i -> created.version.audioTracks.any { it.index == i } }
            ?: PlaybackPolicy.convertedAudioIndex(created.version.audioTracks, prefs.audio, deviceLanguage)
        streamLabel = StreamKinds.label(created)
        report(created)
        seeker.openConverted(created)
        startReporting(created)
        val audioLanguage = PlaybackPolicy.convertedAudioLanguage(created.version.audioTracks, convertedAudioIndex)
        subtitles.startConverted(created, ConvertedSubtitles(graph.api, created.webVttSubtitles), audioLanguage, replaces)
    }

    /** Once the file's tracks are known: the sound track picked on the title's page. Answers with its language. */
    private fun chooseAudio(): String? {
        val index = settings.choices.audioIndex?.takeUnless { audioChosen } ?: return null
        audioChosen = true
        val all = session?.version?.audioTracks.orEmpty()
        return all.firstOrNull { it.index == index }?.let { tracks.chooseAudio(it, all) }
    }

    /** What a converted stream's seeks ask of the server and the player. */
    private fun streams(): StreamSeeker.Host = object : StreamSeeker.Host {
        override suspend fun startOf(session: PlaybackSession, targetMs: Long): ConvertedStart =
            graph.api.convertedStart(StreamKinds.seekPath(session), targetMs)

        override fun address(url: String): String? = graph.api.absoluteUrl(StreamKinds.withAudio(url, convertedAudioIndex))

        override fun open(session: PlaybackSession, address: String) = films.openConverted(session.sessionId, address)

        override fun seekInFile(targetMs: Long) = player.seekTo(targetMs)

        override fun onTarget(targetMs: Long) {
            positionMs = targetMs
        }

        override fun onSeek(fromMs: Long, toMs: Long) {
            reporter?.onSeek(fromMs, toMs, seeker.duration())
        }

        override fun onOpened() {
            positionMs = seeker.position()
            if (phase == Phase.Starting) phase = Phase.Playing
        }

        override fun onFailed(error: ApiException?) {
            if (error != null && isTerminated(error)) burn?.close()
            convertedFailed(if (error == null) Phase.Failed(UNUSABLE_ADDRESS, false) else phaseFor(error, friend, playing = true))
        }
    }

    /**
     * A converted stream could not be opened or reopened: stop the old one and say why.
     * A pending seek target is kept, so Retry and the final stop use where the viewer was going.
     */
    private fun convertedFailed(failed: Phase) {
        if (burnCovers()) return
        seeker.failed()
        showFailure(failed)
    }

    private fun showFailure(failed: Phase) {
        player.stop()
        if (failed is Phase.Failed) reporter?.onError(failed.message, seeker.shownPosition(), seeker.duration())
        phase = failed
    }

    /** From here on [created] is the session on screen, and what happens is reported to it. */
    private fun report(created: PlaybackSession) {
        session = created
        reporter = PlaybackReporter { event -> graph.playbackEvents.send(created.sessionId, event) }
    }

    private fun startReporting(created: PlaybackSession) {
        heartbeat?.cancel()
        heartbeat = scope.launch {
            val interval = created.heartbeatIntervalMs.coerceAtLeast(2_000)
            while (isActive) {
                delay(interval)
                reporter?.onHeartbeat(seeker.position(), seeker.duration(), player.isPlaying)
            }
        }
        startTicker()
    }

    /** Keeps the bar's position and length current. */
    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                positionMs = seeker.shownPosition()
                durationMs = seeker.duration() ?: 0L
                delay(500)
            }
        }
    }

    /** Sends the final stop and frees the decoder. Every exit path calls this; only the first does anything. */
    fun finishPlayback() {
        if (released) return
        released = true
        graph.playback.compareAndSet(this, null)
        burn?.close()
        reporter?.stop(seeker.shownPosition(), seeker.duration())
        seeker.cancel()
        heartbeat?.cancel()
        ticker?.cancel()
        controls.close()
        upNext.cancel()
        settings.close()
        notice.close()
        subtitles.close()
        player.release()
    }

    /** Lets the screen sleep while paused; see [PlaybackPolicy.keepScreenOn]. */
    private fun updateKeepScreenOn() {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (PlaybackPolicy.keepScreenOn(player.playWhenReady, player.playbackState)) {
            activity.window.addFlags(flag)
        } else {
            activity.window.clearFlags(flag)
        }
    }

    private fun listener() = object : Player.Listener {
        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            if (playing) {
                reporter?.onPlaying(seeker.position(), seeker.duration())
                controls.onPlaying()
            } else if (!player.playWhenReady) {
                reporter?.onPaused(seeker.position(), seeker.duration())
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            paused = !playWhenReady
            updateKeepScreenOn()
            if (!playWhenReady) reporter?.onPaused(seeker.position(), seeker.duration())
        }

        override fun onPlaybackStateChanged(state: Int) {
            updateKeepScreenOn()
            buffering = state == Player.STATE_BUFFERING
            ready = state == Player.STATE_READY
            when (state) {
                Player.STATE_READY -> {
                    films.holdSpeed(settings.choices.speed)
                    burn?.played()
                }
                Player.STATE_BUFFERING -> if (player.playWhenReady) reporter?.onBuffering(seeker.position(), seeker.duration())
                Player.STATE_ENDED -> {
                    if (seeker.endedEarly()) {
                        // Cut off, not finished: keep the resume point and offer Retry from here.
                        convertedFailed(Phase.Failed("The converted stream stopped before the end.", false))
                        return
                    }
                    burn?.close()
                    reporter?.stop(seeker.duration() ?: seeker.position(), seeker.duration())
                    val next = following
                    when {
                        settings.choices.repeat && settings.choices.sleep != SleepTimer.AfterThis -> reopen(0L)
                        next != null -> startUpNext(next)
                        else -> activity.finish()
                    }
                }
                else -> Unit
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (seeker.converted || tracks.groups.isEmpty()) return
            // The new sound is not in [tracks] yet, and the subtitles go by its language.
            val spoken = chooseAudio()
            if (spoken == null) subtitles.onTracks(tracks) else subtitles.onTracks(tracks, spoken)
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            // A converted stream reports its seeks when the new stream opens, in file time.
            if (reason == Player.DISCONTINUITY_REASON_SEEK && !seeker.converted) reporter?.onSeek(old.positionMs, new.positionMs, seeker.duration())
        }

        override fun onPlayerError(error: PlaybackException) {
            val failed = playerFailure(error, homeNetwork = dlna != null, friend, graph.json)
            if (stoppedByServer(error, graph.json)) burn?.close()
            if (burnCovers()) return
            reporter?.onError(failed.message, seeker.position(), seeker.duration())
            phase = failed
        }
    }

    private fun startUpNext(next: Item) {
        burn?.close()
        upNext.start(next)
    }

    /** In a fresh player, so its session starts clean. */
    override fun playNextEpisode() {
        val next = RemoteRules.nextToPlay(phase, released, nextEpisode) ?: return
        // Before the next one opens, so this one's place is saved, its decoder is free and a second press does nothing.
        finishPlayback()
        val play = nextPlay(next, friend)
        // Play All and Shuffle play each episode whole, also one left part way through.
        val intent = if (settings.choices.queue == null) PlayerActivity.intent(activity, play) else PlayerActivity.intent(activity, play.itemId, null, StartRequest.Beginning, play.title)
        activity.startActivity(settings.choices.forNext().putIn(intent))
        activity.finish()
    }

    private fun setSpeed(speed: Float) {
        if (!films.setSpeed(speed) || phase != Phase.Playing) return
        if (seeker.converted) seeker.seekTo(seeker.shownPosition()) else films.reopen()
    }

    /**
     * Skip Intro or Skip Credits. The seek goes the same way as any other, so a
     * converted stream reopens at the target through the seek endpoint and direct
     * play seeks by range. Next Episode ends this one (reported as finished) and
     * starts the Up Next countdown.
     */
    override fun skipMarker(action: SkipAction) {
        if (!RemoteRules.stillOffered(action, skipAction)) return
        val next = nextEpisode
        if (action.playsNext && next != null) {
            player.playWhenReady = false
            reporter?.stop(durationMs, durationMs.takeIf { it > 0 })
            startUpNext(next)
            return
        }
        seekTo(action.targetMs)
    }

    override fun play() {
        if (!RemoteRules.runs(phase, released)) return
        player.playWhenReady = true
        controls.showInfo()
    }

    override fun pause() {
        if (!RemoteRules.runs(phase, released)) return
        player.playWhenReady = false
        controls.showInfo(persist = true)
    }

    override fun togglePlayPause() {
        if (!RemoteRules.runs(phase, released)) return
        player.playWhenReady = !player.playWhenReady
        controls.showInfo(persist = !player.playWhenReady)
    }

    override fun seekTo(targetMs: Long) {
        if (!RemoteRules.onScreen(phase, released)) return
        seeker.seekTo(SeekSteps.clamp(targetMs, seeker.duration()))
        controls.showInfo()
    }

    override fun skip(deltaMs: Long) = seekTo(seeker.shownPosition() + deltaMs)

    override fun trackOptions(kind: TrackKind): List<TrackOption> = when {
        !RemoteRules.onScreen(phase, released) -> emptyList()
        kind == TrackKind.Subtitles -> subtitles.options()
        else -> tracks.audioOptions()
    }

    override fun toggleSubtitles() {
        if (RemoteRules.onScreen(phase, released)) subtitles.toggle()
    }

    override fun stop() {
        finishPlayback()
        activity.finish()
    }

    fun handleKey(event: KeyEvent): Boolean = keys.handle(event.keyCode, event.action, event.repeatCount, exit = ::stop)

    private fun subtitleMemory() = object : PlayerSubtitles.Memory {
        private val keeps = keepsSubtitleChoices(dlna != null, friend)

        /** Where nothing is kept, for this playback: a change of quality opens the title again. */
        private var here: StickyChoice? = null

        override fun recall(): StickyChoice? = if (keeps) graph.preferences.stickySubtitle(itemId, details?.showId) else here

        override fun remember(choice: StickyChoice) {
            here = choice
            if (keeps) graph.preferences.rememberSubtitle(itemId, details?.showId, choice)
        }
    }

    private companion object {
        const val DETAILS_TIMEOUT_MS = 4_000L
        const val UNUSABLE_ADDRESS = "The server sent a stream address this app cannot use."
        const val PICTURE_SUBTITLES_REFUSED = "Those subtitles could not be turned on."
    }
}
