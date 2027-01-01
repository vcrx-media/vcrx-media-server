package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.player.SkipAction

/**
 * The film on screen, for anything that is not a key press: what it is doing now,
 * and what can be done to it. The TV remote's keys go through it too ([RemoteKeys]).
 * [io.github.pete_builds.vcrx.tv.AppGraph.playback] holds the one on screen.
 *
 * What a command does depends on what is on screen ([RemoteRules]). Playing, pausing
 * and moving the film do nothing once it is over, failed, or waits for the viewer to
 * say where to start, so none of them runs a film behind another screen. After [stop]
 * nothing does anything.
 *
 * Main thread only. The values are Compose state, so a screen or a snapshotFlow
 * that reads them follows them.
 */
interface PlaybackRemote {
    /** This playback's own name: another one of the same title has another. */
    val playbackId: String

    /** The item's id on this server, or on [friend]'s; -1 for a file from the home network. */
    val itemId: Long
    val friend: Friend?
    val title: String

    /** The playback session on this server; null for an extra, a friend's title, a file from the home network, and before it opens. */
    val sessionId: String?

    val phase: Phase

    /** The picture is moving: false while paused and while waiting for data. */
    val isPlaying: Boolean
    val buffering: Boolean

    /** The player has the picture at its place: it plays, or would at once. */
    val ready: Boolean

    /** The viewer paused it, or it is to open paused. */
    val paused: Boolean
    val positionMs: Long

    /** 0 while the length is not known. */
    val durationMs: Long

    /** What the Skip button does now; null when it is hidden, as it is behind a track menu or on another screen. */
    val skipAction: SkipAction?

    /** The episode after this one; null for a movie, the last episode, or before the details arrive. */
    val nextEpisode: Item?

    /** A subtitle track is showing. */
    val subtitlesOn: Boolean

    /** Like [pause] and [togglePlayPause], also while the film is still opening. */
    fun play()

    fun pause()

    fun togglePlayPause()

    /** Moves to [targetMs], kept inside the film. */
    fun seekTo(targetMs: Long)

    /** Moves by [deltaMs] from where the film is now. */
    fun skip(deltaMs: Long)

    /** Presses the Skip button: [action] is [skipAction]. One that no longer shows does nothing. */
    fun skipMarker(action: SkipAction)

    /** Plays [nextEpisode] now. One still playing ends where it is, not as finished. Does nothing without one. */
    fun playNextEpisode()

    /** The tracks to choose from as the menus list them, none while no film is on screen; [TrackOption.apply] chooses one. */
    fun trackOptions(kind: TrackKind): List<TrackOption>

    fun toggleSubtitles()

    /** Ends playback and closes the player. */
    fun stop()
}

/**
 * When a command counts, by what is on screen. [closed]: the player has been left,
 * and its last [Phase] says nothing any more. Pure, so it is unit tested.
 */
object RemoteRules {
    /** The film is on screen: it can be moved, and its tracks chosen. */
    fun onScreen(phase: Phase, closed: Boolean): Boolean = !closed && phase == Phase.Playing

    /** The film runs, or is about to: it can be played and paused. */
    fun runs(phase: Phase, closed: Boolean): Boolean = onScreen(phase, closed) || (!closed && phase == Phase.Starting)

    /** The Skip button may show, for the screen and for [PlaybackRemote.skipAction] alike; [listOpen]: a menu is over the film. */
    fun skipButton(phase: Phase, closed: Boolean, listOpen: Boolean): Boolean = onScreen(phase, closed) && !listOpen

    /** [pressed] is what the button does now ([shown]). Skip Credits can have become Next Episode since the press. */
    fun stillOffered(pressed: SkipAction, shown: SkipAction?): Boolean = pressed == shown

    /** The episode [PlaybackRemote.playNextEpisode] opens: the one Up next shows, else [next]. */
    fun nextToPlay(phase: Phase, closed: Boolean, next: Item?): Item? = if (closed) null else (phase as? Phase.UpNext)?.next ?: next
}
