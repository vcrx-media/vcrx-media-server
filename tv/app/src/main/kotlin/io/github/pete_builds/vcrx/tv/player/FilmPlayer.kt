package io.github.pete_builds.vcrx.tv.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import io.github.pete_builds.vcrx.dlna.DlnaMediaSourceFactory
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.tv.settings.AudioPrefs
import io.github.pete_builds.vcrx.tv.settings.Languages
import okhttp3.OkHttpClient

/**
 * The Media3 player for films: its decoders, audio output and sources, and the
 * three kinds of thing it opens. Whether it plays is left as it is. [http] carries the sign-in; [dlnaHttp] does not.
 */
@OptIn(UnstableApi::class)
class FilmPlayer(context: Context, http: OkHttpClient, dlnaHttp: OkHttpClient, audio: AudioPrefs, deviceLanguage: String) {
    val player: ExoPlayer
    private val progressive: ProgressiveMediaSource.Factory

    private var sink: DecodingSink? = null

    /** Direct play: the viewer's subtitle delay, applied as the player parses each subtitle track. */
    private val subtitleDelay = SubtitleDelay()

    init {
        val source = DefaultDataSource.Factory(context, OkHttpDataSource.Factory(http))
        val extractors = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
        progressive = ProgressiveMediaSource.Factory(source, extractors)
        val passthrough = audio.passthrough
        val renderers = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink? {
                val output = if (passthrough) {
                    super.buildAudioSink(context, enableFloatOutput, enableAudioTrackPlaybackParams)
                } else {
                    // Settings > Audio > Passthrough off: an output with no context reports only
                    // PCM, so every format is decoded here instead of sent on to a receiver.
                    DefaultAudioSink.Builder(context).setAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(null).build()).build()
                }
                return output?.let(::DecodingSink)?.also { sink = it }
            }
        }
            // Platform decoders and passthrough win; the bundled FFmpeg decodes what they cannot.
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            .setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(context, renderers)
            // A home network file plays as a single file through the DLNA client only
            // (no VCRX sign-in or headers, no playlists).
            .setMediaSourceFactory(DlnaMediaSourceFactory(DefaultMediaSourceFactory(source, extractors, subtitleDelay), dlnaHttp, extractors))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().apply {
            // Subtitles start off and the app turns on the one Settings call for once the
            // file's tracks are known, so no forced or default track flashes up first.
            setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            if (!audio.preferOriginal) {
                Languages.preferred(listOf(audio.language), deviceLanguage).firstOrNull()?.let { setPreferredAudioLanguages(it) }
            }
        }.build()
    }

    /** True when the sound has to be opened again, decoded here or sent on as before, for [speed] to count. */
    fun setSpeed(speed: Float): Boolean {
        player.setPlaybackSpeed(speed)
        return sink?.decodeOnly(speed != 1f) == true
    }

    /** Passthrough sound puts the player back to normal speed, and the sound that replaces it does not change that. */
    fun holdSpeed(speed: Float) {
        if (player.playbackParameters.speed != speed) player.setPlaybackSpeed(speed)
    }

    /** Opens what is playing again at the same place. Not for a converted stream, which cannot be read from the middle. */
    fun reopen() {
        player.stop()
        player.prepare()
    }

    /** The player's own length for what it plays; null until it knows. */
    fun durationMs(): Long? = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }

    /** Plays [created]'s file directly from [uri], at its resume point. [address] makes a subtitle's URL one to open. */
    fun openDirect(created: PlaybackSession, uri: String, address: (String) -> String?) {
        // The viewer's subtitle delay moves these side-loaded tracks and the file's own
        // ones alike (SubtitleDelay). Set before the item, since the player reads it when
        // it creates each track's parser.
        subtitleDelay.offsetMs = created.subtitleOffsetMs
        val subtitles = created.subtitles.mapNotNull { sub ->
            val url = address(sub.url) ?: return@mapNotNull null
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(url))
                .setId("sidecar:${sub.trackId}")
                .setMimeType(sub.mimeType)
                .setLanguage(sub.language)
                .setLabel(sub.title ?: sub.language?.let { TrackLabels.language(it) })
                .setSelectionFlags(if (sub.isForced) C.SELECTION_FLAG_FORCED else 0)
                .build()
        }
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(created.sessionId)
            .setSubtitleConfigurations(subtitles)
            .build()
        player.setMediaItem(item, created.resumePositionMs)
        player.prepare()
    }

    /** Plays a home network file from [uri], marked as one ([io.github.pete_builds.vcrx.dlna.DlnaUri]). */
    fun openHomeNetwork(uri: String, mimeType: String?, startMs: Long) {
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaId("dlna")
            .apply { mimeType?.let { setMimeType(it) } }
            .build()
        player.setMediaItem(item, startMs)
        player.prepare()
    }

    /** Opens one of a converted session's streams. */
    fun openConverted(sessionId: String, uri: String) {
        val item = MediaItem.Builder()
            .setUri(uri)
            .setMediaId(sessionId)
            .setMimeType(MimeTypes.VIDEO_MP4)
            .build()
        player.setMediaSource(progressive.createMediaSource(item))
        player.prepare()
    }
}
