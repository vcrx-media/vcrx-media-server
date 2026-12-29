package io.github.pete_builds.vcrx.mobile.player

import io.github.pete_builds.vcrx.remote.RemoteCommand
import io.github.pete_builds.vcrx.remote.RemoteType
import io.github.pete_builds.vcrx.remote.RemoteVolume

/**
 * The phone's volume keys as levels for a TV. The TV's report comes a moment
 * after each press, so presses in a row count from the last level asked for, by a
 * key or on the slider. Quieter is never louder than the TV says it is.
 */
class VolumeSteps {
    private var asked = 0
    private var askedAt: Long? = null

    /**
     * What to send after a press at [now], with the TV at [reported]. A muted TV
     * reports level 0, so louder only brings its sound back, at the level it had.
     */
    fun press(up: Boolean, reported: RemoteVolume, now: Long): RemoteCommand? {
        if (reported.muted) {
            askedAt = null
            return if (up) RemoteCommand(RemoteType.VOLUME, muted = false) else null
        }
        val from = askedAt?.let { if (now - it < SETTLED_MS) asked else null } ?: reported.level
        // Somebody else may have turned the TV down since the last press.
        return ask(if (up) from + STEP else minOf(from - STEP, reported.level), now)
    }

    /** What to send when the slider is let go at [level]: the next press counts from there. */
    fun slide(level: Int, reported: RemoteVolume, now: Long): RemoteCommand =
        ask(level, now).copy(muted = if (reported.muted) false else null)

    private fun ask(level: Int, now: Long): RemoteCommand {
        asked = level.coerceIn(0, 100)
        askedAt = now
        return RemoteCommand(RemoteType.VOLUME, level = asked)
    }

    private companion object {
        const val STEP = 5
        const val SETTLED_MS = 2_000L
    }
}
