// What playing from a friend's server changes. Pure but for [itemFrom], so it is unit tested.
package io.github.pete_builds.vcrx.tv.player

import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.BUSY
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.tv.ui.components.episodeCode

/** The friend's server a playback is from. */
data class Friend(val peerId: Long, val name: String)

/** The item's details, from the server it is on: ids are each server's own. */
suspend fun ServerApi.itemFrom(friend: Friend?, itemId: Long): Item =
    if (friend == null) item(itemId) else peerItem(friend.peerId, itemId)

/** What Up next plays: the next episode, on the same server as this one. */
data class NextPlay(val itemId: Long, val friend: Friend?, val title: String)

fun nextPlay(next: Item, current: Friend?): NextPlay =
    NextPlay(next.id, current, listOfNotNull(next.showTitle, episodeCode(next), next.title).joinToString("  "))

/** A friend's ids are another server's, and a home network file has none, so no choice is kept under them. */
fun keepsSubtitleChoices(dlna: Boolean, friend: Friend?): Boolean = !dlna && friend == null

/**
 * The screen for a refusal that came from [friend]'s server, in this app's own
 * words: what their server says is never shown as if this one said it.
 */
fun friendRefusal(friend: Friend, status: Int, code: String): Phase = when {
    code == "session_terminated" -> Phase.Failed("Playback from ${friend.name} was stopped.", unreachable = false)
    status == 403 || status == 422 -> Phase.Refused("${friend.name} will not play this here.")
    status == 503 && code == BUSY -> Phase.Failed("${friend.name} is busy. Try again shortly.", unreachable = false, busy = true)
    else -> Phase.Failed("${friend.name} could not play this (HTTP $status).", unreachable = false)
}

/** [error] for a friend's page: our own words, but for what is this server's to say. */
fun friendError(error: ApiException, name: String): ApiException = when (error) {
    is ApiException.Unreachable, is ApiException.Unauthorized -> error
    is ApiException.Http -> ApiException.Http(error.status, error.code, "$name could not show this (HTTP ${error.status}).")
    else -> ApiException.BadResponse("$name sent an answer this app cannot read.")
}
