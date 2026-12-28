package io.github.pete_builds.vcrx.dlna

/**
 * Who gets Home network (other DLNA servers), the same rule on the TV and the
 * phone: an account or an adult household profile, once the server has said
 * who this is. Fails closed: while that is unknown (offline, not yet asked,
 * the profile list unreadable) Home network is not offered. Kid profiles
 * never get it, nor any profile or account whose content is limited by a
 * rating cap or a label allow list (GET /me content_limited), since another
 * server's files carry no ratings or labels for VCRX to check. An invited
 * device is a guest of VCRX only.
 */
object HomeNetworkAccess {
    /**
     * [known]: the server answered who this is in this session. [invited]: an
     * invited device. [kid]: whether this session's profile is a kid's, null
     * while unknown ([kidOf]). [limited]: GET /me says a rating cap or an
     * allow list limits what this session sees.
     */
    fun allowed(known: Boolean, invited: Boolean, kid: Boolean?, limited: Boolean): Boolean =
        known && !invited && kid == false && !limited

    /** What a Home network screen shows on this visit: its content only when [Allowed]. */
    enum class Visit { Checking, Allowed, Refused, Unconfirmed }

    /** From the server's answer on this visit; [answer] is null when there was none, which is never a yes. */
    fun visit(answer: Boolean?): Visit = when (answer) {
        true -> Visit.Allowed
        false -> Visit.Refused
        null -> Visit.Unconfirmed
    }

    /**
     * Whether this session is a kid profile, from GET /api/v1/profiles:
     * [kids] maps each household profile's id to its kid flag, [currentId] is
     * the profile the server says this device is, else [userId] from GET /me.
     * An account outside the household is no kid. Null when the list could not
     * be read or nobody is known.
     */
    fun kidOf(kids: Map<Long, Boolean>?, currentId: Long?, userId: Long?): Boolean? {
        if (kids == null) return null
        val id = currentId ?: userId ?: return null
        return kids[id] ?: false
    }

    /**
     * Whether the phone's player resolves a Home network media id for a
     * controller: only for the app's own screens ([controllerPackage] is
     * [ownPackage]), never Android Auto or another app, and only while the
     * session may have Home network at all.
     */
    fun mayPlay(controllerPackage: String, ownPackage: String, allowed: Boolean): Boolean =
        allowed && controllerPackage == ownPackage

    /**
     * Whether a player's queue ([mediaIds] and item addresses) holds a Home
     * network file, so a change of profile or a sign-out must stop it: the
     * next person may be a kid, or not signed in at all.
     */
    fun holdsHomeNetwork(mediaIds: List<String>): Boolean = mediaIds.any { it.startsWith("dlna:") || DlnaUri.isMarked(it) }
}
