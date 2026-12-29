package io.github.pete_builds.vcrx.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pete, 2026-10-31: "i don't like the spinning loading logo". The loading cursor
 * (LoadingCursor) is the one loading sign; this fails if a spinner comes back,
 * Compose's or Media3's buffering wheel.
 */
class NoSpinnerTest {
    private val spinners = listOf("CircularProgressIndicator", "SHOW_BUFFERING_WHEN_PLAYING", "SHOW_BUFFERING_ALWAYS", "ProgressBar(")

    @Test
    fun noSpinnerInTheApp() {
        // Unit tests run from the module directory. The app is its own source and shared/.
        val src = listOf(File("src/main"), File("../../shared/src/main"), File("../../shared/src/commonMain"))
        assertTrue("source not found from ${File(".").absolutePath}", src.all { it.isDirectory })
        val found = src.asSequence().flatMap { it.walk() }.filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }.flatMap { f ->
            f.readLines().withIndex().filter { (_, line) -> spinners.any { it in line } }.map { (i, line) -> "${f.path}:${i + 1}: ${line.trim()}" }
        }.toList()
        assertEquals("spinners found:\n" + found.joinToString("\n"), emptyList<String>(), found)
    }
}
