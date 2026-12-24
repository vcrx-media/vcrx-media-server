// How friends' titles are worded and placed. Pure, so it is unit tested.
package io.github.pete_builds.vcrx.tv.ui.friends

import io.github.pete_builds.vcrx.net.Peer
import io.github.pete_builds.vcrx.net.PeerTitle
import io.github.pete_builds.vcrx.net.Version

object Friends {
    /** Where a friend's title lives, as the web says it: "on Mark's server, 4K". */
    fun source(peerName: String, resolution: String?): String =
        "on $peerName" + resolution?.takeIf { it.isNotBlank() }?.let { ", $it" }.orEmpty()

    /** A line for each friend's server whose titles are missing, and why. */
    fun problems(peers: List<Peer>): List<String> = peers.filter { it.state != "online" }.map {
        val state = when (it.state) {
            "offline" -> "offline"
            "checking" -> "not answering yet"
            "bad_answer" -> "answering badly"
            "unlinked" -> "no longer linked: it ended the link"
            "token_unreadable" -> "linked, but its token cannot be read here"
            else -> it.state
        }
        "${it.name} is $state"
    }

    /**
     * A title's place in focus. A friend's ids are its own, so they would collide
     * with this server's; these are negative, one per friend and title, and
     * clear of -1, which is the IPTV Guide button's.
     */
    fun focusId(peerId: Long, itemId: Long): Long = -((peerId shl 40) or itemId)

    fun focusId(t: PeerTitle): Long = focusId(t.peerId, t.id)

    /** The version Play starts: the highest resolution the viewer was given, as the web picks. */
    fun best(versions: List<Version>): Version? = versions.maxByOrNull { RESOLUTIONS.indexOf(it.resolution) }

    private val RESOLUTIONS = listOf("SD", "480p", "576p", "720p", "1080p", "4K", "8K")

    /**
     * Where the friends' row goes among Home's [rowIds]: after Continue
     * Watching, else after the first row, so a row that arrives late never lands
     * on top of the one in front of the viewer.
     */
    fun rowPosition(rowIds: List<String>): Int {
        val at = rowIds.indexOf("continue_watching")
        return if (at >= 0) at + 1 else minOf(1, rowIds.size)
    }
}
