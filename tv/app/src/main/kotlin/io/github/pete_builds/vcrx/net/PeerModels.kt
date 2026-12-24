package io.github.pete_builds.vcrx.net

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A friend's server as GET /peers/home reports it. */
@Serializable
data class Peer(
    val id: Long,
    val name: String,
    /** online, offline, checking, bad_answer, unlinked or token_unreadable. */
    val state: String = "online",
)

/** One of the newest titles a friend's server shares; [id] is its id there. */
@Serializable
data class PeerTitle(
    val id: Long,
    val kind: String,
    val title: String,
    val year: Int? = null,
    val resolution: String? = null,
    @SerialName("content_rating") val contentRating: String? = null,
    @SerialName("has_poster") val hasPoster: Boolean = false,
    @SerialName("has_backdrop") val hasBackdrop: Boolean = false,
    @SerialName("peer_id") val peerId: Long,
    @SerialName("peer_name") val peerName: String,
)

@Serializable
data class PeersHome(
    val peers: List<Peer> = emptyList(),
    val items: List<PeerTitle> = emptyList(),
)
