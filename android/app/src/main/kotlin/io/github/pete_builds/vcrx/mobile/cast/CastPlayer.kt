package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.Track
import io.github.pete_builds.vcrx.player.PlaybackReporter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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
    private val connect: suspend (FoundCastDevice, left: CastLeft?) -> CastDevice,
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

    /** What went wrong by itself, until the next start: why casting ended, or what it goes on without. */
    val problem: StateFlow<String?> = problems.asStateFlow()

    /** One title on the device. */
    private class Title(val item: Item, val start: CastStart, val reporter: PlaybackReporter, val ending: CastEnding) {
        val lengthMs = start.session.version.durationMs
        var media = start.media
        var reports = CastReports(reporter, media.startMs, lengthMs)
        var audio: Int? = null
        var next: Item? = null
        var ended = false

        /** The device has not taken [media] yet: the connection went before it did. */
        var toLoad = false

        /** How often the connection was tried again since the title last played. */
        var tries = 0
    }

    /**
     * The one owner of what is cast, from a start to its end: the device, the title and every
     * job about them. Its work runs one after another in the player's own scope ([own]), so no
     * two jobs change it at once, and a screen that closes does not stop it halfway. The end
     * takes the whole of it away at once ([leave]): nothing of it can touch the next one.
     */
    private inner class Casting(val found: FoundCastDevice) {
        val job = SupervisorJob(scope.coroutineContext[Job])
        val work = CoroutineScope(scope.coroutineContext + job)
        val turns = Mutex()
        var device: CastDevice? = null
        var title: Title? = null
        var following: Job? = null
        var waiting: Job? = null
        var moves = 0

        val live get() = casting === this
        val lost get() = device?.state?.value?.phase == CastState.Phase.Lost

        /** Runs [block] when the work before it is done, to its end even when the caller is gone. Null when casting ended first. */
        suspend fun <T> own(block: suspend () -> T): T? {
            val done = CompletableDeferred<Result<T>>()
            work.launch { done.complete(runCatching { turns.withLock { block() } }) }
                .invokeOnCompletion { done.complete(Result.failure(CancellationException("casting ended"))) }
            val result = done.await()
            return if (result.exceptionOrNull() is CancellationException) null else result.getOrThrow()
        }
    }

    private var casting: Casting? = null

    /** Stops and lets go of the device after an end. */
    private var leaving: Job? = null

    /** Moves on with every start and end asked for, so a start that had to wait knows it is no longer wanted. */
    private var turn = 0

    /**
     * Plays [item] on [found] from [fromMs], or the saved place. Throws [CastException] or
     * [ApiException] when it cannot. Returns without playing when an end or another start comes first.
     */
    suspend fun start(found: FoundCastDevice, item: Item, fromMs: Long? = null) {
        val mine = ++turn
        endCurrent()
        if (mine != turn) return
        problems.value = null
        val c = Casting(found).also { casting = it }
        c.own { begin(c, item, fromMs) }
    }

    /** Ends casting each time [session] moves on: a sign-out, or another person's sign-in or profile. */
    fun endWith(session: StateFlow<Long>) {
        scope.launch { session.drop(1).collect { end() } }
    }

    /** Connects when there is no connection, and plays [item]. When that fails, casting ends. */
    private suspend fun begin(c: Casting, item: Item, fromMs: Long?) {
        try {
            if (c.device?.state?.value?.phase?.over != false) c.device = connect(c.found, null)
            // Not cut short: a session the server makes must be known here, to be ended again.
            withContext(NonCancellable) {
                val start = open(item, c.found.model, fromMs)
                val session = start.session
                val place = start.media.startMs + start.media.positionMs
                val t = Title(item, start, PlaybackReporter { e -> send(session.sessionId, e) }, CastEnding(place, session.version.durationMs, clock, awake))
                if (c.live) c.title = t else t.reporter.stop(place, t.lengthMs)
            }
            currentCoroutineContext().ensureActive()
            val t = c.title!!
            load(c, t)
            c.work.launch {
                t.next = try {
                    if (item.kind == "episode") nextOf(t.start.session.itemId) else null
                } catch (_: ApiException) {
                    null
                }
            }
        } catch (e: Exception) {
            if (c.live) endCurrent()
            throw e
        }
    }

    private suspend fun load(c: Casting, t: Title) {
        c.following?.cancel()
        // Its subtitle choice stays through a move: the tracks have the same numbers.
        val chosen = current.value?.takeIf { it.item.id == t.item.id }?.subtitle
        val loading = CastState(CastState.Phase.Buffering, t.media.positionMs, clock())
        t.toLoad = true
        t.ending.on(loading)
        current.value = Now(
            c.found, t.item, loading, t.media.startMs, t.lengthMs, t.media.subtitles, chosen,
            audioTracks = if (t.start.from == null) emptyList() else t.start.session.version.audioTracks.filter { it.index != null },
            audio = t.audio,
        )
        val d = c.device!!
        d.load(t.media)
        t.toLoad = false
        follow(c, t)
        if (chosen == null) return
        try {
            d.showSubtitle(chosen)
        } catch (_: CastException) {
            // The film plays, which matters more. A lost connection is seen by the one who follows.
            current.update { it?.copy(subtitle = null) }
            if (!c.lost) problems.value = NO_SUBTITLE
        }
    }

    /** Loads the stream of a title that was playing. The stream before it is gone, so what fails here ends casting, but for a lost connection. */
    private suspend fun reload(c: Casting, t: Title) {
        try {
            load(c, t)
        } catch (e: CastException) {
            if (!c.live) return
            if (!c.lost) {
                endCurrent()
                throw e
            }
            // It is loaded once the connection is back.
            follow(c, t)
        }
    }

    private fun follow(c: Casting, t: Title) {
        val d = c.device!!
        c.following?.cancel()
        c.following = c.work.launch {
            t.reports.follow(d.state, t.start.session.heartbeatIntervalMs, { state, gone -> on(c, t, state, gone) }, clock)
            // Its end is known already: the player going away changes nothing.
            if (t.ended) return@launch
            if (c.lost) reconnect(c, t) else leave(c)
        }
    }

    private fun on(c: Casting, t: Title, state: CastState, gone: Boolean) {
        // A new connection knows no place yet: what was known stays.
        if (!c.live || t.ended || state.phase == CastState.Phase.Connecting) return
        val wasPaused = current.value?.state?.phase == CastState.Phase.Paused
        t.ending.on(state)
        current.update { it?.copy(state = state, away = state.phase == CastState.Phase.Lost) }
        when (state.phase) {
            CastState.Phase.Playing -> t.tries = 0
            CastState.Phase.Finished -> finished(c, t, state)
            CastState.Phase.Failed -> {
                problems.value = state.message
                leave(c)
            }
            // Stopped on the device, with its player left open.
            CastState.Phase.Ready -> leave(c)
            else -> Unit
        }
        // Played on from the TV's own remote.
        if (gone && wasPaused && state.phase in listOf(CastState.Phase.Playing, CastState.Phase.Buffering)) c.work.launch { tried { c.own { again(c, t) } } }
    }

    /** Once for each title, whatever the device repeats. */
    private fun finished(c: Casting, t: Title, state: CastState) {
        t.ended = true
        val next = t.next
        if (next == null) {
            leave(c)
            return
        }
        val seconds = if (t.ending.reached(t.media.startMs, state.saidDurationMs)) countdown() else null
        current.update { it?.copy(upNext = UpNext(next, seconds)) }
        if (seconds == null) return
        c.waiting = c.work.launch {
            for (left in seconds downTo 1) {
                current.update { it?.copy(upNext = UpNext(next, left)) }
                delay(1_000)
            }
            playNext()
        }
    }

    /** Up next's Play now, and the end of its countdown. */
    suspend fun playNext() {
        val c = casting ?: return
        val next = current.value?.upNext?.next ?: return
        // A second press finds nothing to play.
        current.update { it?.copy(upNext = null) }
        tried {
            c.own {
                c.waiting?.cancel()
                c.following?.cancel()
                begin(c, next, null)
            }
        }
    }

    /** For what nobody waits for: why it failed is a [problem]. */
    private suspend fun tried(what: suspend () -> Unit) {
        try {
            what()
        } catch (e: CastException) {
            problems.value = e.message
        } catch (e: ApiException) {
            problems.value = e.message
        }
    }

    suspend fun play() {
        val c = casting ?: return
        val t = c.title ?: return
        if (t.start.from != null && t.reports.streamMayBeGone(clock())) c.own { again(c, t) } else asked { it.play() }
    }

    /** Gives the device its converted stream again, from the same place: the server lets go of one that is not read. */
    private suspend fun again(c: Casting, t: Title) {
        if (c.title === t && t.start.from != null) move(c, null, t.audio)
    }

    suspend fun pause() = asked { it.pause() }

    suspend fun setVolume(level: Double) = asked { it.setVolume(level) }

    suspend fun showSubtitle(id: Int?) {
        val c = casting ?: return
        c.own {
            asked {
                it.showSubtitle(id)
                current.update { n -> n?.copy(subtitle = id) }
            }
        }
    }

    /** To [positionMs] of the title. While one move is under way, only the newest of the others is made. Refused while the connection is lost. */
    suspend fun seek(positionMs: Long) {
        val c = casting ?: return
        val mine = ++c.moves
        c.own { if (mine == c.moves) move(c, positionMs, c.title?.audio) }
    }

    /** Another audio track, of stream index [index], from the same place on. */
    suspend fun chooseAudio(index: Int) {
        val c = casting ?: return
        c.own { if (c.title?.start?.from != null) move(c, null, index) }
    }

    /** Without a [positionMs] the place stays. */
    private suspend fun move(c: Casting, positionMs: Long?, audio: Int?) {
        val n = current.value ?: return
        val t = c.title?.takeIf { !it.ended } ?: return
        if (c.lost) throw CastException("The connection to the Cast device is lost. Try again when it is back.")
        val from = n.positionAt(clock())
        val to = (positionMs ?: from).coerceIn(0, (t.lengthMs ?: Long.MAX_VALUE).coerceAtLeast(0))
        val again = t.start.from
        if (again == null) {
            c.device!!.seek(to)
            t.ending.moved(to)
            t.reports.onSeek(from, to)
            return
        }
        val media = again(to, audio)
        if (t.ended) return
        if (positionMs != null) {
            t.reporter.onSeek(from, media.startMs + media.positionMs, t.lengthMs)
            // Only a move by the person: the place kept for another audio track is the device's word.
            t.ending.moved(to)
        }
        t.audio = audio
        t.media = media
        t.reports = CastReports(t.reporter, media.startMs, t.lengthMs)
        reload(c, t)
    }

    private suspend fun asked(call: suspend (CastDevice) -> Unit) {
        val c = casting ?: return
        if (c.title?.ended == false) c.device?.let { call(it) }
    }

    private suspend fun reconnect(c: Casting, t: Title) {
        while (t.tries < retryMs.size) {
            delay(retryMs[t.tries++])
            if (c.own { rejoin(c, t) } != false) return
        }
    }

    /** Tries the lost device once more, when the person asks. */
    suspend fun reconnect() {
        val c = casting ?: return
        val t = c.title ?: return
        c.own { rejoin(c, t) }
    }

    /** False when it is worth trying again. */
    private suspend fun rejoin(c: Casting, t: Title): Boolean {
        if (c.title !== t || t.ended || !c.lost) return true
        val left = c.device?.left ?: return true
        try {
            c.device = connect(c.found, left)
            current.update { it?.copy(away = false) }
            if (t.toLoad) reload(c, t) else follow(c, t)
        } catch (e: CastException) {
            if (c.live && !e.gone) return false
            problems.value = e.message
            if (c.live) endCurrent()
        }
        return true
    }

    /** Ends casting and returns the place in the title, for the phone to play on from. */
    suspend fun end(): Long? {
        turn++
        return endCurrent()
    }

    /** Returns once the device is let go, so a new player is never closed by the stop of the one before. */
    private suspend fun endCurrent(): Long? {
        val place = casting?.let(::leave)
        withContext(NonCancellable) { leaving?.join() }
        return place
    }

    private fun leave(c: Casting): Long? {
        if (!c.live) return null
        val place = current.value?.positionAt(clock())
        casting = null
        current.value = null
        c.title?.let { it.reporter.stop(place ?: (it.media.startMs + it.media.positionMs), it.lengthMs) }
        c.job.cancel()
        val before = leaving
        leaving = scope.launch {
            before?.join()
            letGo(c)
        }
        return place
    }

    private suspend fun letGo(c: Casting) {
        val d = c.device ?: return
        try {
            if (!d.state.value.phase.over) d.stop()
        } catch (_: CastException) {
            // It is let go all the same; its ticket ends with the session.
        }
        d.close()
    }

    private companion object {
        const val NO_SUBTITLE = "The subtitles could not be turned on. The film plays on without them."
    }
}
