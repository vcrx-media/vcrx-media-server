package io.github.pete_builds.vcrx.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The dark screen hears a dialog's keys from [BrandDialog] and a text field's from
 * [TvTextField]. This fails when a page opens a window or a field of another kind,
 * which would go dark under the viewer's hands.
 */
class DialogsHeardTest {
    private val windows = Regex("""\b(Dialog|AlertDialog|ComponentDialog|Popup|DropdownMenu|ModalBottomSheet|BasicTextField|TextField)\(""")
    private val known = setOf("BrandDialog.kt", "TvTextField.kt", "DarkScreenView.kt")

    @Test
    fun everyDialogAndFieldIsHeard() {
        val files = File("src/main").walk().filter { it.extension == "kt" }.toList()
        val found = files.filter { f -> f.readLines().any { windows.containsMatchIn(it) } }
        assertEquals(known, found.map { it.name }.toSet())
        for (name in listOf("BrandDialog.kt", "TvTextField.kt")) {
            assertTrue(name, found.single { it.name == name }.readText().contains(".heardByDarkScreen()"))
        }
    }

    /** Text by voice or from a phone, the keyboard's own button and Back by the system all come without a key. */
    @Test
    fun whatComesWithoutAKeyIsHeard() {
        fun source(name: String) = File("src/main").walk().single { it.name == name }.readText()
        val field = source("TvTextField.kt").substringAfter("BasicTextField(\n").substringBefore("decorationBox")
        assertTrue(field, Regex("""onValueChange = \{\s*used\(\)\s*onValueChange\(it\)""").containsMatchIn(field))
        assertTrue(field, Regex("""onAny = \{\s*used\(\)\s*onImeAction\(\)""").containsMatchIn(field))
        val dialog = source("BrandDialog.kt").substringAfter("Dialog(\n")
        assertTrue(dialog, Regex("""onDismissRequest = \{\s*used\(\)\s*onDismiss\(\)""").containsMatchIn(dialog))
        assertTrue("DarkScreenView.kt", "screen.keyOnBlack(" in source("DarkScreenView.kt"))
    }

    /** A film has an activity of its own, and must never go dark or lose a key to the dark screen. */
    @Test
    fun onlyTheActivityWithoutVideoHasADarkScreen() {
        val owners = File("src/main").walk().filter { it.extension == "kt" }
            .filter { "LocalDarkScreen provides" in it.readText() || "= DarkScreen()" in it.readText() }.map { it.name }.toList()
        assertEquals(listOf("MainActivity.kt"), owners)
    }
}
