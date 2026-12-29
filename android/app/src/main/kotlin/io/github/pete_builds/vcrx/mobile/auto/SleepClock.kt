package io.github.pete_builds.vcrx.mobile.auto

import io.github.pete_builds.vcrx.mobile.music.SleepTimer

/** When the sleep timer pauses the player: at a time, or at the end of the chapter playing when it was set. */
class SleepClock {
    /** Wall clock ms, [PlaybackService.SLEEP_END_OF_CHAPTER], or 0 for off. */
    var at = 0L
        private set
    private var chapterEndS = 0.0

    /** [choice] is minutes or one of [SleepTimer]'s; [chapterEndS] is null when no book plays, and then end of chapter is off. */
    fun set(choice: Int, nowMs: Long, chapterEndS: Double?) {
        at = when {
            choice == SleepTimer.OFF -> 0L
            choice != SleepTimer.END_OF_CHAPTER -> nowMs + choice * 60_000L
            chapterEndS == null -> 0L
            else -> PlaybackService.SLEEP_END_OF_CHAPTER.also { this.chapterEndS = chapterEndS }
        }
    }

    /** Turns it off. True when it was on. */
    fun clear(): Boolean = (at != 0L).also { at = 0L }

    /** What plays now is not a book: end of chapter means nothing. */
    fun noBook() {
        if (at == PlaybackService.SLEEP_END_OF_CHAPTER) at = 0L
    }

    /** Time to pause. [bookS] is the place in the book, null when none plays. */
    fun due(nowMs: Long, bookS: () -> Double?): Boolean = when (at) {
        0L -> false
        PlaybackService.SLEEP_END_OF_CHAPTER -> (bookS() ?: 0.0) >= chapterEndS - 0.3
        else -> nowMs >= at
    }
}
