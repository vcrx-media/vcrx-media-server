package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.dlna.LanHosts
import io.github.pete_builds.vcrx.net.ApiException
import io.github.pete_builds.vcrx.net.ConvertedStart
import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.PlaybackEvent
import io.github.pete_builds.vcrx.net.PlaybackRequest
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.ServerApi
import io.github.pete_builds.vcrx.net.SubtitleAnswer
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.player.StreamKinds
import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A title made ready for a Cast device: the phone's own open session, and what the device is given of it. */
class CastStart(
    val session: PlaybackSession,
    val media: CastMedia,
    /**
     * The same title from another place, for a stream that cannot be moved in, with the audio
     * track of stream index [audio], or the default one. Null: the device plays the file itself.
     */
    val from: (suspend (positionMs: Long, audio: Int?) -> CastMedia)?,
) {
    companion object {
        /**
         * Opens a session for [item] that a device of this [model] can play, from [fromMs] or
         * the saved place. When anything fails after that, the session is ended again.
         */
        suspend fun of(api: ServerApi, server: HttpUrl, item: Item, model: String, fromMs: Long? = null): CastStart {
            val session = api.startPlayback(PlaybackRequest(itemId = item.id, startPositionMs = fromMs, capabilities = CastProfiles.of(model)))
            var done = false
            try {
                val at = fromMs ?: session.resumePositionMs
                val ticket = try {
                    api.castTicket(session.sessionId)
                } catch (e: ApiException.Http) {
                    if (e.status == 404) throw CastException("Your server is too old for Cast. Ask the person who runs it to update it.", e)
                    throw e
                }
                val subtitles = session.webVttSubtitles.filter { ready(api, it) }
                fun media(start: ConvertedStart?, positionMs: Long) = CastMedia.of(
                    session, ticket, server, start, positionMs,
                    title = item.showTitle ?: item.title,
                    line = if (item.showTitle != null) item.title else item.year?.toString(),
                    subtitles = subtitles,
                )
                val converted: (suspend (Long, Int?) -> CastMedia)? = if (session.stream.protocol != StreamKinds.HLS) {
                    null
                } else {
                    { to, audio -> media(api.convertedStart(StreamKinds.withAudio(StreamKinds.seekPath(session), audio), to), to) }
                }
                val media = converted?.invoke(at, null) ?: media(null, at)
                done = true
                return CastStart(session, media, converted)
            } finally {
                if (!done) withContext(NonCancellable) { end(api, session) }
            }
        }

        /** Ends a session that played nothing, leaving the saved place as it was. */
        suspend fun end(api: ServerApi, session: PlaybackSession) {
            try {
                api.postEvent(session.sessionId, PlaybackEvent(type = "stop", positionMs = session.resumePositionMs, durationMs = session.version.durationMs))
            } catch (_: ApiException) {
                // The server closes a session by itself when nothing is heard of it.
            }
        }

        private suspend fun ready(api: ServerApi, subtitle: SubtitleSource): Boolean = !subtitle.embedded || try {
            api.subtitle(subtitle.url) is SubtitleAnswer.Ready
        } catch (_: ApiException) {
            false
        }

        /**
         * The address in [serverUrl] as a Cast device can use it. A device looks names up by
         * itself, often not at the home's own name server, so a name becomes the address
         * the phone finds for it. With https the name must stay: the certificate is for it.
         */
        suspend fun serverFor(serverUrl: String?, lookUp: (String) -> List<String> = ::addresses): HttpUrl {
            val url = serverUrl?.toHttpUrlOrNull() ?: throw CastException(NOT_HOME)
            if (LanHosts.isLanAddress(url.host)) return url
            val found = try {
                withContext(Dispatchers.IO) { lookUp(url.host) }
            } catch (_: IOException) {
                emptyList()
            }
            val home = found.filter(LanHosts::isLanAddress).minByOrNull { ':' in it } ?: throw CastException(NOT_HOME)
            return if (url.isHttps) url else url.newBuilder().host(home).build()
        }

        private fun addresses(host: String): List<String> = InetAddress.getAllByName(host).mapNotNull { it.hostAddress?.substringBefore('%') }

        private const val NOT_HOME = "A Cast device plays from your server over the home network. Sign in with the server's home address, such as 192.168.1.20:3750."
    }
}
