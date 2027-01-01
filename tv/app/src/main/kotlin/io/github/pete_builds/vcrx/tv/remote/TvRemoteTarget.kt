package io.github.pete_builds.vcrx.tv.remote

import android.os.SystemClock
import io.github.pete_builds.vcrx.player.SkipAction
import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteTarget
import io.github.pete_builds.vcrx.remote.RemoteTrack
import io.github.pete_builds.vcrx.remote.RemoteType
import io.github.pete_builds.vcrx.remote.RemoteVolume
import io.github.pete_builds.vcrx.remote.TvPlayback
import io.github.pete_builds.vcrx.remote.TvStatus
import io.github.pete_builds.vcrx.tv.player.Phase
import io.github.pete_builds.vcrx.tv.player.PlaybackRemote
import io.github.pete_builds.vcrx.tv.player.RemoteRules
import io.github.pete_builds.vcrx.tv.player.TrackKind
import io.github.pete_builds.vcrx.tv.player.TrackOption
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/** What a phone needs of the TV besides the film: its screens, its keys and its sound. Main thread only. */
interface TvScreen {
    /**
     * Browse is open, under whatever is on screen. Not so at sign-in or at "Who's
     * watching?" when the TV asks every time, where a phone must not get past.
     */
    val inside: Boolean

    /** Null when the TV leaves its volume to a soundbar or its own remote. */
    val volume: RemoteVolume?

    /** The title to show for an item; null when this profile cannot open it. */
    suspend fun titleOf(itemId: Long): String?

    /** Opens the player, which asks [TvRemoteTarget.awaits] with [ticket] before it starts. */
    fun play(itemId: Long, title: String, positionMs: Long?, ticket: Long, alone: Boolean)

    fun key(key: String)

    fun home()

    fun search(text: String)

    fun setVolume(level: Int?, muted: Boolean?)
}

/**
 * What the phones were last told, which they reckon on from at normal speed. A film at
 * another speed drifts away from that a little with every look, so each look is held
 * against what was told and not against the look before.
 */
private class LastTold(private val clock: () -> Long) {
    private var status: TvStatus? = null
    private var atMs = 0L

    fun tell(now: TvStatus) {
        status = now
        atMs = clock()
    }

    /** Whether phones should hear of [now]. It then counts as told, so one change asks for one report. */
    fun news(now: TvStatus): Boolean {
        val last = status
        if (last != null && !TvRemoteTarget.changed(last, now, clock() - atMs)) return false
        tell(now)
        return last != null
    }
}

/**
 * What paired phones see of this TV and can do to it. The film is reached only
 * through [PlaybackRemote], whose rules decide what a command does.
 */
