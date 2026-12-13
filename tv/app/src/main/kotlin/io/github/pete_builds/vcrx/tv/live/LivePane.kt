package io.github.pete_builds.vcrx.tv.live

import android.content.Context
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One channel on screen: its own player, what it shows, and its pull on the
 * server. The live player holds one, or two side by side in split screen.
 */
@OptIn(UnstableApi::class)
internal class LivePane(private val context: Context, private val scope: CoroutineScope) {
    val player: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(context.graph.httpClient))))
        .build()

    var shown by mutableStateOf<LiveChannel?>(null)
        private set
    var info by mutableStateOf(true)
        private set
    var tuning by mutableStateOf(true)
    var problem by mutableStateOf<String?>(null)

    /** The channel and run this pane holds on the server, if any. */
    var watching: Pair<Long, String>? = null
        private set

    private var tuneJob: Job? = null
    private var infoJob: Job? = null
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
                tuning = false
                problem = "The channel stopped playing. Press Up or Down for another."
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

    /** Shows [next] at once and tunes it once the presses stop. */
    fun surf(next: LiveChannel) {
        show(next)
        tuneJob?.cancel()
        tuneJob = scope.launch {
            delay(SURF_SETTLE_MS)
            tune(next)
        }
    }

    suspend fun tune(c: LiveChannel) {
        if (released) return
        leave()
        problem = null
        tuning = true
        try {
            val w = context.graph.api.liveWatch(c.id)
            val url = context.graph.api.absoluteUrl(w.playlist) ?: error("The server sent a stream address this app cannot use.")
            if (released) {
                // Closed while the server answered: give the pull straight back.
                context.graph.appScope.launch { runCatching { context.graph.api.liveLeave(c.id, w.run) } }
                return
            }
            watching = c.id to w.run
            player.setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            player.prepare()
            player.playWhenReady = true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            if (released) return
            player.stop()
            tuning = false
            problem = LiveTv.failure(e)
        }
    }

    /** Tells the server this pane has left its channel, without waiting for the answer. */
    fun leave() {
        val (id, run) = watching ?: return
        watching = null
        context.graph.appScope.launch { runCatching { context.graph.api.liveLeave(id, run) } }
    }

    /** Leaves the channel and frees the player; the pane is done after this. */
    fun release() {
        if (released) return
        released = true
        tuneJob?.cancel()
        infoJob?.cancel()
        leave()
        player.release()
    }

    private companion object {
        /** How long Up and Down presses must stop before the channel shown is tuned. */
        const val SURF_SETTLE_MS = 600L

        /** How long the channel's name and what is on stay on screen. */
        const val INFO_MS = 4000L
    }
}
