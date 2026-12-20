package io.github.pete_builds.vcrx.tv.live

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import io.github.pete_builds.vcrx.tv.graph
import io.github.pete_builds.vcrx.tv.net.LiveChannel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * One channel on screen: its own player, what it shows, and its pull on the
 * server. The live player holds one, or two side by side in split screen.
 *
 * Tunes run one at a time. A newer press cancels a tune still waiting to start,
 * never one whose watch has gone to the server: that one finishes, and if a
 * newer channel was asked for meanwhile its pull is given straight back.
 * Closing the pane gives back a watch still on its way at once, so the leave
 * is queued before anything asked for after the close.
 */
@OptIn(UnstableApi::class)
internal class LivePane(
    private val context: Context,
    private val scope: CoroutineScope,
    private val requests: LiveRequests,
    /** The channel's provider name, for a busy provider's message; null when there is one provider. */
    private val providerName: (LiveChannel) -> String?,
    /** Whether two channels are on screen, for what a stopped player says. */
    private val split: () -> Boolean,
) {
    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(context.graph.httpClient))))
        .build()

    var shown by mutableStateOf<LiveChannel?>(null)
        private set
    var info by mutableStateOf(true)
        private set
    var tuning by mutableStateOf(true)
    var problem by mutableStateOf<String?>(null)

    /**
     * The channels this pane holds a pull of on the server, or has a watch of
     * on the way there: the other half must not open them.
     */
    val holding: List<Long> get() = listOfNotNull(watching?.first, inFlightChannel)

    private var watching: Pair<Long, String>? = null
    private var watchingSmall = false

    /**
     * Ask for split-screen size (960x540): the TV's one full-size video decoder
     * cannot play this half's 1080p beside the other half's. Set before [start].
     */
    var small = false
    private var inFlight: LiveRequests.Ticket? = null
    private var inFlightChannel: Long? = null
    private var wanted: LiveChannel? = null
    private var tuneJob: Job? = null
    private var infoJob: Job? = null
    private val tuneLock = Mutex()
    private var released = false

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                tuning = state == Player.STATE_BUFFERING || state == Player.STATE_IDLE
            }

            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    // Fell behind the sliding playlist: back to the live edge.
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                Log.w(TAG, "live player stopped: ${error.errorCodeName}", error)
                // Give the pull back, so another channel can have the stream.
                leave()
                tuning = false
                problem = LiveTv.stopped(error.errorCode, split())
            }
        })
    }

    /** Sound on for the pane with focus, off for the other. */
    var audible: Boolean = true
        set(value) {
            field = value
            if (!released) player.volume = if (value) 1f else 0f
        }

    fun show(c: LiveChannel) {
        shown = c
        info = true
        infoJob?.cancel()
        infoJob = scope.launch {
            delay(INFO_MS)
            info = false
        }
    }

    /** Shows [c] and tunes it now. */
    fun start(c: LiveChannel) = schedule(c, 0)

    /** Shows [next] at once and tunes it once the presses stop. */
    fun surf(next: LiveChannel) = schedule(next, SURF_SETTLE_MS)

    private fun schedule(c: LiveChannel, wait: Long) {
        show(c)
        wanted = c
        if (inFlightChannel != c.id) {
            // A watch on its way for a channel no longer wanted: give it back now,
            // ahead of anything the other half asks for next.
            inFlight?.drop()
            inFlightChannel = null
        }
        tuneJob?.cancel()
        tuneJob = scope.launch {
            delay(wait)
            tuneLock.withLock {
                // Cancelled while it waited for the tune before it: a newer press owns it.
                if (!isActive) return@withLock
                // Already holding it and playing (surfed away and back): nothing to do.
                val again = watching?.first == c.id && watchingSmall == small && problem == null
                if (!released && wanted == c && !again) withContext(NonCancellable) { tune(c) }
            }
        }
    }

    private suspend fun tune(c: LiveChannel) {
        // Stop the old channel's picture and fetches first: once given back it is
        // free for the other half, and a fetch would make this TV its viewer again.
        player.stop()
        player.clearMediaItems()
        leave()
        problem = null
        tuning = true
        val want = small
        val ticket = requests.watch(c.id, want)
        inFlight = ticket
        inFlightChannel = c.id
        try {
            val w = try {
                ticket.await()
            } finally {
                inFlight = null
                inFlightChannel = null
            }
            // Closed, or surfed past, while the server answered: already given back.
            // Surfing past and back to this channel tunes it afresh after this.
            if (released || ticket.isDropped) return
            val url = context.graph.api.absoluteUrl(w.playlist)
            if (wanted != c || url == null) {
                // Moved on while the server answered: give the pull straight back.
                ticket.drop()
                if (url == null && wanted == c) fail("The server sent a stream address this app cannot use.")
                return
            }
            watching = c.id to w.run
            watchingSmall = want
            player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            player.prepare()
            player.playWhenReady = true
        } catch (e: Exception) {
            if (!released && !ticket.isDropped && wanted == c) fail(LiveTv.failure(e, providerName(c)))
        }
    }

    private fun fail(message: String) {
        player.stop()
        tuning = false
        problem = message
    }

    /** Gives this pane's pull back to the server. */
    private fun leave() {
        val (id, run) = watching ?: return
        watching = null
        requests.leave(id, run)
    }

    /** Leaves the channel and frees the player; the pane is done after this. */
    fun release() {
        if (released) return
        released = true
        tuneJob?.cancel()
        infoJob?.cancel()
        inFlight?.drop()
        inFlight = null
        inFlightChannel = null
        // Stop the fetches before the leave goes: one after it would make this TV
        // the channel's viewer again.
        player.release()
        leave()
    }

    private companion object {
        const val TAG = "LivePane"

        /** How long Up and Down presses must stop before the channel shown is tuned. */
        const val SURF_SETTLE_MS = 600L

        /** How long the channel's name and what is on stay on screen. */
        const val INFO_MS = 4000L
    }
}
