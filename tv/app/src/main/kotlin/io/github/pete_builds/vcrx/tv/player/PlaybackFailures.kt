package io.github.pete_builds.vcrx.tv.player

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
    error is ApiException.Http && error.code == "session_terminated" ->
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
