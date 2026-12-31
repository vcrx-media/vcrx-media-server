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

    private fun bodyOf(function: String): String =
        source.substringAfter("    private fun $function(", "").substringBefore("\n    }\n").also { assertTrue("$function is not in the player", it.isNotEmpty()) }

    private fun readsTheClock(function: String): Boolean {
        val body = bodyOf(function)
        // Not the name of an argument, as in PlayOnTv(positionMs = ::pos).
        return Regex("""\b(positionMs|durationMs)\b(?! = )""").containsMatchIn(body)
    }

    @Test
    fun onlyTheSeekBarReadsTheClock() {
        assertEquals(listOf(false, false, true), listOf("Screen", "Controls", "SeekBar").map { readsTheClock(it) })
    }

    /**
     * With the clock gone from them, the controls are drawn again only by what they
     * read: a plain variable, as the session was, leaves its buttons missing.
     */
    @Test
    fun whatTheControlsReadIsState() {
        val plain = Regex("""(?m)^    private var (\w+)(?: = |: )""").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue("the plain variables were not found", "timeline" in plain)
        // One expression, which the controls call: it ends at the empty line.
        val tracks = source.substringAfter("    private fun pictureTracks()", "").substringBefore("\n\n")
        assertTrue("the picture tracks are not in the player", "session" in tracks)
        val read = Regex("""\w+""").findAll(bodyOf("Controls") + tracks).map { it.value }.toSet()
        // The mode changes only for a downloaded copy, together with the title and the label, which are state.
        assertEquals(setOf("mode"), plain intersect read)
    }
}
