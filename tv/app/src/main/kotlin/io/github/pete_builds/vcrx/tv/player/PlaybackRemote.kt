package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.player.SkipAction

/**
 * The film on screen, for anything that is not a key press: what it is doing now,
 * and what can be done to it. The TV remote's keys go through it too ([RemoteKeys]).
 * [io.github.pete_builds.vcrx.tv.AppGraph.playback] holds the one on screen.
 *
 * Main thread only. The values are Compose state, so a screen or a snapshotFlow
 * that reads them follows them.
 */
interface PlaybackRemote {
    /** The item's id on this server, or on [friend]'s; -1 for a file from the home network. */
    val itemId: Long
    val friend: Friend?
    val title: String

    val phase: Phase

    /** The picture is moving: false while paused and while waiting for data. */
    val isPlaying: Boolean
    val buffering: Boolean
    val positionMs: Long

    /** 0 while the length is not known. */
    val durationMs: Long

    /** What the Skip button does now; null when it is hidden. */
    val skipAction: SkipAction?

    /** The episode after this one; null for a movie, the last episode, or before the details arrive. */
    val nextEpisode: Item?

    /** A subtitle track is showing. */
    val subtitlesOn: Boolean

    fun play()

    fun pause()

    fun togglePlayPause()

    /** Moves to [targetMs], kept inside the film. Does nothing unless the film is on screen. */
    fun seekTo(targetMs: Long)

    /** Moves by [deltaMs] from where the film is now. */
    fun skip(deltaMs: Long)

    /** Presses the Skip button: [action] is [skipAction]. */
    fun skipMarker(action: SkipAction)

    /** Plays [nextEpisode] now. This one ends where it is, not as finished. Does nothing without one. */
    fun playNextEpisode()

    /** The tracks to choose from as the menus list them; [TrackOption.apply] chooses one. */
    fun trackOptions(kind: TrackKind): List<TrackOption>

    fun toggleSubtitles()

    /** Ends playback and closes the player. */
    fun stop()
}
