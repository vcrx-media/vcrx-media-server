// How this app's client is wired for friends' servers.
package io.github.pete_builds.vcrx.net

import io.github.pete_builds.vcrx.data.FriendSessions
import java.util.concurrent.TimeUnit
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/** The event sender's view of the sessions [api] has open on friends' servers. */
fun friendSessions(api: ServerApi): FriendSessions = object : FriendSessions {
    override fun peerOf(sessionId: String): Long? = api.peerOf(sessionId)

    override suspend fun post(peerId: Long, sessionId: String, event: PlaybackEvent) = api.postEvent(sessionId, event, peerId)
}

/** The places friends' pictures may take at once. */
private const val FRIEND_PICTURES = 2
private const val FRIEND_PICTURE_SECONDS = 5L

/**
 * [base] for friends' pictures: the same sign-in and connections, but a queue of
 * its own and a short time limit. They are relayed by this server, so in the
 * shared queue a slow friend would hold up everything else asked of it.
 */
fun friendImageClient(base: OkHttpClient): OkHttpClient = base.newBuilder()
    .dispatcher(
        Dispatcher().apply {
            maxRequests = FRIEND_PICTURES
            maxRequestsPerHost = FRIEND_PICTURES
        },
    )
    .callTimeout(FRIEND_PICTURE_SECONDS, TimeUnit.SECONDS)
    .build()
