package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.player.PlaybackReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * What the phone plays on a Cast device: starts a title there, follows it, reports it,
 * goes on to the next episode, and hands it back. One device and one title at a time.
 * The phone decides everything; the device only plays. [scope] outlives the screens.
 * Main thread only.
 */
class CastPlayer(
    private val scope: CoroutineScope,
    /** Connects to a device, or takes up the player left there. */
    private val connect: suspend (FoundCastDevice, session: String?) -> CastDevice,
    /** Opens a session for a title ([CastStart.of]). */
    private val open: suspend (Item, model: String, fromMs: Long?) -> CastStart,
    /** The episode the server puts after this one, if any. */
    private val nextOf: suspend (itemId: Long) -> Item?,
    /** Seconds of Up next, or null when the next episode waits for the person. */
    private val countdown: () -> Int?,
    private val send: (sessionId: String, PlaybackEvent) -> Unit,
    private val clock: () -> Long,
    private val awake: () -> Long,
    private val retryMs: List<Long> = listOf(1_000, 3_000, 10_000, 30_000),
) {
    data class UpNext(
        val next: Item,
        /** Null: it waits for the person. */
        val secondsLeft: Int?,
    )

    data class Now(
        val device: FoundCastDevice,
        val item: Item,
        val state: CastState,
        /** Where the stream starts in the title. */
        val startMs: Long,
        val durationMs: Long?,
        val subtitles: List<CastMedia.Subtitle>,
        val subtitle: Int? = null,
        /** To choose from. Empty when the device plays the file itself: it offers no choice. */
        val audioTracks: List<Track> = emptyList(),
        /** The stream index of the one chosen, or null for the default. */
        val audio: Int? = null,
        val upNext: UpNext? = null,
        /** The connection is lost, and is being tried again or waits for [reconnect]. */
        val away: Boolean = false,
    ) {
        /** The place in the title. */
        fun positionAt(nowMs: Long): Long = (startMs + state.positionAt(nowMs)).coerceAtMost(durationMs ?: Long.MAX_VALUE).coerceAtLeast(0)
    }

    private val current = MutableStateFlow<Now?>(null)

    /** Null while nothing is cast. */
    val now: StateFlow<Now?> = current.asStateFlow()

    private val problems = MutableStateFlow<String?>(null)

    /** Why casting ended by itself, until the next start. */
    val problem: StateFlow<String?> = problems.asStateFlow()

    /** One title on the device. */
    private class Title(val item: Item, val start: CastStart, val reporter: PlaybackReporter, val ending: CastEnding) {
        var media = start.media
        var reports = CastReports(reporter, media.startMs, start.session.version.durationMs)
        var audio: Int? = null
        var next: Item? = null
        var ended = false
    }

    private var device: CastDevice? = null
    private var title: Title? = null
    private var following: Job? = null
    private var waiting: Job? = null

    /** Moves on with every start and end, so work of an earlier one that comes back late does nothing. */
    private var turn = 0

    private val moving = Mutex()
    private var moves = 0

    /** Plays [item] on [found] from [fromMs], or the saved place. Throws [CastException] or [ApiException] when it cannot. */
    suspend fun start(found: FoundCastDevice, item: Item, fromMs: Long? = null) {
        end()
        problems.value = null
        val mine = ++turn
        val d = connect(found, null)
        if (mine != turn) {
            d.close()
            throw CancellationException("another start took over")
        }
        device = d
        play(found, d, item, fromMs)
    }

    /** Ends casting each time [session] moves on: a sign-out, or another person's sign-in or profile. */
    fun endWith(session: StateFlow<Long>) {
        scope.launch { session.drop(1).collect { end() } }
    }

    private suspend fun play(found: FoundCastDevice, d: CastDevice, item: Item, fromMs: Long?) {
        val mine = turn
        try {
            val start = open(item, found.model, fromMs)
            val session = start.session
            val t = Title(
                item, start,
                PlaybackReporter { e -> send(session.sessionId, e) },
                CastEnding(start.media.startMs + start.media.positionMs, session.version.durationMs, clock, awake),
            )
            if (mine != turn) {
                // Ended while the server was asked: the session it made must not stay open.
                t.reporter.stop(start.media.startMs + start.media.positionMs, session.version.durationMs)
                throw CancellationException("casting ended meanwhile")
            }
            title = t
            load(found, d, t)
            scope.launch {
                t.next = try {
                    if (item.kind == "episode") nextOf(session.itemId) else null
                } catch (_: ApiException) {
                    null
                }
            }
        } catch (e: Exception) {
            if (mine == turn) withContext(NonCancellable) { end() }
            throw e
        }
    }

    private suspend fun load(found: FoundCastDevice, d: CastDevice, t: Title) {
        following?.cancel()
        // Its subtitle choice stays through a move: the tracks have the same numbers.
        val chosen = current.value?.takeIf { it.item.id == t.item.id }?.subtitle
        val loading = CastState(CastState.Phase.Buffering, t.media.positionMs, clock())
        t.ending.on(loading)
        val version = t.start.session.version
        current.value = Now(
            found, t.item, loading, t.media.startMs, version.durationMs, t.media.subtitles, chosen,
            audioTracks = if (t.start.from == null) emptyList() else version.audioTracks.filter { it.index != null },
            audio = t.audio,
        )
        d.load(t.media)
        if (title !== t) return
        follow(found, d, t)
        if (chosen != null) d.showSubtitle(chosen)
    }

    private fun follow(found: FoundCastDevice, d: CastDevice, t: Title) {
        following?.cancel()
        following = scope.launch {
            t.reports.follow(d.state, t.start.session.heartbeatIntervalMs, { on(t, it) }, clock)
            if (title !== t) return@launch
            // Its end is known already: the player going away changes nothing.
            if (d.state.value.phase == CastState.Phase.Lost && !t.ended) reconnect(found, d, t) else if (!t.ended) end()
        }
    }

    private fun on(t: Title, state: CastState) {
        if (title !== t || t.ended) return
        val before = current.value?.state?.phase
        t.ending.on(state)
        current.update { it?.copy(state = state, away = state.phase == CastState.Phase.Lost) }
        when (state.phase) {
            CastState.Phase.Finished -> finished(t, state)
            CastState.Phase.Failed -> {
                problems.value = state.message
                scope.launch { end() }
            }
            // Stopped on the device, with its player left open.
            CastState.Phase.Ready -> if (before != CastState.Phase.Connecting) scope.launch { end() }
            else -> Unit
        }
    }

    /** Once for each title, whatever the device repeats. */
    private fun finished(t: Title, state: CastState) {
        t.ended = true
        val next = t.next
        if (next == null) {
            scope.launch { end() }
            return
        }
        val seconds = if (t.ending.reached(t.media.startMs, state.saidDurationMs)) countdown() else null
        current.update { it?.copy(upNext = UpNext(next, seconds)) }
        if (seconds == null) return
        waiting = scope.launch {
            for (left in seconds downTo 1) {
                current.update { it?.copy(upNext = UpNext(next, left)) }
                delay(1_000)
            }
            waiting = null
            playNext()
        }
    }

    /** Up next's Play now, and the end of its countdown. */
    suspend fun playNext() {
        val n = current.value ?: return
        val next = n.upNext?.next ?: return
        val d = device ?: return
        waiting?.cancel()
        waiting = null
        // A second press finds nothing to play.
        current.value = n.copy(upNext = null)
        following?.cancel()
        try {
            if (d.state.value.phase.over) start(n.device, next) else play(n.device, d, next, null)
        } catch (e: CastException) {
            problems.value = e.message
        } catch (e: ApiException) {
            problems.value = e.message
        }
    }

    suspend fun play() = asked { it.play() }

    suspend fun pause() = asked { it.pause() }

    suspend fun setVolume(level: Double) = asked { it.setVolume(level) }

    suspend fun showSubtitle(id: Int?) = asked {
        it.showSubtitle(id)
        current.update { n -> n?.copy(subtitle = id) }
    }

    /** To [positionMs] of the title. While one move is under way, only the newest of the others is made. */
    suspend fun seek(positionMs: Long) {
        val mine = ++moves
        moving.withLock { if (mine == moves) move(positionMs, title?.audio) }
    }

    /** Another audio track, of stream index [index], from the same place on. */
    suspend fun chooseAudio(index: Int) = moving.withLock { if (title?.start?.from != null) move(null, index) }

    /** Without a [positionMs] the place stays. */
    private suspend fun move(positionMs: Long?, audio: Int?) {
        val n = current.value ?: return
        val t = title?.takeIf { !it.ended } ?: return
        val d = device ?: return
        val from = n.positionAt(clock())
        val to = (positionMs ?: from).coerceIn(0, (n.durationMs ?: Long.MAX_VALUE).coerceAtLeast(0))
        val again = t.start.from
        if (again == null) {
            d.seek(to)
            t.ending.moved(to)
            t.reports.onSeek(from, to)
            return
        }
        val media = again(to, audio)
        if (title !== t || t.ended) return
        if (positionMs != null) {
            t.reporter.onSeek(from, media.startMs + media.positionMs, n.durationMs)
            // Only a move by the person: the place kept for another audio track is the device's word.
            t.ending.moved(to)
        }
        t.audio = audio
        t.media = media
        t.reports = CastReports(t.reporter, media.startMs, n.durationMs)
        try {
            load(n.device, d, t)
        } catch (e: CastException) {
            // The stream before it is gone, so there is nothing to go back to.
            if (title === t) withContext(NonCancellable) { end() }
            throw e
        }
    }

    private suspend fun asked(call: suspend (CastDevice) -> Unit) {
        if (title?.ended == false) device?.let { call(it) }
    }

    private suspend fun reconnect(found: FoundCastDevice, lost: CastDevice, t: Title) {
        val session = lost.session
        for (wait in retryMs) {
            delay(wait)
            if (title !== t) return
            if (session == null || rejoin(found, session, t)) return
        }
    }

    /** Tries the lost device once more, when the person asks. */
    suspend fun reconnect() {
        val n = current.value?.takeIf { it.away } ?: return
        val t = title ?: return
        device?.session?.let { rejoin(n.device, it, t) }
    }

    /** True when there is nothing left to try. */
    private suspend fun rejoin(found: FoundCastDevice, session: String, t: Title): Boolean {
        val d = try {
            connect(found, session)
        } catch (e: CastException) {
            if (!e.gone || title !== t) return title !== t
            problems.value = e.message
            // Not from the job that end() cancels.
            scope.launch { end() }
            return true
        }
        if (title !== t || current.value?.away != true) {
            d.close()
            return true
        }
        device = d
        current.update { it?.copy(away = false) }
        scope.launch { if (title === t) follow(found, d, t) }
        return true
    }

    /** Ends casting and returns the place in the title, for the phone to play on from. */
    suspend fun end(): Long? {
        turn++
        val n = current.value
        val t = title
        val d = device
        val place = n?.positionAt(clock())
        following?.cancel()
        waiting?.cancel()
        following = null
        waiting = null
        title = null
        device = null
        current.value = null
        if (t != null) t.reporter.stop(place ?: (t.media.startMs + t.media.positionMs), t.start.session.version.durationMs)
        if (d != null) {
            withContext(NonCancellable) {
                try {
                    if (!d.state.value.phase.over) d.stop()
                } catch (_: CastException) {
                    // It is let go all the same; its ticket ends with the session.
                }
                d.close()
            }
        }
        return place
    }
}
