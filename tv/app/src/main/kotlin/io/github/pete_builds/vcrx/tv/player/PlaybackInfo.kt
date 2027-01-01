package io.github.pete_builds.vcrx.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.util.Locale

/** The facts behind Settings > Playback info: what reaches this TV, which for a converted stream is not what is in the file. */
@OptIn(UnstableApi::class)
object PlaybackInfo {
    /** [stream] is the kind of converted stream; null is direct play. */
    fun of(player: ExoPlayer, stream: String?): List<Pair<String, String>> = listOfNotNull(
        "Playing" to (stream ?: "Direct play"),
        player.videoFormat?.let { "Video" to video(it) },
        player.audioFormat?.let { "Audio" to TrackLabels.label(it.buildUpon().setLabel(null).build(), 0) },
        "Loaded ahead" to "${player.totalBufferedDuration / 1_000} s",
        player.videoDecoderCounters?.let { "Dropped frames" to it.droppedBufferCount.toString() },
    )

    fun video(format: Format): String = listOfNotNull(
        format.sampleMimeType?.substringAfter('/')?.let { NAMES[it] ?: it.uppercase() },
        if (format.width > 0 && format.height > 0) "${format.width} x ${format.height}" else null,
        format.frameRate.takeIf { it > 0 }?.let { "${number(it)} fps" },
        format.bitrate.takeIf { it > 0 }?.let { "${number(it / 1_000_000f)} Mbps" },
        when (format.colorInfo?.colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> "HDR10"
            C.COLOR_TRANSFER_HLG -> "HLG"
            else -> null
        },
    ).joinToString("  ")

    /** At most two decimals, and no zeros at the end. */
    private fun number(n: Float): String = String.format(Locale.ROOT, "%.2f", n).trimEnd('0').trimEnd('.')

    private val NAMES = mapOf("avc" to "H.264", "hevc" to "HEVC", "av01" to "AV1", "dolby-vision" to "Dolby Vision", "x-vnd.on2.vp9" to "VP9", "mpeg2" to "MPEG-2")
}
