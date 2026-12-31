package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.net.ApiJson
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.player.SkipAction
import java.util.UUID

/** A film on screen that writes down what it is told, for tests of what controls one. */
class FakeRemote(override var phase: Phase = Phase.Playing) : PlaybackRemote {
    val calls = mutableListOf<String>()

    override var itemId = 7L
    override val friend: Friend? = null
    override val title = "The Long Road"
    override var sessionId: String? = "s1"
    override var isPlaying by mutableStateOf(true)
    override var buffering = false
    override var ready = true
    override var paused = false
    override val playbackId = UUID.randomUUID().toString()
    override var positionMs = 0L
    override val durationMs = 600_000L
    override var skipAction: SkipAction? = null
    override var nextEpisode: Item? = null
    override val subtitlesOn = false

    override fun play() { calls += "play" }
    override fun pause() { calls += "pause" }
    override fun togglePlayPause() { calls += "toggle" }
    override fun seekTo(targetMs: Long) { calls += "seek $targetMs" }
    override fun skip(deltaMs: Long) { calls += "skip $deltaMs" }
    override fun skipMarker(action: SkipAction) { calls += "marker ${action.label}" }
    override fun playNextEpisode() { calls += "next" }
    val options = mutableMapOf<TrackKind, List<TrackOption>>()
    override fun trackOptions(kind: TrackKind): List<TrackOption> = options[kind].orEmpty()
    override fun toggleSubtitles() { calls += "subtitles" }
    override fun stop() { calls += "stop" }
}

/** A converted session as the server sends it; [more] adds or replaces fields of it. */
fun convertedSession(tracks: String = "[]", more: String = ""): PlaybackSession = ApiJson.decodeFromString(
    PlaybackSession.serializer(),
    """{"session_id":"s1","decision":"transcode","item_id":7,
        "version":{"id":3,"duration_ms":600000,"subtitle_tracks":$tracks},
        "stream":{"protocol":"fmp4","url":"/api/v1/stream/s1"}$more}""",
)
