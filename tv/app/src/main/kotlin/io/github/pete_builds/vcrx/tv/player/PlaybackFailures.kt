package io.github.pete_builds.vcrx.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.BUSY_MESSAGE
import io.github.pete_builds.vcrx.net.httpError
import io.github.pete_builds.vcrx.net.isBusy
import io.github.pete_builds.vcrx.net.streamRefusal
import kotlinx.serialization.json.Json

/** The screen for a failure to start playback, or to find where a converted stream starts. */
fun phaseFor(error: ApiException, friend: Friend? = null, playing: Boolean = false): Phase = when {
    friend != null && playing && error is ApiException.Http && error.status == 404 -> friendStreamGone(friend)
    friend != null && error is ApiException.Http -> friendRefusal(friend, error.status, error.code)
    friend != null && error is ApiException.BadResponse -> Phase.Failed("${friend.name} could not play this.", unreachable = false)
    error is ApiException.Http && (error.status == 403 || error.status == 422) -> Phase.Refused(error.message.orEmpty())
    isBusy(error) -> Phase.Failed(BUSY_MESSAGE, unreachable = false, busy = true)
    isTerminated(error) ->
        Phase.Failed("Playback was stopped on the server: ${error.message.orEmpty()}", unreachable = false)
    error is ApiException.Unreachable -> Phase.Failed(error.message.orEmpty(), unreachable = true)
    else -> Phase.Failed(error.message.orEmpty(), unreachable = false)
}

/** The screen for an HTTP error on the stream itself, mid-play. The message is [streamRefusal]'s. */
fun streamFailure(status: Int, body: ByteArray?, json: Json, friend: Friend? = null): Phase.Failed {
    // A 401 is this server's own, such as a lent tape that came back.
    val error = if (friend == null) null else httpError(status, body?.toString(Charsets.UTF_8), json) as? ApiException.Http
    if (friend == null || error == null) return ownStreamFailure(status, body, json)
    // This is only asked about a stream that was already playing.
    if (error.status == 404) return friendStreamGone(friend)
    return when (val phase = friendRefusal(friend, error.status, error.code)) {
        is Phase.Failed -> phase
        else -> Phase.Failed((phase as Phase.Refused).message, unreachable = false)
    }
}

private fun ownStreamFailure(status: Int, body: ByteArray?, json: Json): Phase.Failed = Phase.Failed(
    streamRefusal(status, body, json),
    unreachable = false,
    busy = isBusy(httpError(status, body?.toString(Charsets.UTF_8), json)),
)

/** The screen for an error from the player itself. [homeNetwork]: the file is another media server's. */
@OptIn(UnstableApi::class)
fun playerFailure(error: PlaybackException, homeNetwork: Boolean, friend: Friend?, json: Json): Phase.Failed {
    val http = httpAnswer(error)
    val disconnected = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    return when {
        homeNetwork && http != null -> Phase.Failed("The media server answered ${http.responseCode}.", false)
        homeNetwork && disconnected -> Phase.Failed("Lost the connection to the media server.", false)
        http != null -> streamFailure(http.responseCode, http.responseBody, json, friend)
        disconnected -> Phase.Failed("Lost the connection to the server.", false)
        else -> Phase.Failed("Playback failed: ${error.errorCodeName}. ${error.message.orEmpty()}".trim(), false)
    }
}

/** The server ended the session on purpose, such as an admin's Stop: nothing may bring it back. */
@OptIn(UnstableApi::class)
fun stoppedByServer(error: PlaybackException, json: Json): Boolean {
    val http = httpAnswer(error) ?: return false
    return isTerminated(httpError(http.responseCode, http.responseBody.toString(Charsets.UTF_8), json))
}

fun isTerminated(error: ApiException): Boolean = error is ApiException.Http && error.code == "session_terminated"

@OptIn(UnstableApi::class)
private fun httpAnswer(error: PlaybackException): HttpDataSource.InvalidResponseCodeException? =
    generateSequence(error.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
