// How friends' titles are worded and placed. Pure, so it is unit tested.
package io.github.pete_builds.vcrx.tv.ui.friends

import io.github.pete_builds.vcrx.net.Item
import io.github.pete_builds.vcrx.net.Peer
import io.github.pete_builds.vcrx.net.PeerTitle
import io.github.pete_builds.vcrx.net.PeersHome
import io.github.pete_builds.vcrx.net.Version

object Friends {
    /**
     * A friend's lists with repeats dropped: their ids key the rows on screen,
     * and a row that holds a key twice crashes.
     */
    fun tidy(home: PeersHome): PeersHome =
        PeersHome(home.peers.distinctBy { it.id }, home.items.distinctBy { it.peerId to it.id })

    fun tidy(children: List<Item>): List<Item> = children.distinctBy { it.id }

    /** The title the hero shows, as [home] now has it; null once it is gone. */
    fun stillThere(hero: PeerTitle?, home: PeersHome?): PeerTitle? =
        hero?.let { h -> home?.items?.firstOrNull { key(it) == key(h) } }

    /** What a version's chip says: with the codec, as on the web, so two of one resolution differ. */
    fun versionName(v: Version, index: Int): String =
        listOfNotNull(v.resolution, v.label, v.videoCodec?.uppercase()).filter { it.isNotBlank() }.joinToString(" ")
            .ifEmpty { "Version ${index + 1}" }

    /** A friend slower than the server waits for reads "not answering yet"; it is worth one more ask. */
    fun askAgain(home: PeersHome): Boolean = home.peers.any { it.state == "checking" }

    /** A card's key in its row. */
    fun key(t: PeerTitle): String = "${t.peerId}:${t.id}"

    /**
     * The version to ask for: the one the person picked, else none, so the
     * server chooses one this TV can play directly. [best] is for display only.
     */
    fun asked(versions: List<Version>, picked: Long?): Long? = picked?.takeIf { id -> versions.any { it.id == id } }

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

    /** [problems] in the one line Home has for them: the first, and how many more there are. */
    fun problemLine(peers: List<Peer>): String? {
        val all = problems(peers)
        return when (all.size) {
            0 -> null
            1 -> all[0]
            else -> "${all.size} friends' servers have a problem: ${all[0]}, and ${all.size - 1} more"
        }
    }

    /**
     * A title's place in focus. A friend's ids are its own, so they would collide
     * with this server's; these are negative, one per friend and title, and
     * never -1, which means no title.
     */
    fun focusId(peerId: Long, itemId: Long): Long = -((peerId shl 40) or itemId)

    fun focusId(t: PeerTitle): Long = focusId(t.peerId, t.id)

    /** The version the page describes while none is picked: the highest resolution the viewer was given. */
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
