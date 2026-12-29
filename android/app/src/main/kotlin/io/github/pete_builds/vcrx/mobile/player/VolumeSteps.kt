package io.github.pete_builds.vcrx.mobile.player

/**
 * The phone's volume keys as levels for a TV. The TV's report comes a moment
 * after each press, so presses in a row count from the last level asked for.
 */
class VolumeSteps {
    private var asked = 0
    private var askedAt: Long? = null

    /** The level to ask for after a press at [now], with the TV at [reported]. Both 0 to 100. */
    fun press(up: Boolean, reported: Int, now: Long): Int {
        val from = askedAt?.let { if (now - it < SETTLED_MS) asked else null } ?: reported
        asked = (from + if (up) STEP else -STEP).coerceIn(0, 100)
        askedAt = now
        return asked
    }

    private companion object {
        const val STEP = 5
        const val SETTLED_MS = 2_000L
    }
}
