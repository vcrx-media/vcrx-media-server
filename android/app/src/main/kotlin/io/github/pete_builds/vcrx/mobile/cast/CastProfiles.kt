package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.net.AudioCodecCapability
import io.github.pete_builds.vcrx.net.Capabilities
import io.github.pete_builds.vcrx.net.VideoCodecCapability

/**
 * What a Cast device plays, by the model it names, from Google's table of
 * supported media (docs/CAST.md). A device does not say which generation it is,
 * so every model that is not certain gets [safest]: a film may then be converted
 * without need, but it plays. Sound is always stereo AAC, since surround is only
 * passed on to equipment the phone cannot see.
 */
object CastProfiles {
    /** Speakers, which cannot show a film. */
    val SOUND_ONLY = setOf("Chromecast Audio", "Google Home", "Google Home Mini", "Google Nest Mini", "Nest Audio", "Google Cast Group")

    /** H.264 as the first Chromecast plays it. */
    val safest = profile(1920, 1080, h264(1920, 1080, 30.0))

    fun of(model: String): Capabilities = when (model) {
        "Chromecast Ultra" -> profile(3840, 2160, h264(1920, 1080, 60.0), hevc)
        "Google TV Streamer" -> profile(3840, 2160, h264(3840, 2160, 60.0), hevc)
        "Google Nest Hub", "Google Nest Hub Max" -> profile(1280, 720, h264(1280, 720, 30.0))
        else -> safest
    }

    private fun h264(width: Int, height: Int, fps: Double) =
        VideoCodecCapability("h264", listOf("constrained baseline", "main", "high"), maxBitDepth = 8, maxWidth = width, maxHeight = height, maxFps = fps)

    /**
     * 8-bit only, though these models play 10-bit too: the phone cannot see whether the TV
     * behind the device shows HDR, and HDR on one that does not has washed-out colours. The
     * server converts what is left out (what that costs: docs/CAST.md).
     */
    private val hevc = VideoCodecCapability("hevc", listOf("main"), maxBitDepth = 8, maxWidth = 3840, maxHeight = 2160, maxFps = 60.0)

    private fun profile(width: Int, height: Int, vararg video: VideoCodecCapability) = Capabilities(
        containers = listOf("mp4"),
        videoCodecs = video.toList(),
        audioCodecs = listOf(AudioCodecCapability("aac", maxChannels = 2)),
        maxWidth = width,
        maxHeight = height,
        hlsStream = true,
        defaultAudioOnly = true,
    )
}
