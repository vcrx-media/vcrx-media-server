package io.github.pete_builds.vcrx.update

import io.github.pete_builds.vcrx.net.AppFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateWordsTest {
    @Test
    fun aDeviceWithoutThePageStillSaysWhatTheInstallDoes() {
        assertEquals(PERMISSION_NEEDED, stepText(InstallStep.NeedsPermission, byHand = false))
        assertEquals(PERMISSION_BY_HAND, stepText(InstallStep.NeedsPermission, byHand = true))
        for (step in listOf(InstallStep.Idle, InstallStep.Downloading(1, 2), InstallStep.Preparing, InstallStep.Handed, InstallStep.Stopped("No room"))) {
            assertEquals(stepText(step, byHand = false), stepText(step, byHand = true))
        }
        assertEquals("No room", stepText(InstallStep.Stopped("No room"), byHand = true))
    }

    @Test
    fun aVersionPutOffOrSkippedIsNotAnnounced() {
        val file = AppFile("0.6.0", 1, "00")
        fun said(state: UpdateState) = updateAnnouncement(UpdateAnswer.Known(state, failed = false, serverTooNew = false))
        assertEquals("Version 0.6.0 is ready on your server.", said(UpdateState.Available(file, notify = true)))
        assertNull(said(UpdateState.Available(file, notify = false)))
        assertEquals(updateHeadline(UpdateAnswer.Asking), updateAnnouncement(UpdateAnswer.Asking))
    }

    @Test
    fun longNotesComeInPiecesThatFitAScreen() {
        val word = "A fix for the player. "
        val long = mapOf(
            "one paragraph" to word.repeat(200).take(4_000),
            "many lines" to "Short line\n".repeat(400).take(4_000),
            "no spaces" to "x".repeat(4_000),
            "pairs that must not be cut" to "a" + "\uD83D\uDCFC".repeat(1_999),
            "a mix" to (word.repeat(30) + "\n\n- one\n- two\n").repeat(6).take(4_000),
        )
        for ((what, notes) in long) {
            val blocks = noteBlocks(notes)
            assertTrue("$what: ${blocks.size} pieces", blocks.size > 1)
            for (b in blocks) {
                assertTrue("$what: a piece of ${b.length} characters", b.length <= 400)
                assertTrue("$what: a piece of ${b.lines().size} lines", b.lines().size <= 6)
                assertTrue(what, !b.last().isHighSurrogate() && !b.first().isLowSurrogate())
            }
            fun String.bare() = filterNot { it.isWhitespace() }
            assertEquals("$what: nothing is lost", notes.bare(), blocks.joinToString("").bare())
        }
        assertEquals(listOf("Fixes.\n\nMore."), noteBlocks("Fixes.\n\nMore.\n"))
        assertEquals(emptyList<String>(), noteBlocks(" \n"))
    }
}
