package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.player.PlaybackReporter
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Reports what a Cast device does as playback of the phone's own session, so the
 * place in the film, the history and Activity are kept as for any playback. Every
 * position is in the film: [startMs] plus the stream's own.
 *
 * The device is not trusted: whatever it says, a place is within the film, the
 * length is the server's, and only this one session is reported on.
 *
 * Losing the device reports nothing. It may play on, and the server keeps the
 * session open while it reads the stream; what it plays until the phone is back
 * is not reported.
 */
class CastReports(private val reporter: PlaybackReporter, private val startMs: Long, private val fileMs: Long?) {
    private var last = CastState()

    /** When the server last heard that the film is paused. */
    private var pauseSaidMs = 0L

    /** Since when the device is paused, as far as is known. */
    private var pausedAtMs: Long? = null

    fun on(state: CastState, nowMs: Long) {
        val position = place(state.positionAt(nowMs))
        // Where it ended, not where the phone heard of it. Where no place was kept, the last known one.
        fun end() = place(state.positionMs.takeIf { it > 0 } ?: last.positionAt(nowMs))
        when (state.phase) {
            CastState.Phase.Paused -> pausedAtMs = pausedAtMs ?: nowMs
            CastState.Phase.Lost, CastState.Phase.Connecting -> Unit
            else -> pausedAtMs = null
        }
        when (state.phase) {
            CastState.Phase.Playing -> reporter.onPlaying(position, fileMs)
            CastState.Phase.Paused -> {
                // Back after a lost connection it may have been long: then the next beat says it.
                if (last.phase != CastState.Phase.Paused && last.phase != CastState.Phase.Lost) pauseSaidMs = nowMs
                reporter.onPaused(position, fileMs)
            }
            CastState.Phase.Buffering -> reporter.onBuffering(position, fileMs)
            CastState.Phase.Finished -> {
                // A stream that was cut off ends too: only near the film's end is it watched.
                val at = end()
                reporter.stop(if (fileMs != null && at >= fileMs - NEAR_END_MS) fileMs else at, fileMs)
            }
            CastState.Phase.Stopped -> reporter.stop(end(), fileMs)
            CastState.Phase.Failed -> {
                val at = end()
                reporter.onError(state.message ?: "The Cast device could not play it", at, fileMs)
                reporter.stop(at, fileMs)
            }
            // Ready again after playing: stopped on the device, with the player left open.
            // Ready twice with nothing in between is only news of something else, such as the volume.
            CastState.Phase.Ready -> if (last.phase != CastState.Phase.Connecting && last.phase != CastState.Phase.Ready) reporter.stop(end(), fileMs)
            CastState.Phase.Lost -> Unit
            // A new connection knows no place yet: the old one stays.
            CastState.Phase.Connecting -> return
        }
        last = state
    }

    /**
     * The server lets go of a converted stream that nobody has read for two minutes, and a paused
     * device reads nothing. When this is true the device must be given the title again, from the
     * same place, instead of being told to play on.
     */
    fun streamMayBeGone(nowMs: Long): Boolean = pausedAtMs?.let { nowMs - it > STREAM_KEPT_MS } ?: false

    fun onSeek(fromMs: Long, toMs: Long) = reporter.onSeek(place(fromMs), place(toMs), fileMs)

    /**
     * Every heartbeat interval of the session. A paused device reads nothing, and the server
     * closes a session, and the ticket with it, after ten minutes without a word: so a pause
     * is said again now and then.
     */
    fun beat(nowMs: Long) {
        val position = place(last.positionAt(nowMs))
        reporter.onHeartbeat(position, fileMs, last.phase == CastState.Phase.Playing)
        if (last.phase == CastState.Phase.Paused && nowMs - pauseSaidMs >= PAUSE_AGAIN_MS) {
            pauseSaidMs = nowMs
            reporter.onStillPaused(position, fileMs)
        }
    }

    /**
     * Reports on the device of [state] until it is gone, with a beat every [everyMs]. [then] is
     * told each state after that, and whether the stream may be gone by now ([streamMayBeGone]).
     */
    suspend fun follow(state: StateFlow<CastState>, everyMs: Long, then: (CastState, gone: Boolean) -> Unit = { _, _ -> }, clock: () -> Long) = coroutineScope {
        // One after the other: a beat in the middle of a change would report the state before it.
        val turns = Mutex()
        val beats = launch {
            while (true) {
                delay(everyMs)
                turns.withLock { beat(clock()) }
            }
        }
        state.onEach {
            val gone = turns.withLock { streamMayBeGone(clock()).also { _ -> on(it, clock()) } }
            then(it, gone)
        }.first { it.phase.over }
        beats.cancel()
    }

    private fun place(streamMs: Long): Long = (startMs + streamMs).coerceAtMost(fileMs ?: Long.MAX_VALUE).coerceAtLeast(0)

    private companion object {
        const val NEAR_END_MS = 15_000L
        const val PAUSE_AGAIN_MS = 120_000L

        /** With room before the server's two minutes, as in the web player. */
        const val STREAM_KEPT_MS = 90_000L
    }
}
