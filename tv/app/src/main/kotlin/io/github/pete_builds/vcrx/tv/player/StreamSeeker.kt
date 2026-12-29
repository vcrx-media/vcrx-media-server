package io.github.pete_builds.vcrx.tv.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ConvertedStart
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.player.StreamTimeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Where the film is in its file, and how it moves there. Direct play seeks inside
 * the file. A converted stream cannot: the server says where a new stream starts,
 * and the player opens that one instead ([StreamTimeline] maps its time to the
 * file's). The newest seek wins; an answer to an older one is dropped.
 */
class StreamSeeker(
    private val scope: CoroutineScope,
    private val playerPositionMs: () -> Long,
    private val playerDurationMs: () -> Long?,
    private val host: Host,
) {
    /** The player and the server, as this needs them. */
    interface Host {
        /** The seek endpoint's answer for [targetMs]. */
        suspend fun startOf(session: PlaybackSession, targetMs: Long): ConvertedStart

        /** The address to open for a converted stream's [url]; null when it cannot be used. */
        fun address(url: String): String?

        /** Sets the converted stream at [address] on the player. */
        fun open(session: PlaybackSession, address: String)

        /** Seeks the file the player has open. */
        fun seekInFile(targetMs: Long)

        /** A converted seek is on its way to [targetMs]. */
        fun onTarget(targetMs: Long)

        /** The viewer's seek landed, just before the new stream opens. */
        fun onSeek(fromMs: Long, toMs: Long)

        /** The new stream is set on the player. */
        fun onOpened()

        /** The new stream could not be opened; [error] is null when its address cannot be used. */
        fun onFailed(error: ApiException?)
    }

    private var timeline = directTimeline()
    private var session: PlaybackSession? = null
    private var job: Job? = null

    /** Where a converted seek is headed while the server answers, so the bar does not jump back. */
    private var pendingMs: Long? = null

    /** A converted stream is reopening at a new position. */
    var reloading by mutableStateOf(false)
        private set

    /** The stream now playing is a converted one. */
    val converted: Boolean get() = timeline.converted

    /** The position in the file: the player's own for direct play, start plus player time for a converted stream. */
    fun position(): Long = timeline.positionMs()

    fun duration(): Long? = timeline.durationMs()

    /**
     * What the bar shows and where a stop or retry lands: a converted stream's target
     * until it opens (the resume point for the first one). Always [position] for direct play.
     */
    fun shownPosition(): Long = pendingMs ?: position()

    /** A converted stream stopped well before the film does ([StreamTimeline.endedEarly]). */
    fun endedEarly(): Boolean = timeline.endedEarly()

    /** A file is about to play directly. */
    fun direct() {
        session = null
        timeline = directTimeline()
    }

    /** Opens [created], a converted session, at its resume point. */
    fun openConverted(created: PlaybackSession) {
        session = created
        timeline = StreamTimeline(true, created.version.durationMs, playerPositionMs, playerDurationMs)
        reopen(created, created.resumePositionMs, fromMs = null)
    }

    /** Seeks the file: by range for direct play, by opening a new stream for a converted one. */
    fun seekTo(targetMs: Long) {
        val current = session
        if (current != null) reopen(current, targetMs, fromMs = position()) else host.seekInFile(targetMs)
    }

    /** Stops waiting for a new stream. The place it was headed stays, for Retry and the final stop. */
    fun cancel() {
        timeline.cancelSeeks()
        job?.cancel()
        reloading = false
    }

    /** [cancel], and forgets where the seek was headed: something else plays next. */
    fun reset() {
        cancel()
        session = null
        pendingMs = null
    }

    /** The stream on screen failed: nothing is loading, and the target stays as in [cancel]. */
    fun failed() {
        reloading = false
    }

    /** [fromMs]: the place the viewer left, reported with the seek once the new start is known; null for the first stream. */
    private fun reopen(created: PlaybackSession, targetMs: Long, fromMs: Long?) {
        val seek = timeline.beginSeek()
        val target = timeline.seekTarget(targetMs)
        pendingMs = target
        host.onTarget(target)
        reloading = true
        job?.cancel()
        job = scope.launch {
            try {
                val answer = host.startOf(created, target)
                if (!timeline.isCurrent(seek)) return@launch
                val address = host.address(answer.url)
                if (address == null) {
                    host.onFailed(null)
                    return@launch
                }
                timeline.land(seek, answer.startMs)
                pendingMs = null
                reloading = false
                // Before the new stream, so the seek is reported ahead of its buffering, as in direct play.
                if (fromMs != null) host.onSeek(fromMs, answer.startMs)
                host.open(created, address)
                host.onOpened()
            } catch (e: ApiException) {
                if (timeline.isCurrent(seek)) host.onFailed(e)
            }
        }
    }

    private fun directTimeline() = StreamTimeline(false, null, playerPositionMs, playerDurationMs)
}
