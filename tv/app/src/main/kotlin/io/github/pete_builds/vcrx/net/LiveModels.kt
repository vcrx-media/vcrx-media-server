package io.github.pete_builds.vcrx.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A guide entry. Times are Unix milliseconds. */
@Serializable
data class LiveProgram(
    val start: Long,
    val stop: Long,
    val title: String,
    @SerialName("sub_title") val subTitle: String? = null,
    val description: String? = null,
    val categories: List<String> = emptyList(),
    val episode: String? = null,
    /** The guide has a picture for it: [ServerApi.liveArtUrl]. Older servers leave it out. */
    @SerialName("has_art") val hasArt: Boolean = false,
)

/** An IPTV channel as GET /live/channels lists it: never its stream URL. */
@Serializable
data class LiveChannel(
    val id: Long,
    val number: String? = null,
    val name: String,
    val group: String? = null,
    @SerialName("has_logo") val hasLogo: Boolean = false,
    val now: LiveProgram? = null,
    val next: LiveProgram? = null,
    /** The provider it comes from, one of [LiveChannelsResponse.providers]; null from an older server. */
    @SerialName("provider_id") val providerId: Long? = null,
)

/** An IPTV provider as viewers see it: its name and how many of its channels may play at once (0: no limit). */
@Serializable
data class LiveProvider(
    val id: Long,
    val name: String,
    @SerialName("max_streams") val maxStreams: Int = 0,
)

@Serializable
data class LiveChannelsResponse(
    val channels: List<LiveChannel> = emptyList(),
    val providers: List<LiveProvider> = emptyList(),
)

/** One channel's programmes in a GET /live/guide answer. */
@Serializable
data class LiveGuideChannel(val id: Long, val programs: List<LiveProgram> = emptyList())

@Serializable
data class LiveGuideResponse(val channels: List<LiveGuideChannel> = emptyList())

/** POST /live/channels/{id}/watch: the server's own live HLS playlist. */
@Serializable
data class LiveWatch(val run: String, val playlist: String)
