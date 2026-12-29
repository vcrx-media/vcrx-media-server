package io.github.pete_builds.vcrx.mobile.ui

/**
 * A finger on the position bar. The TV may start another episode meanwhile: where
 * the finger lets go was then meant for the one before, and goes to neither.
 */
class Scrub {
    private var meant: String? = null
    private var at = 0f

    /** The finger is at [to] while [playbackId] plays. The first call says what the drag is meant for. */
    fun move(playbackId: String, to: Float) {
        if (meant == null) meant = playbackId
        at = to
    }

    /** Where to draw the thumb, null when no finger holds it for [playbackId]. */
    fun shown(playbackId: String): Float? = at.takeIf { meant == playbackId }

    /** Where to go in [playbackId], null when the drag was not meant for it. */
    fun release(playbackId: String): Float? = shown(playbackId).also { meant = null }
}
