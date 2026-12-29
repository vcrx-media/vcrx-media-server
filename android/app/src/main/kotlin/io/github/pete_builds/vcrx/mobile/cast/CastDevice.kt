package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.discovery.FoundKind
import io.github.pete_builds.vcrx.dlna.LanHosts
import kotlinx.coroutines.flow.StateFlow

/** A Cast device the phone plays on. Every call returns once the device has answered, or throws [CastException]. */
interface CastDevice {
    val state: StateFlow<CastState>

    /** What is left on the device, for taking it up again after the connection is lost. */
    val left: CastLeft?

    /** Starts [media], in place of whatever the device plays. */
    suspend fun load(media: CastMedia)

    suspend fun play()

    suspend fun pause()

    /** To [positionMs] of the stream it plays. */
    suspend fun seek(positionMs: Long)

    /** Shows the text track [id] of the media, or none. */
    suspend fun showSubtitle(id: Int?)

    /** The device's own volume, 0 to 1. */
    suspend fun setVolume(level: Double)

    /** Ends playback and the player on the device. */
    suspend fun stop()

    /** Lets go of the device, which plays on. */
    fun close()
}

/** Something a person can act on: [message] is shown as it is. */
class CastException(
    message: String,
    cause: Throwable? = null,
    /** The player this was for has gone from the device, so asking again cannot help. */
    val gone: Boolean = false,
) : Exception(message, cause)

data class CastState(
    val phase: Phase = Phase.Connecting,
    /** Where the stream was at [atMs] on the phone's own clock. */
    val positionMs: Long = 0,
    val atMs: Long = 0,
    val durationMs: Long? = null,
    /** The length the device itself gives the stream. Only ever compared with the server's. */
    val saidDurationMs: Long? = null,
    /** 0 to 1; null until the device has said. */
    val volume: Double? = null,
    /** For [Phase.Lost] and [Phase.Failed]. */
    val message: String? = null,
) {
    enum class Phase(val over: Boolean = false) {
        Connecting,
        Ready,
        Buffering,
        Playing,
        Paused,

        /** Played to the end. */
        Finished,

        /** Stopped on the device or by another phone. */
        Stopped(over = true),

        /** The device could not play it. */
        Failed,

        /** No connection. The device may well play on. */
        Lost(over = true),
    }

    /** The device reports only changes, so while it plays the position moves on by the clock. */
    fun positionAt(nowMs: Long): Long {
        val moved = if (phase == Phase.Playing) (nowMs - atMs).coerceAtLeast(0) else 0
        return (positionMs + moved).coerceAtMost(durationMs ?: Long.MAX_VALUE)
    }
}

/** A Cast device found on the home network. */
data class FoundCastDevice(val id: String, val name: String, val model: String, val host: String, val port: Int, val serviceName: String)

/**
 * Which adverts of the service [serviceType] are listed. Anyone on the home network can
 * send one, so the address must be a home network address that is not the phone's
 * own, as for servers and Home network.
 */
object FoundCastDevices : FoundKind<FoundCastDevice> {
    override val serviceType = "_googlecast._tcp"

    override fun fromService(serviceName: String, hosts: List<String>, port: Int, txt: Map<String, ByteArray?>): FoundCastDevice? {
        val attrs = txt.entries.associate { (k, v) -> k.lowercase() to clean(v?.toString(Charsets.UTF_8)) }
        val id = attrs["id"].orEmpty()
        if (id.isEmpty() || port !in 1..65535) return null
        val model = attrs["md"].orEmpty()
        if (model in CastProfiles.SOUND_ONLY) return null
        val host = hosts.map { it.substringBefore('%').trim() }.filter(::mayConnect).minByOrNull { ':' in it } ?: return null
        val name = attrs["fn"].orEmpty().ifEmpty { model }.ifEmpty { "Cast device" }
        return FoundCastDevice(id, name, model, host, port, serviceName)
    }

    override fun add(list: List<FoundCastDevice>, one: FoundCastDevice): List<FoundCastDevice> =
        (list.filter { it.id != one.id } + one).sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, FoundCastDevice::name).thenBy { it.host })

    override fun lost(list: List<FoundCastDevice>, serviceName: String): List<FoundCastDevice> = list.filter { it.serviceName != serviceName }

    fun mayConnect(host: String): Boolean = LanHosts.isLanAddress(host) && !LanHosts.isOwnAddress(host) && !ofOneLink(host)

    /** An IPv6 address that means nothing without the interface it was heard on (fe80::/10). A socket needs both, and only the address is kept. */
    private fun ofOneLink(host: String): Boolean = LanHosts.ipv6(host)?.let { it[0] == 0xfe && (it[1] and 0xc0) == 0x80 } ?: false

    private fun clean(s: String?): String = s.orEmpty().filterNot { it.isISOControl() }.trim().take(64).trim()
}
