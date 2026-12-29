package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.player.SkipAction
import io.github.pete_builds.vcrx.player.SkipMarkers

/** Where a video plays from. */
enum class PlaySource {
    /** The downloaded copy, from the app's own storage. */
    Local,

    /** A playback session on the server: the file itself or a converted stream, as the server decides. */
    Stream,

    /** Neither: no copy here and no server to ask. */
    Unavailable,
}

/**
 * The phone's playback choices. Pure, so each is unit tested. Whether the file
 * plays directly or converted is the server's call, from the capabilities this
 * phone sends ([io.github.pete_builds.vcrx.caps.CapabilityProbe]).
 */
object PhonePlaybackPolicy {
    /**
     * A finished download always wins, online or not: it starts at once and costs no
     * bandwidth. Without one, stream when the server is reachable.
     */
    fun source(downloaded: Boolean, online: Boolean): PlaySource = when {
        downloaded -> PlaySource.Local
        online -> PlaySource.Stream
        else -> PlaySource.Unavailable
    }

    /** Where to start: from the beginning when asked, else the saved position unless it is at the very end. */
    fun startMs(fromStart: Boolean, savedMs: Long?, durationMs: Long?): Long {
        if (fromStart) return 0
        val saved = savedMs?.takeIf { it > 0 } ?: return 0
        val d = durationMs?.takeIf { it > 0 } ?: return saved
        return if (saved >= d - END_MS) 0 else saved
    }

    /**
     * Opens a title with its default or forced subtitle in the viewer's language on, as
     * on the TV. That one is chosen first: the viewer can pick from the moment [open]
     * starts, and the later choice wins.
     */
    suspend fun openWithSubtitle(tracks: List<SubtitleSource>, choose: (SubtitleSource) -> Unit, open: suspend () -> Unit) {
        tracks.firstOrNull { it.isForced }?.let(choose)
        open()
    }

    /** The Skip button's action. None behind an error: an intro skipped by itself would start the film again there. */
    fun skipAt(session: PlaybackSession?, positionMs: Long, durationMs: Long, failed: Boolean): SkipAction? =
        if (session == null || failed) null else SkipMarkers.actionAt(session.markers, positionMs, durationMs, hasNext = false, mode = session.skipMarkers)

    /** Picture in picture only for video that is playing; never for music or a paused screen. */
    fun enterPip(isPlaying: Boolean, isVideo: Boolean): Boolean = isPlaying && isVideo

    private const val END_MS = 30_000L
}
