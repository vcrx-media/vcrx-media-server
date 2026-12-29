package io.github.pete_builds.vcrx.mobile.cast

import io.github.pete_builds.vcrx.net.CastTicket
import io.github.pete_builds.vcrx.net.ConvertedStart
import io.github.pete_builds.vcrx.net.PlaybackSession
import io.github.pete_builds.vcrx.net.SubtitleSource
import io.github.pete_builds.vcrx.player.StreamKinds
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl

/** What a Cast device is asked to play. Every address holds the session's ticket. */
class CastMedia(
    val url: String,
    val mimeType: String,
    val hls: Boolean,
    /** Where the stream starts in the film: 0 for the file itself. */
    val startMs: Long,
    /** Where to begin, counted in the stream. */
    val positionMs: Long,
    /** The length of the stream. */
    val durationMs: Long?,
    val title: String,
    val line: String?,
    val pictureUrl: String,
    val subtitles: List<Subtitle>,
) {
    /** [id] is the number the device knows it by. */
    data class Subtitle(val id: Int, val trackId: Long, val url: String, val name: String, val language: String)

    /** Google's MediaInformation. */
    fun information(): JsonObject = buildJsonObject {
        put("contentId", url)
        put("contentType", mimeType)
        put("streamType", "BUFFERED")
        durationMs?.let { put("duration", it / 1000.0) }
        if (hls) {
            // The device expects MPEG-TS unless told; VCRX makes fragmented MP4.
            put("hlsSegmentFormat", "fmp4")
            put("hlsVideoSegmentFormat", "fmp4")
        }
        putJsonObject("metadata") {
            put("metadataType", 0)
            put("title", title)
            line?.let { put("subtitle", it) }
            putJsonArray("images") { addJsonObject { put("url", pictureUrl) } }
        }
        putJsonArray("tracks") {
            for (s in subtitles) addJsonObject {
                put("trackId", s.id)
                put("type", "TEXT")
                put("subtype", "SUBTITLES")
                put("trackContentId", s.url)
                put("trackContentType", "text/vtt")
                put("name", s.name)
                put("language", s.language)
            }
        }
    }

    companion object {
        /**
         * [session] as the device reads it from [server], an address the device can reach.
         * [start] is the seek endpoint's answer for [positionMs] when the session is
         * converted, else null. [subtitles] are those of the session's text tracks that the
         * server has ready: one it is still reading out of the file would show nothing.
         */
        fun of(
            session: PlaybackSession,
            ticket: CastTicket,
            server: HttpUrl,
            start: ConvertedStart?,
            positionMs: Long,
            title: String,
            line: String?,
            subtitles: List<SubtitleSource>,
        ): CastMedia {
            val hls = session.stream.protocol == StreamKinds.HLS
            val own = "/api/v1/playback/sessions/${session.sessionId}/"
            val stream = when {
                !hls && session.stream.protocol == StreamKinds.PROGRESSIVE -> "/file"
                hls && start != null && start.url.startsWith(own) -> "/" + start.url.removePrefix(own)
                else -> throw CastException("This server's stream cannot be played on a Cast device.")
            }
            fun address(path: String): String =
                server.resolve(ticket.baseUrl + path)?.takeIf { it.host == server.host && it.port == server.port && it.scheme == server.scheme }?.toString()
                    ?: throw CastException("The server's answer could not be read.")
            val from = if (hls) start!!.startMs.coerceAtLeast(0) else 0
            return CastMedia(
                url = address(stream),
                mimeType = if (hls) "application/vnd.apple.mpegurl" else session.stream.mimeType ?: "video/mp4",
                hls = hls,
                startMs = from,
                positionMs = (positionMs - from).coerceAtLeast(0),
                durationMs = session.version.durationMs?.takeIf { it > from }?.minus(from),
                title = title,
                line = line,
                pictureUrl = address("/artwork/poster?width=480"),
                subtitles = subtitles.mapIndexed { i, s ->
                    val name = s.title?.takeIf(String::isNotBlank) ?: s.language ?: "Subtitles ${i + 1}"
                    Subtitle(i + 1, s.trackId, address("/subtitles/${s.trackId}?start_ms=$from"), name, s.language ?: "und")
                },
            )
        }
    }
}
