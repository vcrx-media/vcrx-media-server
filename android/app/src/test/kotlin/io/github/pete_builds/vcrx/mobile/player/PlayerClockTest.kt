package io.github.pete_builds.vcrx.mobile.player

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's clock moves twice a second, and whatever reads it is drawn again each
 * time: only the seek bar may. Read from the source, as the player needs a real
 * window and icons to be composed.
 */
class PlayerClockTest {
    // Unit tests run from the module directory.
    private val source = File("src/main/kotlin/io/github/pete_builds/vcrx/mobile/player/VideoPlayerActivity.kt").readText()

    private fun readsTheClock(function: String): Boolean {
        val body = source.substringAfter("    private fun $function(", "").substringBefore("\n    }\n")
        assertTrue("$function is not in the player", body.isNotEmpty())
        // Not the name of an argument, as in PlayOnTv(positionMs = ::pos).
        return Regex("""\b(positionMs|durationMs)\b(?! = )""").containsMatchIn(body)
    }

    @Test
    fun onlyTheSeekBarReadsTheClock() {
        assertEquals(listOf(false, false, true), listOf("Screen", "Controls", "SeekBar").map { readsTheClock(it) })
    }
}
