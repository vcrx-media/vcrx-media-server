package io.github.pete_builds.vcrx.tv.music

import io.github.pete_builds.vcrx.music.BookPosition
import io.github.pete_builds.vcrx.net.PlaybackEvent

/**
 * An open listen of the TV's music or book player to track or file [id]. It keeps
 * what its last report needs, because the player is already on the next track by
 * then: the track's length, and [startMs], where in its file a converted stream began.
 */
class TvListen(val sessionId: String, val id: Long, private val durationMs: Long?, private val startMs: Long = 0) {
    /** The report that ends it at the player's [positionMs]; [measuredMs] is the length the player found, if it is still on this track. */
    fun stop(positionMs: Long, measuredMs: Long? = null) =
        PlaybackEvent(type = "stop", positionMs = BookPosition.inFile(startMs, positionMs), durationMs = measuredMs ?: durationMs)
}
