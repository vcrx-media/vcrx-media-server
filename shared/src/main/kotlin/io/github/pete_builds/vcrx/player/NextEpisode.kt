package io.github.pete_builds.vcrx.player

/** The settings for going on to the next episode, the same on the TV and on the phone. Pure, so it is unit tested. */
object NextEpisode {
    /** On until the person turns it off. */
    const val AUTO_PLAY = true
    const val COUNTDOWN = 10

    /** The countdowns offered, in the order the pickers list them. */
    val COUNTDOWN_SECONDS = listOf(5, 10, 15, 20, 30)

    /** Seconds of Up Next countdown, or null for no countdown (the next episode waits for Play). */
    fun countdownSeconds(autoPlayNext: Boolean, seconds: Int): Int? =
        if (autoPlayNext) seconds.coerceIn(MIN_COUNTDOWN, MAX_COUNTDOWN) else null

    private const val MIN_COUNTDOWN = 3
    private const val MAX_COUNTDOWN = 60
}
