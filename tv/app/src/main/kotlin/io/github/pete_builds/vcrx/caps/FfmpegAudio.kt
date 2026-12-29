package io.github.pete_builds.vcrx.caps

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import io.github.pete_builds.vcrx.net.Capabilities

/** The FFmpeg audio decoders this app carries (the ffmpeg module). The phone app has none: the server converts for it. */
@OptIn(UnstableApi::class)
object FfmpegAudio {
    private const val TAG = "FfmpegAudio"

    /** Null when the native library did not load. Shown in About. */
    fun version(): String? = if (FfmpegLibrary.isAvailable()) FfmpegLibrary.getVersion() else null

    fun codecs(): List<String> {
        if (!FfmpegLibrary.isAvailable()) {
            Log.w(TAG, "FFmpeg extension not loaded; software audio fallback unavailable")
            return emptyList()
        }
        val candidates = listOf(
            MimeTypes.AUDIO_AAC, MimeTypes.AUDIO_MPEG, MimeTypes.AUDIO_AC3, MimeTypes.AUDIO_E_AC3,
            MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD, MimeTypes.AUDIO_VORBIS,
            MimeTypes.AUDIO_OPUS, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_MLAW,
            MimeTypes.AUDIO_ALAW,
        )
        return candidates.filter { FfmpegLibrary.supportsFormat(it) }.mapNotNull { CodecNames.audioCodec(it) }.distinct()
    }
}

/** What this TV can play, its own FFmpeg decoders included. */
fun tvCapabilities(context: Context): Capabilities = CapabilityProbe.probe(context, FfmpegAudio.codecs())
