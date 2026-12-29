package io.github.pete_builds.vcrx.tv.player

/** What the Up Next screen works out before it draws. */
object UpNextText {
    /**
     * The episode's description as one run of text, so a paragraph break does not
     * spend one of the two lines it is given. Empty when there is none.
     */
    fun description(overview: String?): String = overview.orEmpty().split(SPACE).filter { it.isNotEmpty() }.joinToString(" ")

    /**
     * How full the countdown bar is by the end of the current second: null with no
     * countdown (auto-play off), 1 in its last second.
     */
    fun filled(secondsLeft: Int?, ofSeconds: Int?): Float? {
        if (secondsLeft == null || ofSeconds == null || ofSeconds <= 0) return null
        return ((ofSeconds - secondsLeft + 1).toFloat() / ofSeconds).coerceIn(0f, 1f)
    }

    /** Under the title, when the next episode waits because of who the first was picked for. */
    const val WAITS = "The next episode does not start by itself, because this one was picked for everyone watching."

    private val SPACE = Regex("\\s+")
}
