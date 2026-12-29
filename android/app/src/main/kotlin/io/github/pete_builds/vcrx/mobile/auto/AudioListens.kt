package io.github.pete_builds.vcrx.mobile.auto

import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import io.github.pete_builds.vcrx.music.BookPosition
import io.github.pete_builds.vcrx.music.ListenSessions
import io.github.pete_builds.vcrx.music.OpenListen
import io.github.pete_builds.vcrx.net.Capabilities
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.audiobookListen
import io.github.pete_builds.vcrx.net.musicListen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The listens in Activity: one opens for each track or book file that starts, as
 * the web and TV players do, and closes when the next one starts.
 *
 * On an invited device the server hands out a track, or a book's file, only
 * inside that device's own listen to it, so every such URL Media3 opens
 * carries its listen's session (see [ListenSessions]); for the household
 * nothing changes. There the listen may already be open when the track starts:
 * Media3 asked for its data ahead of time, and [start] picks up the same one.
 */
class AudioListens(
    private val scope: CoroutineScope,
    api: ServerApi,
    capabilities: () -> Capabilities,
    private val send: (sessionId: String, PlaybackEvent) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Listen(val sessionId: String, val kind: AudioKind, val id: Long, val heartbeatMs: Long)

    private val openTrack: suspend (Long) -> OpenListen = { id -> api.musicListen(id, capabilities()).let { OpenListen(it.sessionId, it.heartbeatIntervalMs) } }
    private val openBookFile: suspend (Long) -> OpenListen = { id -> api.audiobookListen(id, capabilities()).let { OpenListen(it.sessionId, it.heartbeatIntervalMs) } }
    private val tracks = ListenSessions(ListenSessions.TRACKS, ::closeUnheard, openTrack)
    private val bookFiles = ListenSessions(ListenSessions.BOOK_FILES, ::closeUnheard, openBookFile)

    /** The listen for what plays now. */
    private var current: Listen? = null
    private var lastBeat = 0L

    /** Counts starts and ends, so an answer that comes after the player has moved on is known to be late. */
    private var turn = 0

    /** Whether this session may only stream inside its own listens: an invited device. */
    fun streamOnly(on: Boolean) {
        tracks.enabled = on
        bookFiles.enabled = on
    }

    @OptIn(UnstableApi::class)
    fun dataSource(upstream: DataSource.Factory): DataSource.Factory = ListenSessions.resolving(upstream, ::resolve)

    /** The URL [dataSource] opens for [url], as the player loads or loads ahead. */
    internal fun resolve(url: String): String = bookFiles.resolve(tracks.resolve(url))

    /** Track or book file [id] started to play. A server that does not open the listen changes nothing for the listener. */
    fun start(kind: AudioKind, id: Long) {
        val (sessions, open) = when (kind) {
            AudioKind.Music -> tracks to openTrack
            AudioKind.Book -> bookFiles to openBookFile
            AudioKind.Episode -> return
        }
        if (id == 0L) return
        val mine = ++turn
        val inside = sessions.enabled
        scope.launch {
            runCatching { if (inside) sessions.get(id) else open(id) }.getOrNull()?.let {
                if (mine != turn) {
                    // Skipped before the server answered. An invited device's listen stays with those
                    // opened ahead, for a way back to the track, until [closeUnplayed]; one answered
                    // after that, [ListenSessions] has closed.
                    if (!inside) closeUnheard(it.sessionId)
                    return@let
                }
                current = Listen(it.sessionId, kind, id, it.heartbeatMs.coerceAtLeast(5_000))
                lastBeat = now()
                send(it.sessionId, PlaybackEvent("start", 0))
            }
        }
    }

    /**
     * Called each second while something plays: a book file's listen reports progress at its heartbeat, as the TV's does.
     * [startMs] is where in its file a converted stream began.
     */
    fun playing(positionMs: Long, startMs: Long) {
        val l = current?.takeIf { it.kind == AudioKind.Book && now() - lastBeat >= it.heartbeatMs } ?: return
        lastBeat = now()
        send(l.sessionId, PlaybackEvent("progress", BookPosition.inFile(startMs, positionMs)))
    }

    /**
     * The player's place jumped. When that took it off the track, or round to its start on
     * repeat, the listen ends at [from], where the track was left: by the time Media3 names
     * the next item, the player's own position is already the new one's. [startMs] as in [playing].
     */
    @OptIn(UnstableApi::class)
    fun moved(from: Player.PositionInfo, to: Player.PositionInfo, reason: Int, startMs: Long) {
        if (from.windowUid != to.windowUid || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) end(from.positionMs, startMs)
    }

    /** The track or book file ends at [positionMs]; [startMs] as in [playing]. */
    fun end(positionMs: Long, startMs: Long) {
        turn++
        val l = current ?: return
        current = null
        (if (l.kind == AudioKind.Music) tracks else bookFiles).forget(l.id)
        send(l.sessionId, PlaybackEvent("stop", BookPosition.inFile(startMs, positionMs)))
    }

    /** Closes the listens opened ahead for tracks and files that never played: a new queue, or the player going away. */
    fun closeUnplayed() {
        (tracks.drain() + bookFiles.drain()).forEach(::closeUnheard)
    }

    private fun closeUnheard(sessionId: String) = send(sessionId, PlaybackEvent("stop", 0))
}
