package io.github.pete_builds.vcrx.remote

import io.github.pete_builds.vcrx.net.Item
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * What travels between a phone, the server and a TV for the phone remote. The
 * protocol, and every rule behind it, is docs/REMOTE-CONTROL.md.
 */

/** The command types; a device's [RemoteDevice.can] lists the ones it takes now. */
object RemoteType {
    const val OPEN = "open"
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val STOP = "stop"
    const val SEEK = "seek"
    const val SEEK_BY = "seek_by"
    const val NEXT = "next"
    const val SKIP = "skip"
    const val AUDIO = "audio"
    const val SUBTITLE = "subtitle"
    const val KEY = "key"
    const val TEXT = "text"
    const val VOLUME = "volume"
}

@Serializable
data class RemoteTrack(val id: String, val label: String = "", val selected: Boolean = false)

@Serializable
data class RemoteVolume(val level: Int, val muted: Boolean = false)

/** Every TV this device is paired with; [now] is the server's clock. */
@Serializable
data class RemoteDevices(val now: Long, val devices: List<RemoteDevice> = emptyList())

@Serializable
data class RemoteDevice(
    val id: Long,
    val name: String = "",
    val profile: String = "",
    val online: Boolean = false,
    val can: List<String> = emptyList(),
    /** Null when the TV cannot set its volume. */
    val volume: RemoteVolume? = null,
    /** Null when nothing plays. */
    val playback: RemotePlayback? = null,
) {
    /** Whether to offer moving what it plays: that ends with a stop here, or both would play. */
    val movable: Boolean get() = playback?.item != null && RemoteType.STOP in can
}

/**
 * What a TV plays. [item] is null for a title this account may not see and for
 * anything that is not a movie or an episode: "Something is playing".
 */
@Serializable
data class RemotePlayback(
    val id: String,
    val state: String = "playing",
    val item: Item? = null,
    @SerialName("position_ms") val positionMs: Long? = null,
    @SerialName("position_at") val positionAt: Long? = null,
    @SerialName("duration_ms") val durationMs: Long? = null,
    val audio: List<RemoteTrack> = emptyList(),
    val subtitles: List<RemoteTrack> = emptyList(),
    val skip: String = "",
    /** It plays alone, and stays so when it is moved here. */
    @SerialName("just_this") val justThis: Boolean = false,
) {
    /** Where it is at [serverNow], from the TV's last report. */
    fun positionAt(serverNow: Long): Long? {
        val at = positionMs ?: return null
        val ran = if (state == "playing" && positionAt != null) (serverNow - positionAt).coerceAtLeast(0) else 0
        return (at + ran).coerceAtMost(durationMs?.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }
}

/** A command, both as the phone sends it and as the TV gets it. */
@Serializable
data class RemoteCommand(
    val type: String,
    val id: String = "",
    @SerialName("expires_at") val expiresAt: Long = 0,
    @SerialName("playback_id") val playbackId: String? = null,
    @SerialName("item_id") val itemId: Long? = null,
    @SerialName("position_ms") val positionMs: Long? = null,
    @SerialName("offset_ms") val offsetMs: Long? = null,
    /** An empty one turns subtitles off. */
    @SerialName("track_id") val trackId: String? = null,
    val key: String? = null,
    val text: String? = null,
    val level: Int? = null,
    val muted: Boolean? = null,
    /** With open: nothing starts by itself before or after the title. Never false: an older server refuses the field. */
    @SerialName("just_this") val justThis: Boolean? = null,
)

/** What a TV is doing, as it reports it. It never sends a title. */
@Serializable
data class TvStatus(
    /** Only what the TV can do now; the server refuses the rest. */
    val can: List<String>,
    val volume: RemoteVolume? = null,
    val playback: TvPlayback? = null,
)

@Serializable
data class TvPlayback(
    /** New for each playback the TV starts, the next episode included. */
    val id: String,
    /** The VCRX playback session; null for music, live TV and other servers. */
    @SerialName("session_id") val sessionId: String? = null,
    val state: String = "playing",
    @SerialName("position_ms") val positionMs: Long = 0,
    @SerialName("duration_ms") val durationMs: Long = 0,
    val audio: List<RemoteTrack> = emptyList(),
    val subtitles: List<RemoteTrack> = emptyList(),
    /** "intro" or "credits" while the TV offers to skip it. */
    val skip: String = "",
    /** What the command that opened it said, never false, as there. */
    @SerialName("just_this") val justThis: Boolean? = null,
)

/** A phone paired with this TV. */
@Serializable
data class RemotePhone(
    val id: Long,
    val name: String = "",
    val user: String = "",
    @SerialName("paired_at") val pairedAt: Long = 0,
)

/** The code a TV shows; [url] is what the QR code says. */
@Serializable
data class TvCode(
    val code: String,
    val url: String = "",
    @SerialName("qr_png") val qrPng: String = "",
    @SerialName("expires_in") val expiresIn: Int = 300,
)
