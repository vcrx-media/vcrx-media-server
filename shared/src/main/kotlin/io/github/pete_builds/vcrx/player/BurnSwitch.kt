package io.github.pete_builds.vcrx.player

import io.github.pete_builds.vcrx.net.ApiException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * A change of the picture subtitle the server draws into the picture, which is
 * a new session: asked, loading, playing. One request is out at a time and the
 * latest pick wins, so picks in quick order leave one session running. The
 * session on screen is left alone until the new one is here.
 *
 * Call it on the main thread. [scope] must outlive the player screen: a request
 * cancelled on the way out would leave a session nobody stops.
 *
 * [alive] throws when the server has stopped the session on screen, [request]
 * asks for a session with the track drawn in (null: none), [playable] says
 * whether this app can play its stream, [discard] stops one that nothing will
 * play, [adopt] puts one on screen in place of the old, and
 * [refused] says why a pick came to nothing; its second argument is true when
 * the stream on screen is dead too, so there is nothing left to watch.
 */
class BurnSwitch<S : Any>(
    private val scope: CoroutineScope,
    private val alive: suspend () -> Unit,
    private val request: suspend (trackId: Long?) -> S,
    private val burnedIn: (S) -> Long?,
    private val playable: (S) -> Boolean,
    private val discard: suspend (S) -> Unit,
    private val adopt: (S) -> Unit,
    private val refused: (why: ApiException?, dead: Boolean) -> Unit,
) {
    private class Pick(val trackId: Long?)

    /** The track drawn into the session on screen; null when none is. */
    var shown: Long? = null
        private set

    private var wanted: Pick? = null

    /** A new session is on screen and has not played yet. */
    var loading = false
        private set

    private var dead = false
    private var closed = false

    /** What the menu marks: the latest pick, else what is on screen. */
    val selected: Long?
        get() = wanted.let { if (it == null) shown else it.trackId }

    /** A pick is waiting for the server. */
    val asking: Boolean
        get() = wanted != null

    /** The viewer picked [trackId]; null is Off or a text track. */
    fun pick(trackId: Long?) {
        if (closed || trackId == selected) return
        val idle = wanted == null
        wanted = Pick(trackId)
        if (idle) scope.launch { run() }
    }

    private suspend fun run() {
        while (!closed) {
            val pick = wanted ?: return
            // Picked back to what is on screen before anything came of it.
            if (pick.trackId == shown && !dead) {
                wanted = null
                return
            }
            var made: S? = null
            val session = try {
                alive()
                // Left, or picked again, meanwhile: nothing to ask for this one.
                if (closed || wanted !== pick) continue
                val answer = request(pick.trackId)
                made = answer
                // Stopped while the request was out: the new session goes too.
                alive()
                answer
            } catch (e: ApiException) {
                made?.let { discard(it) }
                if (closed) return
                val stopped = e is ApiException.Http && e.code == TERMINATED
                if (!stopped && wanted !== pick) continue
                wanted = null
                if (stopped) closed = true
                refused(e, dead || stopped)
                return
            }
            if (closed || wanted !== pick) {
                discard(session)
                continue
            }
            // Asked before anything on screen is touched.
            if (burnedIn(session) != pick.trackId || !playable(session)) {
                discard(session)
                // Left, or picked again, while it was stopped: that is what counts now.
                if (closed || wanted !== pick) continue
                wanted = null
                refused(null, dead)
                return
            }
            wanted = null
            shown = pick.trackId
            loading = true
            dead = false
            adopt(session)
            return
        }
    }

    /** The stream on screen is ready to play. */
    fun played() {
        loading = false
    }

    /**
     * The stream on screen failed. True when that is taken care of: a new burn
     * that never played gives way to the pick waiting behind it, or to the
     * same title with no subtitle drawn in. False: show the failure.
     */
    fun failed(): Boolean {
        if (closed) return false
        // Already dead with its replacement still asked for, such as after a seek.
        if (dead && wanted != null) return true
        if (!loading) return false
        if (wanted == null && shown == null) return false
        loading = false
        dead = true
        if (wanted == null) pick(null)
        return true
    }

    /** Back, an admin's stop, the end, Up next: nothing more is put on screen. */
    fun close() {
        closed = true
        wanted = null
    }

    private companion object {
        const val TERMINATED = "session_terminated"
    }
}
