package io.github.pete_builds.vcrx.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink

/**
 * An audio output that can be told to take decoded sound only. Sound sent on to a
 * receiver undecoded (passthrough) cannot be played faster or slower, and Media3 then
 * keeps the whole film at normal speed, so any other speed needs it decoded here.
 */
@OptIn(UnstableApi::class)
class DecodingSink(sink: AudioSink) : ForwardingAudioSink(sink) {
    @Volatile
    private var decodedOnly = false

    /** The output said yes to a format it would pass on undecoded. */
    @Volatile
    private var passesOn = false

    /** True when the tracks have to be chosen again for this to count. */
    fun decodeOnly(on: Boolean): Boolean {
        if (on == decodedOnly) return false
        decodedOnly = on
        return passesOn
    }

    override fun supportsFormat(format: Format): Boolean = getFormatSupport(format) != AudioSink.SINK_FORMAT_UNSUPPORTED

    override fun getFormatSupport(format: Format): Int {
        val support = super.getFormatSupport(format)
        if (format.sampleMimeType == MimeTypes.AUDIO_RAW || support == AudioSink.SINK_FORMAT_UNSUPPORTED) return support
        passesOn = true
        return if (decodedOnly) AudioSink.SINK_FORMAT_UNSUPPORTED else support
    }
}
