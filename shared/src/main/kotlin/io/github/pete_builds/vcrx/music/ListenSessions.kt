package io.github.pete_builds.vcrx.music

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.User
import java.io.IOException
import java.net.URLEncoder
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** An open listen in Activity: its session, and how often to report progress. */
data class OpenListen(val sessionId: String, val heartbeatMs: Long)

/**
 * The listens of an audio player on an invited device, which is stream only:
 * the server hands it a track or a book's file only inside its own open listen
 * to it, named by session= on the URL. Media3 opens the next file of a queue
 * ahead of time, for gapless play, so a file's listen is opened when its data is
 * first asked for ([resolve], through [dataSource]), and the player's own listen
 * for that file then picks up the same one ([get]).
 *
 * [pattern] finds a track's id in its URL (its first group). With [enabled]
 * false, as for the household's own accounts and profiles, URLs pass through
 * untouched and nothing is opened ahead.
 *
 * [closeLate] closes a session whose answer came after its queue was replaced.
 * It may be called on Media3's loader thread.
 */
class ListenSessions(
    private val pattern: Regex,
    private val closeLate: (sessionId: String) -> Unit,
    private val openListen: suspend (Long) -> OpenListen,
) {
    private val opening = Mutex()
    private val open = HashMap<Long, OpenListen>()

    /** Counts the queues, one more at each [drain]; guarded by [open]. */
    private var queue = 0

    /** Whether tracks are asked for inside a listen: true for an invited device. */
    @Volatile
    var enabled = false

    /**
     * The listen for track [id], opened when there is none. Null when its queue was replaced
     * meanwhile. One the server still opened then is closed and not kept: the server ends an
     * idle listen, and a later queue would be refused.
     */
    suspend fun get(id: Long): OpenListen? {
        // Before the lock, where a request of the old queue may wait past the new one's start.
        val mine = synchronized(open) { queue }
        return opening.withLock {
            synchronized(open) {
                if (mine != queue) return null
                open[id]
            } ?: openListen(id).let { l ->
                val late = synchronized(open) { (mine != queue).also { if (!it) open[id] = l } }
                if (late) closeLate(l.sessionId)
                l.takeUnless { late }
            }
        }
    }

    /** Forgets track [id]'s listen, which the player is closing. */
    fun forget(id: Long) {
        synchronized(open) { open.remove(id) }
    }

    /** The queue is over: forgets every listen still open, and returns their sessions to close: tracks loaded ahead and never played. */
    fun drain(): List<String> = synchronized(open) {
        queue++
        open.values.map { it.sessionId }.also { open.clear() }
    }

    /** The track id [url] asks for, or null when it is not one of this player's files. */
    fun fileId(url: String): Long? = pattern.find(url)?.groupValues?.get(1)?.toLongOrNull()

    /**
     * The URL Media3 should open for [url]: unchanged for the household, and for an
     * invited device the same URL inside that track's own listen. Blocks while the
     * listen opens; Media3 calls it on its loader thread. Fails when the queue was replaced meanwhile.
     */
    fun resolve(url: String): String {
        val id = if (enabled && !hasSession(url)) fileId(url) else null
        id ?: return url
        val listen = try {
            runBlocking { get(id) }
        } catch (e: ApiException) {
            throw IOException(e.message, e)
        } ?: throw IOException("The queue was replaced")
        return withSession(url, listen.sessionId)
    }

    /** A data source that asks for every track of this player inside its listen. */
    @OptIn(UnstableApi::class)
    fun dataSource(upstream: DataSource.Factory): DataSource.Factory = resolving(upstream, ::resolve)

    companion object {
        /** A data source that opens what [resolve] answers for each URL. */
        @OptIn(UnstableApi::class)
        fun resolving(upstream: DataSource.Factory, resolve: (String) -> String): DataSource.Factory = ResolvingDataSource.Factory(upstream) { spec ->
            val url = spec.uri.toString()
            val resolved = resolve(url)
            if (resolved == url) spec else spec.withUri(Uri.parse(resolved))
        }

        /** Music track files and streams: /api/v1/music/tracks/{id}/file and /stream. */
        val TRACKS = Regex("/api/v1/music/tracks/(\\d+)/(?:file|stream)")

        /**
         * Audiobook files and streams: /api/v1/audiobooks/files/{id}/file and /stream.
         * An invited device plays a book only inside its own listen to each file,
         * as for music (server/internal/api/invites.go, streamOnly).
         */
        val BOOK_FILES = Regex("/api/v1/audiobooks/files/(\\d+)/(?:file|stream)")

        /**
         * Whether a jump in the player's place ends the listen: it left the track, or went round to its
         * start on repeat. A seek inside the track does not. Media3 reports the jump, with the place in the
         * old track, before it names the next one; after that the player's own position is the new track's.
         */
        @OptIn(UnstableApi::class)
        fun ends(from: Player.PositionInfo, to: Player.PositionInfo, reason: Int): Boolean =
            from.windowUid != to.windowUid || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION

        private val SESSION = Regex("[?&]session=")

        fun hasSession(url: String): Boolean = SESSION.containsMatchIn(url)

        /** [url] with session= added, unless it already names one. */
        fun withSession(url: String, session: String): String =
            if (hasSession(url)) url else url + (if ('?' in url) "&" else "?") + "session=" + URLEncoder.encode(session, "UTF-8")

        /**
         * Whether this session is stream only: an invited device. [invitedDevice] is what the token
         * store knows without asking the server, so it holds when [me] could not be read.
         */
        fun streamOnly(me: User?, invitedDevice: Boolean): Boolean =
            invitedDevice || me?.isInvitedDevice == true
    }
}