class TvRemoteTarget(
    private val playing: StateFlow<PlaybackRemote?>,
    private val screen: TvScreen,
    clock: () -> Long = SystemClock::elapsedRealtime,
) : RemoteTarget {
    private val told = LastTold(clock)

    /** The Skip button as the phones were last told of it. */
    private var offered: SkipAction? = null
    private var tickets = 0L
    private var awaited: Awaited? = null

    /** The playback that was sent to play alone, to say so while it is on. */
    private var alone: String? = null

    /** A title sent by a phone, until the player opened for it is there. */
    private class Awaited(val ticket: Long) {
        val player = CompletableDeferred<PlaybackRemote>()
    }

    override val playbackId: String? get() = playing.value?.playbackId

    override fun status(): TvStatus {
        offered = playing.value?.skipAction?.takeIf(::skips)
        return read().also(told::tell)
    }

    /** Something worth telling the phones has happened since they were last told. */
    fun news(): Boolean = told.news(read())

    /** The same without telling anyone, to see whether anything changed. */
    fun read(): TvStatus {
        val now = playing.value
        val audio = now?.let { tracks(it.trackOptions(TrackKind.Audio)) }.orEmpty()
        val subtitles = now?.let { tracks(it.trackOptions(TrackKind.Subtitles).drop(1)) }.orEmpty()
        val volume = screen.volume?.takeIf { screen.inside }
        val can = buildList {
            add(RemoteType.KEY)
            if (screen.inside) add(RemoteType.OPEN)
            // Searching leaves the player, so a film is not interrupted by it.
            if (screen.inside && now == null) add(RemoteType.TEXT)
            if (volume != null) add(RemoteType.VOLUME)
            if (now != null) {
                add(RemoteType.STOP)
                if (RemoteRules.runs(now.phase, closed = false)) addAll(listOf(RemoteType.PLAY, RemoteType.PAUSE))
                if (RemoteRules.onScreen(now.phase, closed = false)) addAll(listOf(RemoteType.SEEK, RemoteType.SEEK_BY))
                if (audio.isNotEmpty()) add(RemoteType.AUDIO)
                if (subtitles.isNotEmpty()) add(RemoteType.SUBTITLE)
                if (RemoteRules.nextToPlay(now.phase, closed = false, next = now.nextEpisode) != null) add(RemoteType.NEXT)
                if (now.skipAction?.let(::skips) == true) add(RemoteType.SKIP)
            }
        }
        return TvStatus(can, volume, now?.let { playback(it, audio, subtitles) })
    }

    private fun playback(now: PlaybackRemote, audio: List<RemoteTrack>, subtitles: List<RemoteTrack>) = TvPlayback(
        id = now.playbackId,
        sessionId = now.sessionId,
        state = when {
            now.isPlaying -> "playing"
            now.paused -> "paused"
            now.buffering || now.phase == Phase.Starting -> "buffering"
            else -> "paused"
        },
        positionMs = now.positionMs.coerceAtLeast(0),
        durationMs = now.durationMs.coerceAtLeast(0),
        audio = audio,
        subtitles = subtitles,
        skip = now.skipAction?.takeIf(::skips)?.kind.orEmpty(),
        justThis = true.takeIf { now.playbackId == alone },
    )

    /** Credits that lead straight into the next episode are the phone's Next button, not its Skip. */
    private fun skips(action: SkipAction) = !action.playsNext

    private fun tracks(options: List<TrackOption>): List<RemoteTrack> =
        options.take(MAX_TRACKS).mapIndexedNotNull { i, option ->
            if (option.supported) RemoteTrack(trackId(i, option), option.label.take(MAX_LABEL), option.selected) else null
        }

    /** Place and name both, so a list that changed meanwhile never gives another track. */
    private fun trackId(index: Int, option: TrackOption) = "$index-${Integer.toHexString(option.label.hashCode())}"

    override fun obey(command: RemoteCommand) {
        when (command.type) {
            RemoteType.KEY -> command.key?.let { if (it == "home") goHome() else screen.key(it) }
            RemoteType.TEXT -> if (screen.inside && playing.value == null) command.text?.let(screen::search)
            RemoteType.VOLUME -> if (screen.inside) screen.setVolume(command.level, command.muted)
            else -> playing.value?.let { obey(it, command) }
        }
    }

    private fun goHome() {
        if (!screen.inside) return
        playing.value?.stop()
        screen.home()
    }

    private fun obey(now: PlaybackRemote, command: RemoteCommand) {
        when (command.type) {
            RemoteType.PLAY -> now.play()
            RemoteType.PAUSE -> now.pause()
            RemoteType.STOP -> now.stop()
            RemoteType.SEEK -> command.positionMs?.let(now::seekTo)
            RemoteType.SEEK_BY -> command.offsetMs?.let(now::skip)
            RemoteType.NEXT -> now.playNextEpisode()
            RemoteType.SKIP -> offered?.let(now::skipMarker)
            RemoteType.AUDIO -> choose(now.trackOptions(TrackKind.Audio), command.trackId)
            RemoteType.SUBTITLE -> {
                val options = now.trackOptions(TrackKind.Subtitles)
                if (command.trackId.isNullOrEmpty()) options.firstOrNull()?.apply() else choose(options.drop(1), command.trackId)
            }
        }
    }

    private fun choose(options: List<TrackOption>, id: String?) {
        options.filterIndexed { i, option -> option.supported && trackId(i, option) == id }.firstOrNull()?.apply?.invoke()
    }

    /** Whether the player opening with [ticket] is still wanted: its time may be up, or another title sent. */
    fun awaits(ticket: Long): Boolean = ticket == awaited?.ticket

    /** The player opened with [ticket] is [player]. Whatever else opens meanwhile is not the phone's. */
    fun opened(ticket: Long, player: PlaybackRemote) {
        awaited?.takeIf { it.ticket == ticket }?.player?.complete(player)
    }

    override suspend fun open(itemId: Long, positionMs: Long?, justThis: Boolean): Boolean {
        val title = screen.titleOf(itemId)
        if (title == null || !screen.inside) return false
        val wanted = Awaited(++tickets)
        awaited = wanted
        var opened: PlaybackRemote? = null
        var plays = false
        try {
            playing.value?.stop()
            screen.play(itemId, title, positionMs, wanted.ticket, justThis)
            opened = wanted.player.await()
            alone = opened.playbackId.takeIf { justThis }
            while (true) {
                // Closed, or something else was started in the room.
                if (playing.value !== opened) return false
                when (opened.phase) {
                    is Phase.Refused, is Phase.Failed -> return false
                    // Paused by the phone on the way, it is there all the same.
                    Phase.Playing -> if (opened.isPlaying || (opened.paused && opened.ready)) {
                        plays = true
                        return true
                    }
                    else -> Unit
                }
                delay(LOOK_MS)
            }
        } finally {
            if (awaited === wanted) awaited = null
            // Out of time: a title nobody waits for any more must not start. One that failed stays, to say why.
            if (!plays && opened != null && playing.value === opened && (opened.phase == Phase.Starting || opened.phase == Phase.Playing)) opened.stop()
        }
    }

    companion object {
        private const val LOOK_MS = 100L
        private const val MAX_TRACKS = 100
        private const val MAX_LABEL = 100
        private const val JUMP_MS = 2_000L

        /** Whether phones should hear of [now], [elapsedMs] after [last]: any change but a film simply playing on. */
        fun changed(last: TvStatus?, now: TvStatus, elapsedMs: Long): Boolean {
            val a = last?.playback
            val b = now.playback
            if (last == null || a == null || b == null) return last != now
            val expected = a.positionMs + if (a.state == "playing") elapsedMs else 0
            return abs(b.positionMs - expected) > JUMP_MS || last.copy(playback = a.copy(positionMs = 0)) != now.copy(playback = b.copy(positionMs = 0))
        }
    }
}
