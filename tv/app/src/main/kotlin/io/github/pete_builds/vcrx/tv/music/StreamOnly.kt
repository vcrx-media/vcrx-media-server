package io.github.pete_builds.vcrx.tv.music

import io.github.pete_builds.vcrx.music.ListenSessions
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.tv.AppGraph

/** Whether this TV is stream only: an invited device ([ListenSessions.streamOnly]). */
suspend fun streamOnly(graph: AppGraph): Boolean {
    val me = try {
        graph.api.me()
    } catch (_: ApiException) {
        null
    }
    return ListenSessions.streamOnly(me, graph.tokens.isInvitedDevice)
}

/** Closes the listens opened ahead for files that never played, through [close]. */
fun closeUnplayed(listens: ListenSessions, close: (String) -> Unit) {
    listens.drain().forEach(close)
}
