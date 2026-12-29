package io.github.pete_builds.vcrx.mobile.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import io.github.pete_builds.vcrx.player.BurnSwitch

/** Puts the stream at [url] on screen from [startMs]. Whether it plays is left as it is: a film paused before a seek stays paused. */
internal fun Player.show(url: String, startMs: Long) {
    setMediaItem(MediaItem.fromUri(url), startMs)
    prepare()
}

/**
 * The stream on screen failed, or could not be opened at a new place. True when
 * [burn] takes care of it: a drawn-in subtitle that never played gives way to
 * playing without it. [stopped]: the server ended the session, so nothing may.
 */
internal fun Player.streamGone(burn: BurnSwitch<*>?, stopped: Boolean): Boolean {
    // Or the old stream plays on from its buffer behind the message.
    stop()
    if (stopped) burn?.close()
    if (burn?.failed() == true) return true
    // A pick still waiting must not bring a failed playback back.
    burn?.close()
    return false
}
