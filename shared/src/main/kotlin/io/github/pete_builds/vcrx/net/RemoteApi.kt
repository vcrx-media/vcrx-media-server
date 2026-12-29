package io.github.pete_builds.vcrx.net

import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteDevice
import io.github.pete_builds.vcrx.remote.RemoteDevices
import io.github.pete_builds.vcrx.remote.RemoteTrack
import io.github.pete_builds.vcrx.remote.TvCode
import io.github.pete_builds.vcrx.remote.TvPlayback
import io.github.pete_builds.vcrx.remote.TvStatus
import io.github.pete_builds.vcrx.remote.RemoteVolume
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/*
 * The phone remote's routes (docs/REMOTE-CONTROL.md). RemoteController and
 * RemoteReceiver are what the apps use; these are the calls under them.
 */

internal const val REMOTE_EVENTS = "/api/v1/remote/events"
internal const val TV_EVENTS = "/api/v1/remote/tv/events"

@Serializable
internal data class RemotePairRequest(val code: String)

@Serializable
internal data class RemotePairAnswer(val device: RemoteDevice)

@Serializable
internal data class RemoteTransferRequest(
    val id: String,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("playback_id") val playbackId: String,
    val to: Long,
)

/** Has no default: an answer without it is not the server's word that the title moved. */
@Serializable
internal data class RemoteTransferAnswer(@SerialName("source_stopped") val sourceStopped: Boolean)

@Serializable
internal data class TvReport(
    val connection: String,
    val seq: Long,
    val can: List<String>,
    val volume: RemoteVolume?,
    val playback: TvPlayback?,
)

@Serializable
internal data class TvResultRequest(val id: String, val ok: Boolean)

/** Pairs this device with the TV showing [code]. */
suspend fun ServerApi.remotePair(code: String): RemoteDevice =
    send(post("/api/v1/remote/pair", RemotePairRequest(code), RemotePairRequest.serializer()), RemotePairAnswer.serializer()).device

suspend fun ServerApi.remoteDevices(): RemoteDevices = get("/api/v1/remote/devices", RemoteDevices.serializer())

suspend fun ServerApi.remoteUnpair(deviceId: Long) = remove("/api/v1/remote/devices/$deviceId")

/** [only] is the one status that counts as done; without it any 2xx does. */
internal suspend fun ServerApi.remoteCommand(deviceId: Long, command: RemoteCommand, only: Int? = null) =
    send<Unit>(post("/api/v1/remote/devices/$deviceId/commands", command, RemoteCommand.serializer()), null, only = only)

internal suspend fun ServerApi.remoteTransfer(from: Long, request: RemoteTransferRequest): RemoteTransferAnswer =
    send(post("/api/v1/remote/devices/$from/transfer", request, RemoteTransferRequest.serializer()), RemoteTransferAnswer.serializer())

internal suspend fun ServerApi.tvReport(connection: String, seq: Long, status: TvStatus) = send<Unit>(
    put("/api/v1/remote/tv/state", TvReport(connection, seq, status.can, status.volume, status.playback), TvReport.serializer()),
    null,
)

internal suspend fun ServerApi.tvResult(commandId: String, ok: Boolean) =
    send<Unit>(post("/api/v1/remote/tv/results", TvResultRequest(commandId, ok), TvResultRequest.serializer()), null)

/** A code for this TV to show. It replaces the last one. */
suspend fun ServerApi.tvCode(): TvCode =
    send(Request.Builder().url(url("/api/v1/remote/tv/code")).post(ByteArray(0).toRequestBody(null)).build(), TvCode.serializer())

/** The TV stopped showing its code. */
suspend fun ServerApi.tvDropCode() = remove("/api/v1/remote/tv/code")

suspend fun ServerApi.tvRemovePhone(pairingId: Long) = remove("/api/v1/remote/tv/phones/$pairingId")

/** Turns remote control of this TV off at once. Pairings stay for when it is on again. */
suspend fun ServerApi.tvRemoteOff() = remove("/api/v1/remote/tv")

private suspend fun ServerApi.remove(path: String) = send<Unit>(Request.Builder().url(url(path)).delete().build(), null)
